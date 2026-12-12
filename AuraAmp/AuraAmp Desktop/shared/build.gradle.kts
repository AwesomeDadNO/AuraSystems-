import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    android {
        namespace = "no.aura.amp.shared"
        compileSdk = 37
        minSdk = 26
        androidResources { enable = true }
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.compose.runtime:runtime:1.12.2")
            api("org.jetbrains.compose.foundation:foundation:1.12.2")
            api("org.jetbrains.compose.ui:ui:1.12.2")
            api("org.jetbrains.compose.material3:material3:1.9.0")
            api("org.jetbrains.compose.material:material-icons-extended:1.7.3")
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            api("no.aura.connect:AuraConnect:1.0.0")
            implementation("io.coil-kt.coil3:coil-compose:3.6.3")
            implementation("io.coil-kt.coil3:coil-network-ktor3:3.6.3")
            implementation("io.ktor:ktor-client-core:3.6.1")
        }

        val jvmMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                compileOnly("org.json:json:20250517")
                compileOnly("net.java.dev.jna:jna:5.15.0")
            }
        }

        val desktopMain by getting {
            dependsOn(jvmMain)
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
                implementation("io.ktor:ktor-client-java:3.6.1")
                api("org.json:json:20250517")
                api("net.java.dev.jna:jna:5.15.0")
            }
        }

        val androidMain by getting {
            dependsOn(jvmMain)
            dependencies {
                implementation("io.ktor:ktor-client-okhttp:3.6.1")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
                implementation("androidx.activity:activity-compose:1.13.0")
                api("net.java.dev.jna:jna:5.15.0@aar")
            }
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
