# Préserver les points d'entrée JNI et callbacks natifs
-keep class com.dedanche.acapella.NativeEngine {
    native <methods>;
    <methods>;
}
-keep interface com.dedanche.acapella.ProgressListener {
    <methods>;
}
-keep class com.dedanche.acapella.ServiceStatusBus {
    <methods>;
}

# Préserver ONNX Runtime Java/JNI
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Éviter le stripping des métadonnées utiles au diagnostic natif
-keepattributes SourceFile,LineNumberTable
