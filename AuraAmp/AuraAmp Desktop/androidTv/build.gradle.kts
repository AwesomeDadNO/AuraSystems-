plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

apply(from = rootProject.file("../../AuraBox/gradle/auraguard-helper.gradle.kts"))
apply(from = rootProject.file("../gradle/aura-sdk-android.gradle.kts"))

android {
    packaging { jniLibs { useLegacyPackaging = true } }
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("auraguard-jni").get().asFile)
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("aura-sdk-jni").get().asFile)
    namespace = "no.aura.amp.tv"
    compileSdk { version = release(37) }

    defaultConfig {
        applicationId = "no.aura.amp.tv"
        minSdk = 26
        targetSdk = 37
        versionCode = 5
        versionName = "1.0.4"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            // Signed with the debug keystore so it installs directly on Android TV / Google TV via sideload or adb.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.media3:media3-exoplayer:1.9.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.9.0")
    implementation("androidx.media3:media3-ui:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
