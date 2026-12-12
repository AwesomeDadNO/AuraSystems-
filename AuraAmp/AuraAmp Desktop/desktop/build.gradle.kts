import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val windowsRuntime by configurations.creating {
    extendsFrom(configurations.runtimeClasspath.get())
    exclude(group = "org.jetbrains.skiko", module = "skiko-awt-runtime-macos-arm64")
    exclude(group = "org.jetbrains.skiko", module = "skiko-awt-runtime-macos-x64")
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation("uk.co.caprica:vlcj:4.12.1")
    windowsRuntime(compose.desktop.windows_x64)
    testImplementation(kotlin("test"))
    testImplementation(compose.desktop.currentOs)
    testImplementation("org.json:json:20250517")
}

val packagingJdk = providers.gradleProperty("aura.packagingJdk").orNull
    ?: javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }.get().metadata.installationPath.asFile.absolutePath

val onMac = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)
val macArch = if (System.getProperty("os.arch") == "aarch64") "arm64" else "x64"
val macMediaLibrary = layout.buildDirectory.file("native/libauraamp-media-keys.dylib")
val compileMacMediaKeys = tasks.register<Exec>("compileMacMediaKeys") {
    onlyIf { onMac }
    val source = layout.projectDirectory.file("src/main/native/AuraMediaKeys.m")
    inputs.file(source)
    outputs.file(macMediaLibrary)
    doFirst { macMediaLibrary.get().asFile.parentFile.mkdirs() }
    commandLine(
        "xcrun", "clang", "-dynamiclib", "-fobjc-arc", "-mmacosx-version-min=11.0",
        "-framework", "Foundation", "-framework", "MediaPlayer", source.asFile.absolutePath,
        "-o", macMediaLibrary.get().asFile.absolutePath,
    )
}

val guardModule = rootProject.file("../../AuraGuard")
val guardGo = listOf("/opt/homebrew/bin/go", "/usr/local/go/bin/go").firstOrNull { file(it).canExecute() } ?: "go"

fun registerGuardGoTask(task: String, target: Provider<RegularFile>, os: String, arch: String, keyHelper: Boolean) =
    tasks.register<Exec>(task) {
        val keySource = File(guardModule, "platform/desktop/keychain_windows.go")
        if (keyHelper) inputs.file(keySource)
        else inputs.files(fileTree(guardModule) { include("go.mod", "go.sum", "**/*.go"); exclude("**/*_test.go") })
        outputs.file(target)
        workingDir = guardModule
        environment(mapOf("GOOS" to os, "GOARCH" to arch, "CGO_ENABLED" to "0"))
        doFirst { target.get().asFile.parentFile.mkdirs() }
        val args = mutableListOf(guardGo, "build", "-trimpath")
        if (os == "windows") args.add("-ldflags=-H=windowsgui")
        args.addAll(listOf("-o", target.get().asFile.absolutePath,
            if (keyHelper) keySource.absolutePath else "./cmd/auraguard-client"))
        commandLine(args)
    }

val macGuardFolder = layout.buildDirectory.dir("auraguard-macos")
val macGuardTransport = registerGuardGoTask("buildAuraGuardMacTransport", macGuardFolder.map { it.file("auraguard-client") },
    "darwin", if (macArch == "arm64") "arm64" else "amd64", false)
val macGuardKeys = tasks.register<Exec>("buildAuraGuardMacKeys") {
    val source = File(guardModule, "platform/desktop/keychain.swift")
    val target = macGuardFolder.map { it.file("auraguard-keychain") }
    inputs.file(source)
    outputs.file(target)
    doFirst { target.get().asFile.parentFile.mkdirs() }
    commandLine("xcrun", "swiftc", "-target", "${if (macArch == "arm64") "arm64" else "x86_64"}-apple-macos13.0",
        source.path, "-o", target.get().asFile.path)
}
val winGuardFolder = layout.buildDirectory.dir("auraguard-windows")
val winGuardTransport = registerGuardGoTask("buildAuraGuardWindowsTransport", winGuardFolder.map { it.file("auraguard-client.exe") }, "windows", "amd64", false)
val winGuardKeys = registerGuardGoTask("buildAuraGuardWindowsKeys", winGuardFolder.map { it.file("auraguard-keychain.exe") }, "windows", "amd64", true)

extra["auraRepoPath"] = rootProject.file("../..").absolutePath
apply(from = rootProject.file("../gradle/tailscale.gradle"))

val stagedAppResources = tasks.register<Sync>("stageAppResources") {
    val resourcesDir = layout.projectDirectory.dir("resources")
    val localLibVlc = layout.projectDirectory.dir("resources/macos-$macArch/libvlc").asFile
    val siblingLibVlc = rootProject.file("../../AuraBox/desktop/resources/macos-$macArch/libvlc")
    if (resourcesDir.asFile.isDirectory) {
        from(resourcesDir)
    }
    if (onMac) {
        dependsOn(compileMacMediaKeys, macGuardTransport, macGuardKeys)
        from(macGuardFolder) { into("macos-$macArch") }
        from(macMediaLibrary) { into("macos-$macArch") }
        if (!localLibVlc.isDirectory && siblingLibVlc.isDirectory) {
            from(siblingLibVlc) { into("macos-$macArch/libvlc") }
        }
    }
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
        dependsOn(winGuardTransport, winGuardKeys)
        from(winGuardFolder) { into("windows-x64") }
    }
    dependsOn("buildAuraAmpTailnetDesktop", "buildAuraSdkDesktop")
    val platformFolder = when {
        onMac -> "macos-$macArch"
        System.getProperty("os.name").startsWith("Windows", true) -> "windows-x64"
        else -> "linux-" + if (System.getProperty("os.arch") == "aarch64") "arm64" else "x64"
    }
    from(layout.buildDirectory.dir("tailscale")) { into(platformFolder) }
    from(layout.buildDirectory.dir("aura-sdk")) { into(platformFolder) }
    into(layout.buildDirectory.dir("aura-app-resources"))
}

compose.desktop {
    application {
        mainClass = "no.aura.amp.desktop.MainKt"
        javaHome = packagingJdk

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "AuraAmp Desktop"
            appResourcesRootDir.set(layout.dir(stagedAppResources.map { it.destinationDir }))
            packageVersion = "1.0.11"
            description = "AuraAmp – Hi-Res Desktop & TV Music Player"
            vendor = "AuraSystems"
            modules("java.net.http", "java.prefs", "jdk.unsupported")

            macOS {
                bundleID = "no.aura.amp.desktop"
                dockName = "AuraAmp"
                iconFile.set(project.file("icons/AuraAmp.icns"))
            }
            windows {
                menuGroup = "AuraSystems"
                upgradeUuid = "A4B7C2D1-6E31-48F2-9D1C-8A5E7F0B2C19"
            }
            linux {
                packageName = "auraamp-desktop"
            }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}

tasks.withType<JavaExec>().configureEach {
    if (name == "run") {
        dependsOn(stagedAppResources)
        if (onMac) {
            systemProperty(
                "compose.application.resources.dir",
                layout.buildDirectory.dir("aura-app-resources/macos-$macArch").get().asFile.absolutePath,
            )
        }
    }
}

tasks.withType<Test>().configureEach {
    dependsOn("buildAuraSdkDesktop")
    systemProperty(
        "aura.sdk.lib.dir",
        layout.buildDirectory.dir("aura-sdk").get().asFile.absolutePath,
    )
}

// Off-screen visual verification task (renders Artist Showcase, RemotePlay, Search, Lyrics, Server PNGs).
tasks.register<JavaExec>("snapshot") {
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("no.aura.amp.desktop.SnapshotKt")
    args(layout.buildDirectory.dir("snapshots").get().asFile.absolutePath)
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}

// Headless end-to-end check of the bundled libVLC audio engine (loads dylibs and plays a generated WAV).
tasks.register<JavaExec>("vlcSmoke") {
    group = "verification"
    dependsOn(stagedAppResources)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("no.aura.amp.desktop.VlcSmokeKt")
    if (onMac) {
        systemProperty(
            "compose.application.resources.dir",
            layout.buildDirectory.dir("aura-app-resources/macos-$macArch").get().asFile.absolutePath,
        )
    }
    systemProperty("aura.vlcDebug", "1")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}

// Cross-platform Windows x64 runnable Uber-JAR (can be built on macOS/Linux without jpackage/WiX).
val packageWindowsUberJar = tasks.register<Jar>("packageWindowsUberJar") {
    group = "distribution"
    description = "Builds a runnable Windows x64 Uber-JAR with Skiko Windows runtime bundled."
    dependsOn(tasks.named("classes"))
    archiveFileName.set("AuraAmp-Windows-x64.jar")
    destinationDirectory.set(layout.buildDirectory.dir("distributions/windows"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    isZip64 = true
    manifest {
        attributes["Main-Class"] = "no.aura.amp.desktop.MainKt"
    }
    dependsOn(winGuardTransport, winGuardKeys)
    from(winGuardFolder) { into("auraguard/windows-x64") }
    from(sourceSets.main.get().output)
    from({
        windowsRuntime.resolve().map { file ->
            if (file.isDirectory) file else zipTree(file)
        }
    }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/MANIFEST.MF")
    }
}

val packageWindowsBundle = tasks.register<Zip>("packageWindowsBundle") {
    group = "distribution"
    description = "Creates AuraAmp-Windows-x64.zip with runnable JAR and Windows launcher script."
    dependsOn(packageWindowsUberJar)
    archiveFileName.set("AuraAmp-Windows-x64.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from(packageWindowsUberJar.flatMap { it.archiveFile })
    val batFile = layout.buildDirectory.file("distributions/windows/Run-AuraAmp.bat")
    doFirst {
        val f = batFile.get().asFile
        f.parentFile.mkdirs()
        f.writeText(
            """
            @echo off
            setlocal
            cd /d "%~dp0"
            where javaw >nul 2>&1
            if %errorlevel%==0 (
                start "" javaw -Xmx1024m -jar "AuraAmp-Windows-x64.jar"
                exit /b 0
            )
            where java >nul 2>&1
            if %errorlevel%==0 (
                java -Xmx1024m -jar "AuraAmp-Windows-x64.jar"
                exit /b %errorlevel%
            )
            echo Java 17 or newer is required to run AuraAmp Desktop.
            echo Download Temurin 21 from https://adoptium.net/
            pause
            """.trimIndent().replace("\n", "\r\n") + "\r\n",
        )
    }
    from(batFile)
}
