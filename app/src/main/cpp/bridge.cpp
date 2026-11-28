#include <jni.h>
#include <dlfcn.h>
#include <string>
#include <cstring>
#include <map>
#include <mutex>
#include <cstddef>
#include <chrono>
// Process lifetime handles preserve each independent processor's private warm state.
static std::mutex moduleMutex;
// Conductor calls can transiently materialize a complete book snapshot. Serialize only this
// processor across every Java host instance; its C ABI has no host callback/reentrant call.
static std::mutex conductorCallMutex;
static std::map<std::string, void*> modules;
// JNI modified UTF-8 differs for supplementary characters; use Java's standard UTF-8 codec.
static std::string utf8(JNIEnv* env,jstring value) {
    auto cls=env->FindClass("java/lang/String"); auto method=env->GetMethodID(cls,"getBytes","(Ljava/lang/String;)[B");
    auto encoding=env->NewStringUTF("UTF-8"); auto bytes=(jbyteArray)env->CallObjectMethod(value,method,encoding);
    std::string result(env->GetArrayLength(bytes),'\0'); env->GetByteArrayRegion(bytes,0,result.size(),reinterpret_cast<jbyte*>(result.data()));
    env->DeleteLocalRef(bytes); env->DeleteLocalRef(encoding); env->DeleteLocalRef(cls); return result;
}
static jstring javaString(JNIEnv* env,const char* value,size_t length) {
    auto cls=env->FindClass("java/lang/String"); auto ctor=env->GetMethodID(cls,"<init>","([BLjava/lang/String;)V");
    auto bytes=env->NewByteArray(length);
    if(!bytes) { env->DeleteLocalRef(cls); return nullptr; }
    env->SetByteArrayRegion(bytes,0,length,reinterpret_cast<const jbyte*>(value));
    auto encoding=env->NewStringUTF("UTF-8"); auto result=(jstring)env->NewObject(cls,ctor,bytes,encoding);
    env->DeleteLocalRef(bytes); env->DeleteLocalRef(encoding); env->DeleteLocalRef(cls); return result;
}
static jstring javaString(JNIEnv* env,const char* value) { return javaString(env,value,std::strlen(value)); }
static void* loadModule(const std::string& name) {
    std::lock_guard<std::mutex> lock(moduleMutex); auto it=modules.find(name);
    if(it!=modules.end()) return it->second;
    auto lib="libwhisperbook_"+name+".so"; auto handle=dlopen(lib.c_str(),RTLD_NOW|RTLD_LOCAL);
    if(handle) modules[name]=handle;
    return handle;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_call(JNIEnv* env,jobject,jstring module,jstring path,jstring request) {
    auto name=utf8(env,module); auto p=utf8(env,path); auto r=utf8(env,request);
    if(name!="document" && name!="cast" && name!="voice" && name!="conductor") return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"Unknown processor\"}}");
    auto h=loadModule(name);
    if(!h) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native processor is not installed\"}}");
    using Execute=char*(*)(const char*,const char*); using Free=void(*)(char*);
    auto execute=reinterpret_cast<Execute>(dlsym(h,("wb_"+name+"_call").c_str())); auto release=reinterpret_cast<Free>(dlsym(h,("wb_"+name+"_free").c_str()));
    if(!execute || !release) { return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"abi_mismatch\",\"message\":\"Native processor interface is incompatible\"}}"); }
    std::unique_lock<std::mutex> conductorLock(conductorCallMutex,std::defer_lock);
    if(name=="conductor") conductorLock.lock();
    char* response=execute(p.c_str(),r.c_str());
    auto output=javaString(env,response?response:"{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Processor returned no result\"}}");
    if(response) release(response); return output;
}

// A process hint outside the processors' wire protocol: fills a processor's own caches for a coming
// call and writes nothing (Cast 1.5.4 and later, wb_cast_warm). A library without it answers
// "unsupported", so the caller goes on as before.
extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_warm(JNIEnv* env,jobject,jstring module,jstring path,jstring request) {
    auto name=utf8(env,module); auto p=utf8(env,path); auto r=utf8(env,request);
    if(name!="cast") return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"Only Cast can be warmed\"}}");
    auto h=loadModule(name);
    if(!h) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native processor is not installed\"}}");
    using Warm=char*(*)(const char*,const char*); using Free=void(*)(char*);
    auto warm=reinterpret_cast<Warm>(dlsym(h,("wb_"+name+"_warm").c_str())); auto release=reinterpret_cast<Free>(dlsym(h,("wb_"+name+"_free").c_str()));
    if(!warm || !release) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"This processor library has no warm-up\"}}");
    char* response=warm(p.c_str(),r.c_str());
    auto output=javaString(env,response?response:"{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Processor returned no result\"}}");
    if(response) release(response); return output;
}

// The quick estimate's probe (Cast 1.7.0 and later, wb_cast_probe): times a one-layer slice of the
// speaker ranker and reads no store. A library without it answers "unsupported".
extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_probe(JNIEnv* env,jobject,jstring request) {
    auto r=utf8(env,request);
    auto h=loadModule("cast");
    if(!h) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native processor is not installed\"}}");
    using Probe=char*(*)(const char*); using Free=void(*)(char*);
    auto probe=reinterpret_cast<Probe>(dlsym(h,"wb_cast_probe")); auto release=reinterpret_cast<Free>(dlsym(h,"wb_cast_free"));
    if(!probe || !release) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"This Cast library has no probe\"}}");
    char* response=probe(r.c_str());
    auto output=javaString(env,response?response:"{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Processor returned no result\"}}");
    if(response) release(response); return output;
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
        if(!callbacks.failed) {
            callbacks.env->CallVoidMethod(callbacks.observer,callbacks.event,event);
            callbacks.captureException();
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
    auto h=loadModule("document");
    if(!h) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native document processor is not installed\"}}");
    using Event=void(*)(void*,const char*,size_t);
    using Cancel=int(*)(void*);
    using Execute=char*(*)(const char*,const char*,Event,Cancel,void*);
    using Free=void(*)(char*);
    auto execute=reinterpret_cast<Execute>(dlsym(h,"wb_document_call_with_events"));
    auto release=reinterpret_cast<Free>(dlsym(h,"wb_document_free"));
    if(!execute || !release) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"abi_mismatch\",\"message\":\"Document import progress requires the newer document processor\"}}");
    auto cls=env->GetObjectClass(observer);
    auto event=env->GetMethodID(cls,"onEvent","(Ljava/lang/String;)V");
    auto cancelled=env->GetMethodID(cls,"isCancelled","()Z");
    env->DeleteLocalRef(cls);
    if(env->ExceptionCheck()) return nullptr;
    DocumentCallbacks callbacks{env,observer,event,cancelled};
    auto p=utf8(env,path); auto r=utf8(env,request);
    char* response=execute(p.c_str(),r.c_str(),documentEvent,documentCancelled,&callbacks);
    if(callbacks.failed) {
        if(response) release(response);
        if(callbacks.exception) {
            env->Throw(callbacks.exception);
            env->DeleteLocalRef(callbacks.exception);
        } else {
            auto error=env->FindClass("java/lang/IllegalStateException");
            env->ThrowNew(error,"Document progress callback failed");
            env->DeleteLocalRef(error);
        }
        return nullptr;
    }
    auto output=javaString(env,response?response:"{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Document processor returned no result\"}}");
    if(response) release(response);
    return output;
}
