# Preserve retrace and source-context metadata. Libraries provide their own
# consumer rules; app code is referenced directly or rooted by the manifest.
-keepattributes SourceFile,LineNumberTable

# Keep real class and method names so user-submitted crash reports are readable
# without the private R8 mapping. Shrinking and optimization stay enabled.
-dontobfuscate

# WorkManager uses Room 2 to reflectively construct its generated database.
# Room 2 consumer rules keep the class but do not preserve its constructor.
-keep class androidx.work.impl.WorkDatabase_Impl {
    public <init>();
}

# WorkManager instantiates these workers by their persisted class names.
-keep class com.metrolist.android.playback.DownloadRecoveryWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
    public java.lang.Object doWork(kotlin.coroutines.Continuation);
}
-keep class com.metrolist.android.playback.SmartMixWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
    public java.lang.Object doWork(kotlin.coroutines.Continuation);
}

# Native plugin ABI rules are shared with desktop in plugin-sdk/native-host-api.pro.

# JNI calls private QuickJS callbacks and creates these objects directly.
# These supplement its Android consumer rules with a stable, unoptimized JNI ABI.
-keep class com.dokar.quickjs.QuickJs { *; }
-keep class com.dokar.quickjs.QuickJsException { *; }
-keep class com.dokar.quickjs.MemoryUsage { *; }
-keep class com.dokar.quickjs.binding.JsProperty { *; }
-keep class com.dokar.quickjs.binding.JsFunction { *; }
-keep class com.dokar.quickjs.binding.JsObject { *; }
-keep class kotlin.UByteArray { *; }

# Ktor's optional IntelliJ debugger detector references desktop-only JMX APIs.
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean

# Ktor 3.6.0's unused named-module loader and receive(KClass) overload.
# Keep this list narrow so new reflection helper classes fail the release build.
-dontwarn kotlin.reflect.full.KCallables
-dontwarn kotlin.reflect.full.KClasses
-dontwarn kotlin.reflect.full.KClassifiers
-dontwarn kotlin.reflect.jvm.ReflectJvmMapping

# ScrobbleManager uses coroutine lambdas that R8 may strip as unreachable.
-keep class com.metrolist.shared.scrobble.ScrobbleManager$** { *; }

# Strip verbose and debug Android Log calls in release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# BeatWeave's own ONNX backend stays unused; Mix runs MixBeatModel instead.
-dontwarn ai.onnxruntime.**
