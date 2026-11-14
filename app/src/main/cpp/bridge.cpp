#include <jni.h>
#include <dlfcn.h>
#include <string>
#include <cstring>
#include <map>
#include <mutex>
// Process lifetime handles preserve each independent processor's private warm state.
static std::mutex moduleMutex;
static std::map<std::string, void*> modules;
// JNI modified UTF-8 differs for supplementary characters; use Java's standard UTF-8 codec.
static std::string utf8(JNIEnv* env,jstring value) {
    auto cls=env->FindClass("java/lang/String"); auto method=env->GetMethodID(cls,"getBytes","(Ljava/lang/String;)[B");
    auto encoding=env->NewStringUTF("UTF-8"); auto bytes=(jbyteArray)env->CallObjectMethod(value,method,encoding);
    std::string result(env->GetArrayLength(bytes),'\0'); env->GetByteArrayRegion(bytes,0,result.size(),reinterpret_cast<jbyte*>(result.data()));
    env->DeleteLocalRef(bytes); env->DeleteLocalRef(encoding); env->DeleteLocalRef(cls); return result;
}
static jstring javaString(JNIEnv* env,const char* value) {
    auto cls=env->FindClass("java/lang/String"); auto ctor=env->GetMethodID(cls,"<init>","([BLjava/lang/String;)V");
    auto length=std::strlen(value); auto bytes=env->NewByteArray(length); env->SetByteArrayRegion(bytes,0,length,reinterpret_cast<const jbyte*>(value));
    auto encoding=env->NewStringUTF("UTF-8"); auto result=(jstring)env->NewObject(cls,ctor,bytes,encoding);
    env->DeleteLocalRef(bytes); env->DeleteLocalRef(encoding); env->DeleteLocalRef(cls); return result;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_whisperbook_modular_NativeBridge_call(JNIEnv* env,jobject,jstring module,jstring path,jstring request) {
    auto name=utf8(env,module); auto p=utf8(env,path); auto r=utf8(env,request);
    if(name!="document" && name!="cast" && name!="voice" && name!="conductor") return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"unsupported\",\"message\":\"Unknown processor\"}}");
    auto lib="libwhisperbook_"+name+".so"; void* h;
    { std::lock_guard<std::mutex> lock(moduleMutex); auto it=modules.find(name);
      if(it!=modules.end()) h=it->second;
      else { h=dlopen(lib.c_str(),RTLD_NOW|RTLD_LOCAL); if(h) modules[name]=h; } }
    if(!h) return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"module_unavailable\",\"message\":\"Native processor is not installed\"}}");
    using Execute=char*(*)(const char*,const char*); using Free=void(*)(char*);
    auto execute=reinterpret_cast<Execute>(dlsym(h,("wb_"+name+"_call").c_str())); auto release=reinterpret_cast<Free>(dlsym(h,("wb_"+name+"_free").c_str()));
    if(!execute || !release) { return javaString(env,"{\"ok\":false,\"error\":{\"code\":\"abi_mismatch\",\"message\":\"Native processor interface is incompatible\"}}"); }
    char* response=execute(p.c_str(),r.c_str());
    auto output=javaString(env,response?response:"{\"ok\":false,\"error\":{\"code\":\"internal\",\"message\":\"Processor returned no result\"}}");
    if(response) release(response); return output;
}
