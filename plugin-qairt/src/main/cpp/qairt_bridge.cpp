#include <jni.h>
#include <dlfcn.h>
#include <string>
#include <cstring>
#include <mutex>
#include <chrono>

using DescribeFn = char* (*)();
using FreeFn = void (*)(char*);
using UnloadFn = void (*)();
using WbEventCallback = void (*)(const char* event_json, void* user_data);
using WbCancelCallback = bool (*)(void* user_data);
using CallWithEventsFn = char* (*)(
    const char* invocation_json,
    const char* store_path,
    WbEventCallback event_cb,
    WbCancelCallback cancel_cb,
    void* user_data);

struct CastLib {
    void* handle = nullptr;
    DescribeFn describe = nullptr;
    CallWithEventsFn callWithEvents = nullptr;
    FreeFn release = nullptr;
    UnloadFn unload = nullptr;
};

static std::mutex gLibMutex;
static CastLib gCast;

static const CastLib* loadCast() {
    std::lock_guard<std::mutex> lock(gLibMutex);
    if (gCast.handle) return &gCast;
    void* h = dlopen("libwhisperbook_cast.so", RTLD_NOW | RTLD_LOCAL);
    if (!h) return nullptr;
    gCast.handle = h;
    gCast.describe = reinterpret_cast<DescribeFn>(dlsym(h, "wb_cast_describe"));
    gCast.callWithEvents = reinterpret_cast<CallWithEventsFn>(dlsym(h, "wb_cast_call_with_events"));
    gCast.release = reinterpret_cast<FreeFn>(dlsym(h, "wb_cast_free"));
    gCast.unload = reinterpret_cast<UnloadFn>(dlsym(h, "wb_cast_unload_model"));
    return &gCast;
}

static bool readBytes(JNIEnv* env, jbyteArray arr, std::string& out) {
    out.clear();
    if (!arr || env->ExceptionCheck()) return false;
    jsize n = env->GetArrayLength(arr);
    if (n < 0) return false;
    out.resize(static_cast<size_t>(n));
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte*>(out.data()));
    return !env->ExceptionCheck();
}

static jbyteArray toBytes(JNIEnv* env, const char* s) {
    if (!s || env->ExceptionCheck()) return nullptr;
    jsize len = static_cast<jsize>(std::strlen(s));
    jbyteArray out = env->NewByteArray(len);
    if (!out || env->ExceptionCheck()) return nullptr;
    if (len > 0) env->SetByteArrayRegion(out, 0, len, reinterpret_cast<const jbyte*>(s));
    return out;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_whisperbook_plugin_qairt_QairtNativeBridge_describeBytes(JNIEnv* env, jobject) {
    const CastLib* lib = loadCast();
    if (!lib || !lib->describe || !lib->release) return toBytes(env, "{}");
    char* res = lib->describe();
    jbyteArray out = toBytes(env, res ? res : "{}");
    if (res) lib->release(res);
    return out;
}

struct CallbackState {
    JNIEnv* env;
    jobject observer;
    jmethodID onEvent;
    jmethodID isCancelled;
    bool failed = false;
    bool cancelled = false;
    std::chrono::steady_clock::time_point nextPoll{};
};

static void onEventTrampoline(const char* eventJson, void* userData) noexcept {
    auto& st = *static_cast<CallbackState*>(userData);
    if (st.failed || !eventJson) return;
    jbyteArray bytes = toBytes(st.env, eventJson);
    if (!bytes || st.env->ExceptionCheck()) {
        st.env->ExceptionClear();
        st.failed = true;
        return;
    }
    st.env->CallVoidMethod(st.observer, st.onEvent, bytes);
    st.env->DeleteLocalRef(bytes);
    if (st.env->ExceptionCheck()) {
        st.env->ExceptionClear();
        st.failed = true;
    }
}

static bool onCancelTrampoline(void* userData) noexcept {
    auto& st = *static_cast<CallbackState*>(userData);
    if (st.failed || st.cancelled) return true;
    auto now = std::chrono::steady_clock::now();
    if (now < st.nextPoll) return false;
    st.nextPoll = now + std::chrono::milliseconds(25);
    jboolean c = st.env->CallBooleanMethod(st.observer, st.isCancelled);
    if (st.env->ExceptionCheck()) {
        st.env->ExceptionClear();
        st.failed = true;
        return true;
    }
    st.cancelled = (c == JNI_TRUE);
    return st.cancelled;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_whisperbook_plugin_qairt_QairtNativeBridge_callWithEventsBytes(
    JNIEnv* env,
    jobject,
    jbyteArray storeBytes,
    jbyteArray invocationBytes,
    jobject observer) {
    std::string store, inv;
    if (!readBytes(env, storeBytes, store) || !readBytes(env, invocationBytes, inv) || !observer) {
        return toBytes(env, "[]");
    }
    const CastLib* lib = loadCast();
    if (!lib || !lib->callWithEvents || !lib->release) {
        return toBytes(
            env,
            "[{\"type\":\"failed\",\"execution_id\":\"plugin\",\"attempt_id\":\"plugin\",\"sequence\":0,\"error\":{\"code\":\"unavailable\",\"message\":\"QAIRT cast native library unavailable\",\"retryable\":false}}]");
    }
    jclass obsCls = env->GetObjectClass(observer);
    jmethodID onEvent = env->GetMethodID(obsCls, "onEventBytes", "([B)V");
    jmethodID isCancelled = env->GetMethodID(obsCls, "isCancelled", "()Z");
    env->DeleteLocalRef(obsCls);
    if (!onEvent || !isCancelled || env->ExceptionCheck()) {
        env->ExceptionClear();
        return toBytes(env, "[]");
    }
    CallbackState st{env, observer, onEvent, isCancelled};
    char* res = lib->callWithEvents(inv.c_str(), store.c_str(), onEventTrampoline, onCancelTrampoline, &st);
    jbyteArray out = toBytes(env, res ? res : "[]");
    if (res) lib->release(res);
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_com_whisperbook_plugin_qairt_QairtNativeBridge_unloadModel(JNIEnv*, jobject) {
    const CastLib* lib = loadCast();
    if (lib && lib->unload) lib->unload();
}
