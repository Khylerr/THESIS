import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin (no Android): everything that must behave exactly like the Python code.
// Unit tests compare it against shared/golden/ (made by MediaPipe/make_golden.py).
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// T5Translator uses the onnxruntime API. The app ships onnxruntime-android (same classes), so
// :core only compiles against the desktop artifact and uses it to run the tests on the PC.
// Keep this version equal to the one in app/build.gradle.kts.
val onnxruntimeVersion = "1.32.0"

dependencies {
    compileOnly("com.microsoft.onnxruntime:onnxruntime:$onnxruntimeVersion")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:$onnxruntimeVersion")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    systemProperty("golden.dir", rootProject.file("../shared/golden").absolutePath)
    systemProperty("models.dir", rootProject.file("../shared/models").absolutePath)
    systemProperty("t5.dir", rootProject.file("../models/t5_onnx").absolutePath)
    inputs.dir(rootProject.file("../shared/golden"))
    inputs.dir(rootProject.file("../shared/models"))
    testLogging {
        events("passed", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}
