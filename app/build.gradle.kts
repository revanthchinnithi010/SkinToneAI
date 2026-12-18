import java.net.URL
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.skintoneai"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.skintoneai"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
}


val skinModelFile = layout.projectDirectory.file("src/main/assets/selfie_multiclass_256x256.tflite")
val downloadSkinModel by tasks.registering {
    outputs.file(skinModelFile)
    doLast {
        val model = skinModelFile.asFile
        if (!model.exists() || model.length() != 16371837L) {
            model.parentFile.mkdirs()
            val url = URL("https://storage.googleapis.com/mediapipe-models/image_segmenter/selfie_multiclass_256x256/float32/1/selfie_multiclass_256x256.tflite")
            url.openStream().use { input -> model.outputStream().use { output -> input.copyTo(output) } }
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(model.readBytes()).joinToString("") { "%02x".format(it) }
        check(digest == "c6748b1253a99067ef71f7e26ca71096cd449baefa8f101900ea23016507e0e0") {
            "Skin segmentation model checksum mismatch"
        }
    }
}
tasks.named("preBuild").configure { dependsOn(downloadSkinModel) }
