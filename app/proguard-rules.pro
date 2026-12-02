# R8 rules for the release build, on top of proguard-android-optimize.txt and the libraries' own consumer rules.
# Manifest components (activity, services, receiver) are kept by the rules aapt2 generates from the manifest.

# Readable, retraceable stack traces: keep line numbers, hide the source file names behind the mapping.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# JNI: bridge.cpp exports Java_com_whisperbook_modular_NativeBridge_{call,warm,probe,callDocument}, so the class
# and its native methods keep their names.
-keep class com.whisperbook.modular.NativeBridge {
    native <methods>;
}

# bridge.cpp calls a document import's observer back by name (GetMethodID "onEvent" and "isCancelled"); no Kotlin
# code calls these, so without this rule R8 would rename or remove them.
-keep interface com.whisperbook.modular.NativeDocumentObserver { *; }
-keepclassmembers class * implements com.whisperbook.modular.NativeDocumentObserver {
    public void onEvent(java.lang.String);
    public boolean isCancelled();
}
