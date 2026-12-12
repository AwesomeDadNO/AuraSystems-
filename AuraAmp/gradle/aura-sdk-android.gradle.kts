import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

val auraServerRoot = listOf(
    rootProject.file("../AuraServer"),
    rootProject.file("../../AuraServer"),
    rootProject.file("../../../AuraServer"),
).firstOrNull { File(it, "crates/aura-sdk/Cargo.toml").isFile }
    ?: error("Could not locate AuraServer/crates/aura-sdk from ${rootProject.projectDir}")

val rustSdkDir = File(auraServerRoot, "crates/aura-sdk")

val cargoBin = listOf(
    File(System.getProperty("user.home"), ".cargo/bin/cargo").absolutePath,
    "/opt/homebrew/bin/cargo",
    "/usr/local/bin/cargo",
).firstOrNull { File(it).canExecute() }
    ?: System.getenv("PATH").orEmpty().split(File.pathSeparator)
        .map { File(it, if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "cargo.exe" else "cargo") }
        .firstOrNull { it.canExecute() }?.absolutePath
    ?: "cargo"

fun resolveNdkLlvmBin(): File {
    val localProps = Properties()
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.isFile) {
        localPropsFile.inputStream().use { localProps.load(it) }
    }

    val sdkNdkParents = listOfNotNull(
        System.getenv("ANDROID_HOME"),
        System.getenv("ANDROID_SDK_ROOT"),
        localProps.getProperty("sdk.dir"),
        File(System.getProperty("user.home"), "Library/Android/sdk").absolutePath,
    ).distinct().map { File(it, "ndk") }.filter { it.isDirectory }

    val highestSdkNdk = sdkNdkParents
        .flatMap { dir -> dir.listFiles()?.filter { it.isDirectory } ?: emptyList() }
        .maxWithOrNull(compareBy<File>(
            { it.name.split('.', '-', '_').map { seg -> seg.toIntOrNull() ?: -1 }.getOrElse(0) { -1 } },
            { it.name.split('.', '-', '_').map { seg -> seg.toIntOrNull() ?: -1 }.getOrElse(1) { -1 } },
            { it.name.split('.', '-', '_').map { seg -> seg.toIntOrNull() ?: -1 }.getOrElse(2) { -1 } },
            { it.name },
        ))

    val ndkCandidates = listOfNotNull(
        System.getenv("ANDROID_NDK_HOME")?.takeIf { it.isNotBlank() }?.let(::File),
        System.getenv("ANDROID_NDK_ROOT")?.takeIf { it.isNotBlank() }?.let(::File),
        localProps.getProperty("ndk.dir")?.takeIf { it.isNotBlank() }?.let(::File),
        highestSdkNdk,
        File("/opt/homebrew/share/android-ndk"),
        File("/usr/local/share/android-ndk"),
    )

    val ndkDir = ndkCandidates
        .mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
        .firstOrNull { File(it, "toolchains/llvm/prebuilt").isDirectory }
        ?: error(
            "Android NDK not found. Install via `brew install --cask android-ndk` or set ANDROID_NDK_HOME / ndk.dir."
        )

    val prebuiltDir = File(ndkDir, "toolchains/llvm/prebuilt")
    val hostTags = listOf("darwin-arm64", "darwin-x86_64", "linux-x86_64", "windows-x86_64")
    val hostBin = hostTags.map { File(prebuiltDir, "$it/bin") }.firstOrNull { it.isDirectory }
        ?: prebuiltDir.listFiles()?.firstOrNull { File(it, "bin").isDirectory }?.let { File(it, "bin") }
        ?: error("Android NDK LLVM prebuilt bin directory not found under $prebuiltDir")

    return hostBin
}

data class AndroidSdkTarget(
    val taskName: String,
    val abi: String,
    val rustTarget: String,
    val ccEnv: String,
    val arEnv: String,
    val ranlibEnv: String,
    val linkerEnv: String,
    val clangName: String,
    val rustflagsEnv: String? = null,
    val rustflagsVal: String? = null,
)

val sdkAndroidVariants = listOf(
    AndroidSdkTarget(
        taskName = "buildAuraSdkAndroidArm64",
        abi = "arm64-v8a",
        rustTarget = "aarch64-linux-android",
        ccEnv = "CC_aarch64_linux_android",
        arEnv = "AR_aarch64_linux_android",
        ranlibEnv = "RANLIB_aarch64_linux_android",
        linkerEnv = "CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER",
        clangName = "aarch64-linux-android26-clang",
        rustflagsEnv = "CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS",
        rustflagsVal = "-C link-arg=-Wl,-z,max-page-size=16384",
    ),
    AndroidSdkTarget(
        taskName = "buildAuraSdkAndroidArm32",
        abi = "armeabi-v7a",
        rustTarget = "armv7-linux-androideabi",
        ccEnv = "CC_armv7_linux_androideabi",
        arEnv = "AR_armv7_linux_androideabi",
        ranlibEnv = "RANLIB_armv7_linux_androideabi",
        linkerEnv = "CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER",
        clangName = "armv7a-linux-androideabi26-clang",
    ),
)

val sdkAndroidTasks = sdkAndroidVariants.map { spec ->
    tasks.register<Exec>(spec.taskName) {
        group = "build"
        val outFile = layout.buildDirectory.file("aura-sdk-jni/${spec.abi}/libaura_sdk.so")
        inputs.files(
            fileTree(rustSdkDir) { include("Cargo.toml", "src/**/*.rs") },
            File(auraServerRoot, "Cargo.lock"),
        )
        outputs.file(outFile)
        workingDir = rustSdkDir
        commandLine(cargoBin, "build", "-p", "aura-sdk", "--release", "--locked", "--target", spec.rustTarget)

        doFirst {
            val llvmBin = resolveNdkLlvmBin()
            val isWin = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
            val ext = if (isWin) ".cmd" else ""
            val exeExt = if (isWin) ".exe" else ""
            val clang = File(llvmBin, spec.clangName + ext)
            val ar = File(llvmBin, "llvm-ar$exeExt")
            val ranlib = File(llvmBin, "llvm-ranlib$exeExt")
            require(clang.isFile) { "Missing NDK clang compiler: ${clang.absolutePath}" }
            require(ar.isFile) { "Missing NDK llvm-ar: ${ar.absolutePath}" }

            environment(spec.ccEnv, clang.absolutePath)
            environment(spec.linkerEnv, clang.absolutePath)
            environment(spec.arEnv, ar.absolutePath)
            if (ranlib.isFile) {
                environment(spec.ranlibEnv, ranlib.absolutePath)
            }
            if (spec.rustflagsEnv != null && spec.rustflagsVal != null) {
                environment(spec.rustflagsEnv, spec.rustflagsVal)
            }
        }

        doLast {
            val builtLib = File(auraServerRoot, "target/${spec.rustTarget}/release/libaura_sdk.so")
            require(builtLib.isFile) { "Expected compiled library not found: ${builtLib.absolutePath}" }
            val dest = outFile.get().asFile
            dest.parentFile.mkdirs()
            Files.copy(builtLib.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(sdkAndroidTasks)
}
