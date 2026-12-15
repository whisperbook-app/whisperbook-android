#include <jni.h>
#include <dlfcn.h>
#include <string>
#include <cstring>
#include <climits>
#include <map>
#include <mutex>
#include <cstddef>
#include <chrono>

// Contracts v2.0 + Fast JNI bridge (ADR 0023, ADR 0027).
// Process-lifetime handles preserve each independent processor's private warm state.
static std::mutex moduleMutex;
// Conductor local-authority calls serialize across host instances to protect SQLite transactions.
static std::mutex conductorCallMutex;

// Uniform Contracts v2.0 processor C ABI (whisperbook-wire::cabi):
//   describe() -> canonical Capabilities JSON (caller frees via wb_<mod>_free)
//   call(invocation_json, store_path) -> JSON array of Events
//   call_with_events(invocation_json, store_path, event_cb, cancel_cb, user_data) -> JSON array of Events
// Conductor local authority C ABI:
//   wb_conductor_call(db_path, request_json) -> {"ok": true, "result": ...}
using DescribeFn = char* (*)();
using ExecuteFn = char* (*)(const char*, const char*);
using FreeFn = void (*)(char*);
using WarmFn = char* (*)(const char*, const char*);
using ProbeFn = char* (*)(const char*);
using ReleaseModelsFn = void (*)();
using WbEventCallback = void (*)(const char* event_json, void* user_data);
using WbCancelCallback = bool (*)(void* user_data);
using ExecuteWithEventsFn = char* (*)(
    const char* invocation_json,
    const char* store_path,
    WbEventCallback event_cb,
    WbCancelCallback cancel_cb,
    void* user_data);

struct LoadedModule {
    void* handle = nullptr;
    DescribeFn describe = nullptr;
    ExecuteFn call = nullptr;           // wb_<mod>_call(invocation, store) or wb_conductor_execute(invocation, store)
    ExecuteFn conductorLocal = nullptr; // wb_conductor_call(db_path, request_json)
    ExecuteWithEventsFn callWithEvents = nullptr;
    FreeFn release = nullptr;
    WarmFn warm = nullptr;
    ProbeFn probe = nullptr;
    ReleaseModelsFn releaseModels = nullptr;
};

static std::map<std::string, LoadedModule> modules;

// Cached JNI class & method handles populated once in JNI_OnLoad (ADR 0027).
struct JniCache {
    jclass stringClass = nullptr;
    jmethodID stringGetBytesCharset = nullptr;
    jmethodID stringCtorBytesCharset = nullptr;
    jobject utf8Charset = nullptr;
    jclass oomClass = nullptr;
    jclass illegalStateClass = nullptr;
};

static JniCache gCache;

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
        return JNI_ERR;
    }

    auto cacheClass = [&](const char* name) -> jclass {
        jclass local = env->FindClass(name);
        if (!local || env->ExceptionCheck()) {
            if (local) env->DeleteLocalRef(local);
            return nullptr;
        }
        jclass global = static_cast<jclass>(env->NewGlobalRef(local));
        env->DeleteLocalRef(local);
        return global;
    };

    gCache.stringClass = cacheClass("java/lang/String");
    gCache.oomClass = cacheClass("java/lang/OutOfMemoryError");
    gCache.illegalStateClass = cacheClass("java/lang/IllegalStateException");
    if (!gCache.stringClass || !gCache.oomClass || !gCache.illegalStateClass) {
        return JNI_ERR;
    }

    gCache.stringGetBytesCharset =
        env->GetMethodID(gCache.stringClass, "getBytes", "(Ljava/nio/charset/Charset;)[B");
    gCache.stringCtorBytesCharset =
        env->GetMethodID(gCache.stringClass, "<init>", "([BLjava/nio/charset/Charset;)V");
    if (!gCache.stringGetBytesCharset || !gCache.stringCtorBytesCharset || env->ExceptionCheck()) {
        return JNI_ERR;
    }

    jclass charsetsClass = env->FindClass("java/nio/charset/StandardCharsets");
    if (!charsetsClass || env->ExceptionCheck()) {
        if (charsetsClass) env->DeleteLocalRef(charsetsClass);
        return JNI_ERR;
    }
    jfieldID utf8Field =
        env->GetStaticFieldID(charsetsClass, "UTF_8", "Ljava/nio/charset/Charset;");
    if (!utf8Field || env->ExceptionCheck()) {
        env->DeleteLocalRef(charsetsClass);
        return JNI_ERR;
    }
    jobject localUtf8 = env->GetStaticObjectField(charsetsClass, utf8Field);
    env->DeleteLocalRef(charsetsClass);
    if (!localUtf8 || env->ExceptionCheck()) {
        if (localUtf8) env->DeleteLocalRef(localUtf8);
        return JNI_ERR;
    }
    gCache.utf8Charset = env->NewGlobalRef(localUtf8);
    env->DeleteLocalRef(localUtf8);
    if (!gCache.utf8Charset) return JNI_ERR;

    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL JNI_OnUnload(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) return;
    if (gCache.stringClass) env->DeleteGlobalRef(gCache.stringClass);
    if (gCache.oomClass) env->DeleteGlobalRef(gCache.oomClass);
    if (gCache.illegalStateClass) env->DeleteGlobalRef(gCache.illegalStateClass);
    if (gCache.utf8Charset) env->DeleteGlobalRef(gCache.utf8Charset);
    gCache = {};
}

// Fast standard UTF-8 decode using JNI_OnLoad cached java.lang.String + StandardCharsets.UTF_8.
static bool utf8FromString(JNIEnv* env, jstring value, std::string& out) {
    out.clear();
    if (!value || env->ExceptionCheck()) return false;
    auto bytes = static_cast<jbyteArray>(
        env->CallObjectMethod(value, gCache.stringGetBytesCharset, gCache.utf8Charset));
    if (!bytes || env->ExceptionCheck()) {
        if (bytes) env->DeleteLocalRef(bytes);
        return false;
    }
    const jsize length = env->GetArrayLength(bytes);
    if (length < 0 || env->ExceptionCheck()) {
        env->DeleteLocalRef(bytes);
        return false;
    }
    out.resize(static_cast<size_t>(length));
    if (length > 0) {
        env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(out.data()));
    }
    env->DeleteLocalRef(bytes);
    return !env->ExceptionCheck();
}

static bool utf8FromBytes(JNIEnv* env, jbyteArray bytes, std::string& out) {
    out.clear();
    if (!bytes || env->ExceptionCheck()) return false;
    const jsize length = env->GetArrayLength(bytes);
    if (length < 0 || env->ExceptionCheck()) return false;
    out.resize(static_cast<size_t>(length));
    if (length > 0) {
        env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(out.data()));
    }
    return !env->ExceptionCheck();
}

static jbyteArray javaBytes(JNIEnv* env, const char* value, size_t length) {
    if ((!value && length > 0) || env->ExceptionCheck()) return nullptr;
    if (length > static_cast<size_t>(INT_MAX)) {
        if (gCache.oomClass && !env->ExceptionCheck()) {
            env->ThrowNew(gCache.oomClass, "Native response exceeds JNI byte array limit");
        }
        return nullptr;
    }
    const jsize jlen = static_cast<jsize>(length);
    jbyteArray bytes = env->NewByteArray(jlen);
    if (!bytes || env->ExceptionCheck()) {
        if (bytes) env->DeleteLocalRef(bytes);
        return nullptr;
    }
    if (jlen > 0) {
        env->SetByteArrayRegion(bytes, 0, jlen, reinterpret_cast<const jbyte*>(value));
        if (env->ExceptionCheck()) {
            env->DeleteLocalRef(bytes);
            return nullptr;
        }
    }
    return bytes;
}

static jbyteArray javaBytes(JNIEnv* env, const char* value) {
    if (!value) return nullptr;
    return javaBytes(env, value, std::strlen(value));
}

static jstring javaString(JNIEnv* env, const char* value, size_t length) {
    jbyteArray bytes = javaBytes(env, value, length);
    if (!bytes) return nullptr;
    auto result = static_cast<jstring>(
        env->NewObject(gCache.stringClass, gCache.stringCtorBytesCharset, bytes, gCache.utf8Charset));
    env->DeleteLocalRef(bytes);
    if (!result || env->ExceptionCheck()) {
        if (result) env->DeleteLocalRef(result);
        return nullptr;
    }
    return result;
}

static jstring javaString(JNIEnv* env, const char* value) {
    if (!value) return nullptr;
    return javaString(env, value, std::strlen(value));
}

static bool validModule(const std::string& name) {
    return name == "document" || name == "cast" || name == "voice" || name == "conductor";
}

static const LoadedModule* loadModule(const std::string& name) {
    std::lock_guard<std::mutex> lock(moduleMutex);
    auto it = modules.find(name);
    if (it != modules.end()) return &it->second;
    auto lib = "libwhisperbook_" + name + ".so";
    void* handle = dlopen(lib.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!handle) return nullptr;
    LoadedModule mod{};
    mod.handle = handle;
    mod.describe = reinterpret_cast<DescribeFn>(dlsym(handle, ("wb_" + name + "_describe").c_str()));
    mod.release = reinterpret_cast<FreeFn>(dlsym(handle, ("wb_" + name + "_free").c_str()));
    mod.callWithEvents = reinterpret_cast<ExecuteWithEventsFn>(
        dlsym(handle, ("wb_" + name + "_call_with_events").c_str()));
    if (name == "conductor") {
        mod.conductorLocal = reinterpret_cast<ExecuteFn>(dlsym(handle, "wb_conductor_call"));
        mod.call = reinterpret_cast<ExecuteFn>(dlsym(handle, "wb_conductor_execute"));
    } else {
        mod.call = reinterpret_cast<ExecuteFn>(dlsym(handle, ("wb_" + name + "_call").c_str()));
    }
    if (name == "cast") {
        mod.warm = reinterpret_cast<WarmFn>(dlsym(handle, "wb_cast_warm"));
        mod.probe = reinterpret_cast<ProbeFn>(dlsym(handle, "wb_cast_probe"));
        mod.releaseModels =
            reinterpret_cast<ReleaseModelsFn>(dlsym(handle, "wb_cast_unload_model"));
    } else if (name == "voice") {
        mod.releaseModels =
            reinterpret_cast<ReleaseModelsFn>(dlsym(handle, "wb_voice_release_models"));
    }
    auto [inserted, _] = modules.emplace(name, mod);
    return &inserted->second;
}

static const char* errEventJson(const char* code, const char* message) {
    // Returns static Contracts v2.0 terminal failure event array for bridge-level errors.
    if (std::strcmp(code, "module_unavailable") == 0) {
        return "[{\"type\":\"failed\",\"execution_id\":\"bridge\",\"attempt_id\":\"bridge\",\"sequence\":1,\"error\":{\"code\":\"unavailable\",\"message\":\"Native processor is not installed\",\"retryable\":false}}]";
    }
    if (std::strcmp(code, "abi_mismatch") == 0) {
        return "[{\"type\":\"failed\",\"execution_id\":\"bridge\",\"attempt_id\":\"bridge\",\"sequence\":1,\"error\":{\"code\":\"unsupported\",\"message\":\"Native processor ABI is incompatible\",\"retryable\":false}}]";
    }
    if (std::strcmp(code, "unsupported") == 0) {
        return "[{\"type\":\"failed\",\"execution_id\":\"bridge\",\"attempt_id\":\"bridge\",\"sequence\":1,\"error\":{\"code\":\"unsupported\",\"message\":\"Unknown processor\",\"retryable\":false}}]";
    }
    if (std::strcmp(code, "invalid_argument") == 0) {
        return "[{\"type\":\"failed\",\"execution_id\":\"bridge\",\"attempt_id\":\"bridge\",\"sequence\":1,\"error\":{\"code\":\"invalid_input\",\"message\":\"Null or invalid JNI argument\",\"retryable\":false}}]";
    }
    (void)message;
    return "[{\"type\":\"failed\",\"execution_id\":\"bridge\",\"attempt_id\":\"bridge\",\"sequence\":1,\"error\":{\"code\":\"unavailable\",\"message\":\"Processor returned no result\",\"retryable\":false}}]";
}

// ---------------------------------------------------------------------------
// 1. Capabilities describe() for all 4 v2.0.0 processors
// ---------------------------------------------------------------------------

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_whisperbook_modular_NativeBridge_describeBytes(
    JNIEnv* env, jobject, jstring module) {
    if (!module) return javaBytes(env, "{\"error\":\"invalid_argument\"}");
    std::string name;
    if (!utf8FromString(env, module, name)) return nullptr;
    if (!validModule(name)) return javaBytes(env, "{\"error\":\"unsupported\"}");
    const LoadedModule* mod = loadModule(name);
    if (!mod || !mod->describe || !mod->release) {
        return javaBytes(env, "{\"error\":\"module_unavailable\"}");
    }
    char* response = mod->describe();
    jbyteArray out = javaBytes(env, response ? response : "{}");
    if (response) mod->release(response);
    return out;
}

// ---------------------------------------------------------------------------
// 2. Local Authority Conductor call: wb_conductor_call(db_path, request_json)
// ---------------------------------------------------------------------------

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_whisperbook_modular_NativeBridge_conductorCallBytes(
    JNIEnv* env, jobject, jstring dbPath, jbyteArray requestBytes) {
    if (!dbPath || !requestBytes) {
        return javaBytes(
            env, "{\"ok\":false,\"error\":{\"code\":\"invalid_request\",\"message\":\"Null argument\"}}");
    }
    std::string db, req;
    if (!utf8FromString(env, dbPath, db) || !utf8FromBytes(env, requestBytes, req)) {
        return env->ExceptionCheck()
                   ? nullptr
                   : javaBytes(
                         env,
                         "{\"ok\":false,\"error\":{\"code\":\"invalid_request\",\"message\":\"Failed to decode UTF-8\"}}");
    }
    const LoadedModule* mod = loadModule("conductor");
    if (!mod) {
        return javaBytes(
            env,
            "{\"ok\":false,\"error\":{\"code\":\"unavailable\",\"message\":\"Native conductor is not installed\"}}");
    }
    if (!mod->conductorLocal || !mod->release) {
        return javaBytes(
            env,
            "{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"Native conductor ABI is incompatible\"}}");
    }
    std::lock_guard<std::mutex> conductorLock(conductorCallMutex);
    char* response = mod->conductorLocal(db.c_str(), req.c_str());
    jbyteArray output = javaBytes(
        env,
        response
            ? response
            : "{\"ok\":false,\"error\":{\"code\":\"unavailable\",\"message\":\"Conductor returned no result\"}}");
    if (response) mod->release(response);
    return output;
}

// ---------------------------------------------------------------------------
// 3. Uniform Contracts v2.0 synchronous processor call:
//    wb_<mod>_call(invocation_json, store_path) -> JSON array of Events
// ---------------------------------------------------------------------------

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_whisperbook_modular_NativeBridge_callProcessorBytes(
    JNIEnv* env, jobject, jstring module, jstring storePath, jbyteArray invocationBytes) {
    if (!module || !storePath || !invocationBytes) {
        return javaBytes(env, errEventJson("invalid_argument", "Null argument"));
    }
    std::string name, store, inv;
    if (!utf8FromString(env, module, name) || !utf8FromString(env, storePath, store) ||
        !utf8FromBytes(env, invocationBytes, inv)) {
        return env->ExceptionCheck() ? nullptr : javaBytes(env, errEventJson("invalid_argument", "UTF-8 error"));
    }
    if (!validModule(name)) {
        return javaBytes(env, errEventJson("unsupported", "Unknown processor"));
    }
    const LoadedModule* mod = loadModule(name);
    if (!mod) return javaBytes(env, errEventJson("module_unavailable", "Missing library"));
    if (!mod->call || !mod->release) {
        return javaBytes(env, errEventJson("abi_mismatch", "Missing call/free symbol"));
    }
    std::unique_lock<std::mutex> conductorLock(conductorCallMutex, std::defer_lock);
    if (name == "conductor") conductorLock.lock();
    // Contracts v2.0 C ABI order: FIRST = invocation_json, SECOND = store_path.
    char* response = mod->call(inv.c_str(), store.c_str());
    jbyteArray output =
        javaBytes(env, response ? response : errEventJson("internal", "Empty response"));
    if (response) mod->release(response);
    return output;
}

// ---------------------------------------------------------------------------
// 4. Uniform Contracts v2.0 streaming + cancellable call for ALL 4 processors:
//    wb_<mod>_call_with_events(invocation_json, store_path, event_cb, cancel_cb, user_data)
// ---------------------------------------------------------------------------

struct StreamCallbacks {
    JNIEnv* env;
    jobject observer;
    jmethodID onEvent;
    jmethodID isCancelled;
    bool failed = false;
    jthrowable exception = nullptr;
    bool cancelRequested = false;
    std::chrono::steady_clock::time_point nextCancelPoll{};

    void captureException() {
        if (env->ExceptionCheck()) {
            exception = env->ExceptionOccurred();
            env->ExceptionClear();
            failed = true;
        }
    }
};

static void onWireEvent(const char* eventJson, void* userData) noexcept {
    auto& cb = *static_cast<StreamCallbacks*>(userData);
    if (cb.failed || !eventJson) return;
    try {
        jstring line = javaString(cb.env, eventJson);
        cb.captureException();
        if (!cb.failed && line) {
            cb.env->CallVoidMethod(cb.observer, cb.onEvent, line);
            cb.captureException();
        } else if (!line) {
            cb.failed = true;
        }
        if (line) cb.env->DeleteLocalRef(line);
    } catch (...) {
        cb.failed = true;
    }
}

static bool onWireCancelCheck(void* userData) noexcept {
    auto& cb = *static_cast<StreamCallbacks*>(userData);
    if (cb.failed || cb.cancelRequested) return true;
    auto now = std::chrono::steady_clock::now();
    if (now < cb.nextCancelPoll) return false;
    cb.nextCancelPoll = now + std::chrono::milliseconds(25);
    try {
        jboolean cancelled = cb.env->CallBooleanMethod(cb.observer, cb.isCancelled);
        cb.captureException();
        cb.cancelRequested = cb.failed || (cancelled == JNI_TRUE);
        return cb.cancelRequested;
    } catch (...) {
        cb.failed = true;
        return true;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_whisperbook_modular_NativeBridge_callProcessorWithEventsBytes(
    JNIEnv* env,
    jobject,
    jstring module,
    jstring storePath,
    jbyteArray invocationBytes,
    jobject observer) {
    if (!module || !storePath || !invocationBytes || !observer) {
        return javaBytes(env, errEventJson("invalid_argument", "Null argument"));
    }
    std::string name, store, inv;
    if (!utf8FromString(env, module, name) || !utf8FromString(env, storePath, store) ||
        !utf8FromBytes(env, invocationBytes, inv)) {
        return env->ExceptionCheck() ? nullptr : javaBytes(env, errEventJson("invalid_argument", "UTF-8 error"));
    }
    if (!validModule(name)) {
        return javaBytes(env, errEventJson("unsupported", "Unknown processor"));
    }
    const LoadedModule* mod = loadModule(name);
    if (!mod) return javaBytes(env, errEventJson("module_unavailable", "Missing library"));
    if (!mod->callWithEvents || !mod->release) {
        return javaBytes(env, errEventJson("abi_mismatch", "Missing call_with_events symbol"));
    }
    jclass cls = env->GetObjectClass(observer);
    if (!cls || env->ExceptionCheck()) {
        if (cls) env->DeleteLocalRef(cls);
        return nullptr;
    }
    jmethodID onEvent = env->GetMethodID(cls, "onEvent", "(Ljava/lang/String;)V");
    jmethodID isCancelled = onEvent ? env->GetMethodID(cls, "isCancelled", "()Z") : nullptr;
    env->DeleteLocalRef(cls);
    if (!onEvent || !isCancelled || env->ExceptionCheck()) return nullptr;

    StreamCallbacks callbacks{env, observer, onEvent, isCancelled};
    std::unique_lock<std::mutex> conductorLock(conductorCallMutex, std::defer_lock);
    if (name == "conductor") conductorLock.lock();
    // Contracts v2.0 C ABI order: FIRST = invocation_json, SECOND = store_path.
    char* response = mod->callWithEvents(
        inv.c_str(), store.c_str(), onWireEvent, onWireCancelCheck, &callbacks);
    if (callbacks.failed) {
        if (response) mod->release(response);
        if (callbacks.exception) {
            env->Throw(callbacks.exception);
            env->DeleteLocalRef(callbacks.exception);
        } else if (gCache.illegalStateClass && !env->ExceptionCheck()) {
            env->ThrowNew(gCache.illegalStateClass, "Processor event callback failed");
        }
        return nullptr;
    }
    jbyteArray output =
        javaBytes(env, response ? response : errEventJson("internal", "Empty response"));
    if (response) mod->release(response);
    return output;
}

// ---------------------------------------------------------------------------
// 5. Processor process-local lifecycle hints: warm, probe, releaseModels
// ---------------------------------------------------------------------------

extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_warm(
    JNIEnv* env, jobject, jstring module, jstring storePath, jstring request) {
    if (!module || !storePath || !request) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"invalid_argument\",\"message\":\"Null argument\"}}");
    }
    std::string name, p, r;
    if (!utf8FromString(env, module, name) || !utf8FromString(env, storePath, p) ||
        !utf8FromString(env, request, r)) {
        return env->ExceptionCheck()
                   ? nullptr
                   : javaString(
                         env, "{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"UTF-8 decode failed\"}}");
    }
    if (name != "cast") {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"Only Cast can be warmed\"}}");
    }
    const LoadedModule* mod = loadModule(name);
    if (!mod) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native processor is not installed\"}}");
    }
    if (!mod->warm || !mod->release) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"This processor library has no warm-up\"}}");
    }
    // wb_cast_warm keeps (store_path, request_json).
    char* response = mod->warm(p.c_str(), r.c_str());
    jstring output = javaString(
        env,
        response
            ? response
            : "{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Processor returned no result\"}}");
    if (response) mod->release(response);
    return output;
}

extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_probe(
    JNIEnv* env, jobject, jstring request) {
    if (!request) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"invalid_argument\",\"message\":\"Null argument\"}}");
    }
    std::string r;
    if (!utf8FromString(env, request, r)) {
        return env->ExceptionCheck()
                   ? nullptr
                   : javaString(
                         env, "{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"UTF-8 decode failed\"}}");
    }
    const LoadedModule* mod = loadModule("cast");
    if (!mod) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native processor is not installed\"}}");
    }
    if (!mod->probe || !mod->release) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"This Cast library has no probe\"}}");
    }
    char* response = mod->probe(r.c_str());
    jstring output = javaString(
        env,
        response
            ? response
            : "{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Processor returned no result\"}}");
    if (response) mod->release(response);
    return output;
}

extern "C" JNIEXPORT void JNICALL Java_com_whisperbook_modular_NativeBridge_releaseModels(
    JNIEnv* env, jobject, jstring module) {
    if (!module) return;
    std::string name;
    if (!utf8FromString(env, module, name) || !validModule(name)) return;
    std::lock_guard<std::mutex> lock(moduleMutex);
    auto it = modules.find(name);
    if (it != modules.end() && it->second.releaseModels) {
        it->second.releaseModels();
    }
}
