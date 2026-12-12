import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.lanqi.weiassist.mtproto"
    compileSdk { version = release(37) }
    defaultConfig { minSdk = 26 }
}

abstract class BuildMtproto @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val sourceDir: DirectoryProperty

    @get:Internal
    abstract val ndkDir: DirectoryProperty

    @get:Input
    abstract val abis: ListProperty<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val src = sourceDir.get().asFile
        if (!src.resolve("go.mod").isFile) {
            throw GradleException("mtproto's source is missing: run `git submodule update --init mtproto/upstream`")
        }
        val os = System.getProperty("os.name").lowercase()
        val host = when {
            os.startsWith("mac") -> "darwin-x86_64" // also on Apple silicon: the NDK names its one macOS build so
            os.startsWith("windows") -> "windows-x86_64"
            else -> "linux-x86_64"
        }
        val bin = ndkDir.get().asFile.resolve("toolchains/llvm/prebuilt/$host/bin")
        val out = outputDir.get().asFile.also { it.deleteRecursively(); it.mkdirs() }
        exec.exec { workingDir = src; commandLine("go", "mod", "tidy") }
        for (abi in abis.get()) {
            val (goarch, clang) = when (abi) {
                "arm64-v8a" -> "arm64" to "aarch64-linux-android"
                "x86_64" -> "amd64" to "x86_64-linux-android"
                "armeabi-v7a" -> "arm" to "armv7a-linux-androideabi"
                "x86" -> "386" to "i686-linux-android"
                else -> throw GradleException("mtproto: unknown ABI $abi")
            }
            val cc = bin.resolve("${clang}26-clang" + if (host.startsWith("windows")) ".cmd" else "")
            val target = out.resolve("$abi/libmtproto.so").also { it.parentFile.mkdirs() }
            exec.exec {
                workingDir = src
                environment("CGO_ENABLED", "1")
                environment("GOOS", "android")
                environment("GOARCH", goarch)
                if (goarch == "arm") environment("GOARM", "7")
                environment("CC", cc.absolutePath)
                commandLine("go", "build", "-trimpath", "-buildvcs=false", "-ldflags", "-s -w", "-o", target.absolutePath, ".")
            }
        }
    }
}

val buildMtproto = tasks.register<BuildMtproto>("buildMtproto") {
    sourceDir.set(layout.projectDirectory.dir("helper"))
    sources.from(fileTree("helper"))
    ndkDir.set(androidComponents.sdkComponents.ndkDirectory)
    abis.set(listOf("arm64-v8a"))
    outputDir.set(layout.buildDirectory.dir("generated/mtproto/jniLibs"))
}

androidComponents {
    onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(buildMtproto, BuildMtproto::outputDir) }
}
