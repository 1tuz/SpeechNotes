# The ONNX JNI library resolves these classes and methods by name.
-keep class ai.onnxruntime.** { *; }

# LiteRT-LM passes Kotlin data classes and callbacks through JNI.
-keep class com.google.ai.edge.litertlm.** { *; }
