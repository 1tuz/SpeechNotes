import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

abstract class OnnxLoadVisitorFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className == "ai.onnxruntime.OnnxRuntime"

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor =
                object : MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                    override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                        if (opcode == Opcodes.INVOKESTATIC && owner == "java/lang/System" && name == "loadLibrary" && descriptor == "(Ljava/lang/String;)V") {
                            super.visitMethodInsn(opcode, "com/example/speechnotes/speech/native/NativeEngine", "loadOnnx", descriptor, false)
                        } else {
                            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                        }
                    }
                }
        }
}

androidComponents {
    onVariants { variant ->
        variant.instrumentation.transformClassesWith(OnnxLoadVisitorFactory::class.java, InstrumentationScope.ALL) {}
    }
}

val bundleEngines = providers.gradleProperty("bundleEngines").map(String::toBoolean).getOrElse(false)
val enableTinyAsr = providers.gradleProperty("enableTinyAsr")
    .map(String::toBoolean)
    .getOrElse(true)
val enableOcr = providers.gradleProperty("enableOcr")
    .map(String::toBoolean)
    .getOrElse(true)
val tinyAsrCmakeVersion = providers.gradleProperty("tinyAsrCmakeVersion").getOrElse("3.22.1")
val tinyAsrProbeDir = rootProject.file("native/telegram-tinyasr-probe/.cache")
val tinyAsrLibrary = tinyAsrProbeDir.resolve("libtinyasr.a")
val tinyAsrHeaderDir = tinyAsrProbeDir.resolve("source/include")
val ocrNcnnDir = rootProject.file("native/droidocr-ncnn/.cache/ncnn")
val ocrOpencvDir = rootProject.file("native/droidocr-ncnn/.cache/opencv")

if (enableTinyAsr) {
    require(tinyAsrLibrary.isFile) {
        "tinyasr enabled but ${tinyAsrLibrary.path} is missing; install Rust Android target and NDK, then run native/telegram-tinyasr-probe/build-arm64.sh"
    }
    require(tinyAsrHeaderDir.resolve("tinyasr.h").isFile) {
        "tinyasr enabled but ${tinyAsrHeaderDir.resolve("tinyasr.h").path} is missing; run native/telegram-tinyasr-probe/build-arm64.sh"
    }
    require(tinyAsrHeaderDir.resolve("tinylid.h").isFile) {
        "tinyasr enabled but ${tinyAsrHeaderDir.resolve("tinylid.h").path} is missing; rerun native/telegram-tinyasr-probe/build-arm64.sh"
    }
}
if (enableOcr) {
    require(ocrNcnnDir.resolve("lib/libncnn.a").isFile && ocrOpencvDir.resolve("lib/libopencv_core.a").isFile) {
        "OCR enabled but the ncnn / OpenCV Mobile archives under ${ocrNcnnDir.parentFile.path} are missing; run native/droidocr-ncnn/fetch-libs.sh"
    }
}
val nativeBuild = enableTinyAsr || enableOcr

android {
    namespace = "com.example.speechnotes"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    if (nativeBuild) ndkVersion = "27.3.13750724"
    defaultConfig {
        applicationId = "com.example.speechnotes"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.2"
    }
    if (enableTinyAsr) {
        val dir = rootProject.file("native/wren/.cache")
        require(dir.resolve("jniLibs/arm64-v8a/libwren.so").isFile) {
            "Run native/wren/build-arm64.sh to build the translation runtime"
        }
        sourceSets.getByName("main") {
            // Only native code and its notices. Never add the weights directory as an asset root.
            assets.srcDir(dir.resolve("runtime-assets"))
            jniLibs.srcDir(dir.resolve("jniLibs"))
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    // Store compressed native libraries in the APK. Android extracts them at install time.
    packaging.jniLibs.useLegacyPackaging = true
    if (!bundleEngines) {
        packaging.jniLibs.excludes += listOf(
            "wren", "mtllama", "ocr_jni", "LiteRt", "LiteRtClGlAccelerator", "litert_jni",
            "litertlm_jni", "onnxruntime", "onnxruntime4j_jni", "speaker_cluster_jni",
        ).map { "**/lib$it.so" }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    defaultConfig {
        buildConfigField("boolean", "BUNDLED_ENGINES", bundleEngines.toString())
        buildConfigField("boolean", "TINYASR_ENABLED", enableTinyAsr.toString())
        buildConfigField("boolean", "OCR_ENABLED", enableOcr.toString())
        if (nativeBuild) {
            ndk { abiFilters += "arm64-v8a" }
            externalNativeBuild {
                cmake {
                    arguments += listOfNotNull(
                        if (enableTinyAsr) "-DTINYASR_STATIC_LIBRARY=${tinyAsrLibrary.absolutePath}" else null,
                        if (enableTinyAsr) "-DTINYASR_INCLUDE_DIR=${tinyAsrHeaderDir.absolutePath}" else null,
                        if (enableOcr) "-DOCR_NCNN_DIR=${ocrNcnnDir.absolutePath}" else null,
                        if (enableOcr) "-DOCR_OPENCV_DIR=${ocrOpencvDir.absolutePath}" else null,
                    )
                }
            }
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

    if (nativeBuild) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = tinyAsrCmakeVersion
            }
        }
    }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    // LiteRT LM currently brings Fragment 1.1.0 transitively; Activity Result requires 1.3.0+.
    implementation("androidx.fragment:fragment:1.3.0")
    implementation("androidx.compose.material3:material3")
    implementation("org.commonmark:commonmark:0.32.0")
    implementation("org.commonmark:commonmark-ext-task-list-items:0.32.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.32.0")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")
    // Local QR decoding on the imported image; pure Java, no transitive dependencies.
    implementation("com.google.zxing:core:3.5.3")
    // 1.28+ генерируют SME-код (rdsvl) и падают с SIGILL на CPU без SME (эмулятор и
    // большинство устройств) — нативный краш в OrtSession.createSession от 2026-12-07;
    // 1.22.0 — последняя проверенная сборка без rdsvl.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    testImplementation("junit:junit:4.13.2")
}
