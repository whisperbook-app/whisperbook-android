#include <jni.h>
#include <dlfcn.h>
#include <string>
#include <cstring>
#include <climits>
#include <map>
#include <mutex>
#include <cstddef>
#include <chrono>
// Process lifetime handles preserve each independent processor's private warm state.
static std::mutex moduleMutex;
// Conductor calls can transiently materialize a complete book snapshot. Serialize only this
// processor across every Java host instance; its C ABI has no host callback/reentrant call.
static std::mutex conductorCallMutex;
using ExecuteFn = char* (*)(const char*, const char*);
using FreeFn = void (*)(char*);
using WarmFn = char* (*)(const char*, const char*);
using ProbeFn = char* (*)(const char*);
using DocumentEventFn = void (*)(void*, const char*, size_t);
using DocumentCancelFn = int (*)(void*);
using DocumentExecuteFn =
    char* (*)(const char*, const char*, DocumentEventFn, DocumentCancelFn, void*);
struct LoadedModule {
    void* handle = nullptr;
    ExecuteFn call = nullptr;
    FreeFn release = nullptr;
    WarmFn warm = nullptr;
    ProbeFn probe = nullptr;
    DocumentExecuteFn callWithEvents = nullptr;
};
static std::map<std::string, LoadedModule> modules;
// JNI modified UTF-8 differs for supplementary characters; use Java's standard UTF-8 codec.
static bool utf8(JNIEnv* env, jstring value, std::string& out) {
    out.clear();
    if (!value || env->ExceptionCheck()) return false;
    jclass cls = env->FindClass("java/lang/String");
    if (!cls || env->ExceptionCheck()) {
        if (cls) env->DeleteLocalRef(cls);
        return false;
    }
    jmethodID method = env->GetMethodID(cls, "getBytes", "(Ljava/lang/String;)[B");
    if (!method || env->ExceptionCheck()) {
        env->DeleteLocalRef(cls);
        return false;
    }
    jstring encoding = env->NewStringUTF("UTF-8");
    if (!encoding || env->ExceptionCheck()) {
        if (encoding) env->DeleteLocalRef(encoding);
        env->DeleteLocalRef(cls);
        return false;
    }
    auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(value, method, encoding));
    env->DeleteLocalRef(encoding);
    env->DeleteLocalRef(cls);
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
static jstring javaString(JNIEnv* env, const char* value, size_t length) {
    if ((!value && length > 0) || env->ExceptionCheck()) return nullptr;
    if (length > static_cast<size_t>(INT_MAX)) {
        jclass oom = env->FindClass("java/lang/OutOfMemoryError");
        if (oom && !env->ExceptionCheck()) {
            env->ThrowNew(oom, "Native response exceeds JNI string limit");
        }
        if (oom) env->DeleteLocalRef(oom);
        return nullptr;
    }
    jclass cls = env->FindClass("java/lang/String");
    if (!cls || env->ExceptionCheck()) {
        if (cls) env->DeleteLocalRef(cls);
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(cls, "<init>", "([BLjava/lang/String;)V");
    if (!ctor || env->ExceptionCheck()) {
        env->DeleteLocalRef(cls);
        return nullptr;
    }
    const jsize jlen = static_cast<jsize>(length);
    jbyteArray bytes = env->NewByteArray(jlen);
    if (!bytes || env->ExceptionCheck()) {
        if (bytes) env->DeleteLocalRef(bytes);
        env->DeleteLocalRef(cls);
        return nullptr;
    }
    if (jlen > 0) {
        env->SetByteArrayRegion(bytes, 0, jlen, reinterpret_cast<const jbyte*>(value));
        if (env->ExceptionCheck()) {
            env->DeleteLocalRef(bytes);
            env->DeleteLocalRef(cls);
            return nullptr;
        }
    }
    jstring encoding = env->NewStringUTF("UTF-8");
    if (!encoding || env->ExceptionCheck()) {
        if (encoding) env->DeleteLocalRef(encoding);
        env->DeleteLocalRef(bytes);
        env->DeleteLocalRef(cls);
        return nullptr;
    }
    auto result = static_cast<jstring>(env->NewObject(cls, ctor, bytes, encoding));
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(encoding);
    env->DeleteLocalRef(cls);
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
static jstring utf8Failure(JNIEnv* env) {
    if (env->ExceptionCheck()) return nullptr;
    return javaString(
        env, "{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Failed to decode JNI string\"}}");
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
    mod.call = reinterpret_cast<ExecuteFn>(dlsym(handle, ("wb_" + name + "_call").c_str()));
    mod.release = reinterpret_cast<FreeFn>(dlsym(handle, ("wb_" + name + "_free").c_str()));
    if (name == "cast") {
        mod.warm = reinterpret_cast<WarmFn>(dlsym(handle, "wb_cast_warm"));
        mod.probe = reinterpret_cast<ProbeFn>(dlsym(handle, "wb_cast_probe"));
    } else if (name == "document") {
        mod.callWithEvents =
            reinterpret_cast<DocumentExecuteFn>(dlsym(handle, "wb_document_call_with_events"));
    }
    auto [inserted, _] = modules.emplace(name, mod);
    return &inserted->second;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_call(
    JNIEnv* env, jobject, jstring module, jstring path, jstring request) {
    if (!module || !path || !request) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"invalid_argument\",\"message\":\"Null argument\"}}");
    }
    std::string name, p, r;
    if (!utf8(env, module, name) || !utf8(env, path, p) || !utf8(env, request, r)) {
        return utf8Failure(env);
    }
    if (name != "document" && name != "cast" && name != "voice" && name != "conductor") {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"Unknown processor\"}}");
    }
    const LoadedModule* mod = loadModule(name);
    if (!mod) {
        return javaString(
            env,
            "{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native processor is not installed\"}}");
    }
    if (!mod->call || !mod->release) {
        return javaString(
            env,
            "{\"ok\":false,\"error\":{\"code\":\"abi_mismatch\",\"message\":\"Native processor interface is incompatible\"}}");
    }
    std::unique_lock<std::mutex> conductorLock(conductorCallMutex, std::defer_lock);
    if (name == "conductor") conductorLock.lock();
    char* response = mod->call(p.c_str(), r.c_str());
    auto output = javaString(
        env,
        response ? response
                 : "{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Processor returned no result\"}}");
    if (response) mod->release(response);
    return output;
}

// A process hint outside the processors' wire protocol: fills a processor's own caches for a coming
// call and writes nothing (Cast 1.5.4 and later, wb_cast_warm). A library without it answers
// "unsupported", so the caller goes on as before.
extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_warm(
    JNIEnv* env, jobject, jstring module, jstring path, jstring request) {
    if (!module || !path || !request) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"invalid_argument\",\"message\":\"Null argument\"}}");
    }
    std::string name, p, r;
    if (!utf8(env, module, name) || !utf8(env, path, p) || !utf8(env, request, r)) {
        return utf8Failure(env);
    }
    if (name != "cast") {
        return javaString(
            env,
            "{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"Only Cast can be warmed\"}}");
    }
    const LoadedModule* mod = loadModule(name);
    if (!mod) {
        return javaString(
            env,
            "{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native processor is not installed\"}}");
    }
    if (!mod->warm || !mod->release) {
        return javaString(
            env,
            "{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"This processor library has no warm-up\"}}");
    }
    char* response = mod->warm(p.c_str(), r.c_str());
    auto output = javaString(
        env,
        response ? response
                 : "{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Processor returned no result\"}}");
    if (response) mod->release(response);
    return output;
}

// The quick estimate's probe (Cast 1.7.0 and later, wb_cast_probe): times a one-layer slice of the
// speaker ranker and reads no store. A library without it answers "unsupported".
extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_probe(
    JNIEnv* env, jobject, jstring request) {
    if (!request) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"invalid_argument\",\"message\":\"Null argument\"}}");
    }
    std::string r;
    if (!utf8(env, request, r)) {
        return utf8Failure(env);
    }
    const LoadedModule* mod = loadModule("cast");
    if (!mod) {
        return javaString(
            env,
            "{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native processor is not installed\"}}");
    }
    if (!mod->probe || !mod->release) {
        return javaString(
            env,
            "{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"This Cast library has no probe\"}}");
    }
    char* response = mod->probe(r.c_str());
    auto output = javaString(
        env,
        response ? response
                 : "{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Processor returned no result\"}}");
    if (response) mod->release(response);
    return output;
}

// Document callbacks run synchronously on this JNI call's thread. No JNI exception or C++
// exception may cross the C callback boundary into Rust; cancellation unwinds the native call.
struct DocumentCallbacks {
    JNIEnv* env;
    jobject observer;
    jmethodID event;
    jmethodID cancelled;
    bool failed=false;
    jthrowable exception=nullptr;
    bool cancelRequested=false;
    std::chrono::steady_clock::time_point nextCancelPoll{};
    void captureException() {
        if(env->ExceptionCheck()) {
            exception=env->ExceptionOccurred();
            env->ExceptionClear();
            failed=true;
        }
    }
};
static void documentEvent(void* user,const char* json,size_t length) noexcept {
    auto& callbacks=*static_cast<DocumentCallbacks*>(user);
    if(callbacks.failed) return;
    try {
        auto event=javaString(callbacks.env,json,length);
        callbacks.captureException();
        if(!callbacks.failed && event) {
            callbacks.env->CallVoidMethod(callbacks.observer,callbacks.event,event);
            callbacks.captureException();
        } else if(!event) {
            callbacks.failed=true;
        }
        if(event) callbacks.env->DeleteLocalRef(event);
    } catch(...) { callbacks.failed=true; }
}
static int documentCancelled(void* user) noexcept {
    auto& callbacks=*static_cast<DocumentCallbacks*>(user);
    if(callbacks.failed || callbacks.cancelRequested) return 1;
    // PDF text writers may poll for every glyph; cross JNI/read the attempt files at most 40 Hz.
    auto now=std::chrono::steady_clock::now();
    if(now<callbacks.nextCancelPoll) return 0;
    callbacks.nextCancelPoll=now+std::chrono::milliseconds(25);
    try {
        auto cancelled=callbacks.env->CallBooleanMethod(callbacks.observer,callbacks.cancelled);
        callbacks.captureException();
        callbacks.cancelRequested=callbacks.failed || cancelled;
        return callbacks.cancelRequested ? 1 : 0;
    } catch(...) { callbacks.failed=true; return 1; }
}
extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_callDocument(
    JNIEnv* env,jobject,jstring path,jstring request,jobject observer) {
    if(!path || !request || !observer) {
        return javaString(
            env, "{\"ok\":false,\"error\":{\"code\":\"invalid_argument\",\"message\":\"Null argument\"}}");
    }
    const LoadedModule* mod=loadModule("document");
    if(!mod) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native document processor is not installed\"}}");
    if(!mod->callWithEvents || !mod->release) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"abi_mismatch\",\"message\":\"Document import progress requires the newer document processor\"}}");
    auto cls=env->GetObjectClass(observer);
    if(!cls || env->ExceptionCheck()) {
        if(cls) env->DeleteLocalRef(cls);
        return nullptr;
    }
    auto event=env->GetMethodID(cls,"onEvent","(Ljava/lang/String;)V");
    auto cancelled=event ? env->GetMethodID(cls,"isCancelled","()Z") : nullptr;
    env->DeleteLocalRef(cls);
    if(!event || !cancelled || env->ExceptionCheck()) return nullptr;
    DocumentCallbacks callbacks{env,observer,event,cancelled};
    std::string p,r;
    if(!utf8(env,path,p) || !utf8(env,request,r)) return utf8Failure(env);
    char* response=mod->callWithEvents(p.c_str(),r.c_str(),documentEvent,documentCancelled,&callbacks);
    if(callbacks.failed) {
        if(response) mod->release(response);
        if(callbacks.exception) {
            env->Throw(callbacks.exception);
            env->DeleteLocalRef(callbacks.exception);
        } else {
            auto error=env->FindClass("java/lang/IllegalStateException");
            if(error && !env->ExceptionCheck()) {
                env->ThrowNew(error,"Document progress callback failed");
            }
            if(error) env->DeleteLocalRef(error);
        }
        return nullptr;
    }
    auto output=javaString(env,response?response:"{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Document processor returned no result\"}}");
    if(response) mod->release(response);
    return output;
}
