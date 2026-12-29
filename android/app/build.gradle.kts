import groovy.json.JsonSlurper
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.baselineprofile)
}

val meloraDebugAbi = providers.gradleProperty("melora.debugAbi").orNull
require(meloraDebugAbi == null || meloraDebugAbi == "x86_64") {
    "melora.debugAbi currently supports only x86_64."
}
fun meloraAbiFor(buildType: String?) = if (buildType == "debug") meloraDebugAbi ?: "arm64-v8a" else "arm64-v8a"

android {
    namespace = "com.leyu.melora"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.leyu.melora"
        minSdk = 26
        targetSdk = 37
        versionCode = 34
        versionName = "0.3.4"
        testInstrumentationRunner = "com.leyu.melora.IsolatedTestRunner"
    }

    // 仅显式提供正式密钥时签名，绝不退回 debug key。CI 发布前校验四项环境变量。
    val releaseKeystore = providers.environmentVariable("MELORA_KEYSTORE_PATH").orNull
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("MELORA_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("MELORA_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("MELORA_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        // debug 独立包名：与正式包共存互不影响，各自独立数据
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // defaultConfig 与 buildType 的 ABI 会合并；在同一层选择，避免模拟器包混入 ARM 库。
    buildTypes.configureEach {
        ndk.abiFilters += meloraAbiFor(name)
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Dependency AARs may carry colliding generic META-INF license files. The complete,
    // versioned license/notice archive is packaged as assets/licenses/manifest.json instead;
    // About page and lightweight coverage checks both read that single source.
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

// Baseline Profile插件先从release复制构建类型，须在DSL最终阶段设置隔离包名，防止initWith覆盖。
androidComponents.finalizeDsl { extension ->
    extension.buildTypes.matching { it.name in setOf("benchmarkRelease", "nonMinifiedRelease") }.forEach {
        it.applicationIdSuffix = ".benchmark"
        it.signingConfig = extension.signingConfigs.getByName("debug")
        // 采集基线和测帧共用隔离曲库，不进入日常安装包。
        extension.sourceSets.getByName(it.name).apply {
            kotlin.directories.add("src/benchmarkRelease/java")
            manifest.srcFile("src/benchmarkRelease/AndroidManifest.xml")
        }
    }
}

abstract class BuildMeloraAudio @Inject constructor(private val execOperations: ExecOperations) : DefaultTask() {
    @get:Input
    abstract val abi: Property<String>

    @get:Input
    abstract val minApi: Property<Int>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val ndkInfo: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val buildScript: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jniSource: RegularFileProperty

    @get:Internal
    abstract val cacheDirectory: DirectoryProperty

    @get:Internal
    abstract val offline: Property<Boolean>

    @get:OutputDirectory
    abstract val jniLibsDirectory: DirectoryProperty

    @TaskAction
    fun build() {
        execOperations.exec {
            commandLine(
                "bash",
                buildScript.get().asFile.absolutePath,
                ndkInfo.get().asFile.parentFile.absolutePath,
                abi.get(),
                minApi.get(),
                cacheDirectory.get().asFile.absolutePath,
                jniSource.get().asFile.absolutePath,
                jniLibsDirectory.get().asFile.absolutePath,
                offline.get(),
            )
        }
    }
}

abstract class BuildMeloraUsbAudio @Inject constructor(private val execOperations: ExecOperations) : DefaultTask() {
    @get:Input
    abstract val abi: Property<String>

    @get:Input
    abstract val minApi: Property<Int>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val ndkInfo: RegularFileProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: DirectoryProperty

    @get:OutputDirectory
    abstract val jniLibsDirectory: DirectoryProperty

    @TaskAction
    fun build() {
        val target = when (abi.get()) {
            "arm64-v8a" -> "aarch64-linux-android"
            "x86_64" -> "x86_64-linux-android"
            else -> error("Unsupported ABI: ${abi.get()}")
        }
        val toolsDir = ndkInfo.get().asFile.parentFile.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin")
        val clang = toolsDir.resolve("$target${minApi.get()}-clang")
        val strip = toolsDir.resolve("llvm-strip")
        val outSo = jniLibsDirectory.get().asFile.resolve("${abi.get()}/libmelora_usb_audio.so")
        val src = sources.get().asFile
        outSo.parentFile.mkdirs()
        execOperations.exec {
            commandLine(
                clang.absolutePath,
                "-std=c11",
                "-Os",
                "-fPIC",
                "-fvisibility=hidden",
                "-ffunction-sections",
                "-fdata-sections",
                "-Wall",
                "-Werror",
                "-shared",
                "-Wl,--no-undefined,--gc-sections,--pack-dyn-relocs=android,-Bsymbolic-functions,-z,max-page-size=16384",
                "-Wl,-soname,libmelora_usb_audio.so",
                src.resolve("uac_core.c"),
                src.resolve("dsd_packer.c"),
                src.resolve("usb_audio_jni.c"),
                "-lm",
                "-llog",
                "-o",
                outSo.absolutePath,
            )
        }
        execOperations.exec {
            commandLine(strip.absolutePath, "--strip-unneeded", outSo.absolutePath)
        }
    }
}

// Android 与 JVM 回归均加载同一份 DSP 源码，测试不使用 Kotlin 替代品。
abstract class BuildMeloraDsp : Exec() {
    @get:OutputDirectory
    abstract val libraries: DirectoryProperty

    @get:Optional @get:OutputDirectory
    abstract val notices: DirectoryProperty
}

val dspSource = layout.projectDirectory.dir("src/main/rust")
val rustVersion = providers.exec { commandLine("rustc", "--version") }.standardOutput.asText
val rustLibraryNotice = providers.exec { commandLine("rustc", "--print", "sysroot") }
    .standardOutput.asText.map { File(it.trim(), "share/doc/rust/COPYRIGHT-library.html") }
val hostDsp = tasks.register<BuildMeloraDsp>("buildHostMeloraDsp") {
    libraries.set(layout.buildDirectory.dir("hostDsp"))
    inputs.dir(dspSource)
    inputs.property("rustc", rustVersion)
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine("bash", dspSource.file("build.sh").asFile, libraries.get().asFile, temporaryDir, "host")
}
tasks.withType<Test>().configureEach {
    inputs.files(hostDsp)
    systemProperty("java.library.path", hostDsp.get().libraries.get().asFile.absolutePath)
}

val ffmpegCacheDirectory = providers.gradleProperty("melora.ffmpegCacheDir")
    .map { rootProject.file(it) }
    .orElse(gradle.gradleUserHomeDir.resolve("caches/melora-ffmpeg"))
val offlineBuild = gradle.startParameter.isOffline
val androidNdkInfo = androidComponents.sdkComponents.ndkDirectory.map { it.file("source.properties") }
androidComponents.onVariants { variant ->
    val variantAbi = meloraAbiFor(variant.buildType)
    val variantName = variant.name
    val dsp = tasks.register<BuildMeloraDsp>("build${variantName.replaceFirstChar(Char::uppercaseChar)}MeloraDsp") {
        libraries.set(layout.buildDirectory.dir("generated/meloraDsp/$variantName/$variantAbi"))
        inputs.dir(dspSource)
        inputs.file(androidNdkInfo)
        inputs.file(rustLibraryNotice)
        inputs.property("rustc", rustVersion)
        val notice = rustLibraryNotice.get()
        val assets = notices
        doLast { notice.copyTo(assets.file("licenses/COPYRIGHT-library.html").get().asFile, overwrite = true) }
        commandLine("bash", dspSource.file("build.sh").asFile, libraries.get().asFile.resolve(variantAbi),
            temporaryDir, variantAbi, androidNdkInfo.get().asFile.parentFile, variant.minSdk.apiLevel)
    }
    variant.sources.jniLibs?.addGeneratedSourceDirectory(dsp, BuildMeloraDsp::libraries)
    variant.sources.assets?.addGeneratedSourceDirectory(dsp, BuildMeloraDsp::notices)
    val buildAudio = tasks.register<BuildMeloraAudio>("build${variantName.replaceFirstChar(Char::uppercaseChar)}MeloraAudio") {
        abi.set(variantAbi)
        minApi.set(variant.minSdk.apiLevel)
        ndkInfo.set(androidNdkInfo)
        buildScript.set(rootProject.layout.projectDirectory.file("tools/audio/build-android.sh"))
        jniSource.set(layout.projectDirectory.file("src/main/cpp/melora_audio.c"))
        cacheDirectory.fileProvider(ffmpegCacheDirectory)
        offline.set(offlineBuild)
        jniLibsDirectory.set(layout.buildDirectory.dir("generated/meloraAudio/$variantName/$variantAbi"))
    }
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildAudio, BuildMeloraAudio::jniLibsDirectory)
    val buildUsbAudio = tasks.register<BuildMeloraUsbAudio>("build${variantName.replaceFirstChar(Char::uppercaseChar)}MeloraUsbAudio") {
        abi.set(variantAbi)
        minApi.set(variant.minSdk.apiLevel)
        ndkInfo.set(androidNdkInfo)
        sources.set(layout.projectDirectory.dir("src/main/cpp/usb"))
        jniLibsDirectory.set(layout.buildDirectory.dir("generated/meloraUsbAudio/$variantName/$variantAbi"))
    }
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildUsbAudio, BuildMeloraUsbAudio::jniLibsDirectory)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(project(":quickjs-android"))
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.kotlinx.serialization.bom))
    constraints {
        // Activity/Compose 的系统返回事件仍沿用已验证版本。
        implementation(libs.androidx.navigationevent.compose)
        // Media3 传递引入的 Guava 需使用修复 GHSA-xxph-c9ww-hj94 的 Android 版本。
        implementation(libs.guava)
        // OkHttp/Coil 的共享 I/O 依赖统一到已核验的稳定补丁，不引入第二套实现。
        implementation(libs.okio)
    }
    implementation(libs.haze.blur)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)

    testImplementation(libs.junit)
    testImplementation(libs.json.test)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    baselineProfile(project(":baselineprofile"))
}

// 实际解析图每次构建都检查；不能依赖Agent本地日志或只检查手写implementation列表。
val verifyBundledLicenses = tasks.register("verifyBundledLicenses") {
    group = "verification"
    description = "Verify offline notices cover resolved Android runtime dependencies"
    val manifest = layout.projectDirectory.file("src/main/assets/licenses/manifest.json")
    inputs.file(manifest)
    doLast {
        val root = JsonSlurper().parse(manifest.asFile) as Map<*, *>
        val entries = root["entries"] as List<*>
        val patterns = entries.flatMap { (it as Map<*, *>)["artifactPatterns"] as? List<*> ?: emptyList<Any>() }
            .map { pattern -> Regex("^" + pattern.toString().split('*').joinToString(".*", transform = Regex::escape) + "$") }
        val modules = listOf("debugRuntimeClasspath", "releaseRuntimeClasspath").flatMap { name ->
            configurations.getByName(name).incoming.resolutionResult.allComponents.mapNotNull { component ->
                (component.id as? ModuleComponentIdentifier)?.let { "${it.group}:${it.module}:${it.version}" }
            }
        }.distinct().sorted()
        val reviewed = (root["resolvedModules"] as List<*>).map { it.toString() }.toSet()
        check(modules.toSet() == reviewed) {
            "Runtime dependencies changed; review/update licenses/manifest.json. Added: ${modules.toSet() - reviewed}; removed: ${reviewed - modules.toSet()}"
        }
        val missing = modules.filter { module -> patterns.none { it.matches(module.substringBeforeLast(':')) } }
        check(missing.isEmpty()) { "Missing bundled third-party notices: ${missing.joinToString()}" }
        val report = layout.buildDirectory.file("reports/licenses/runtime-dependencies.txt").get().asFile
        report.parentFile.mkdirs()
        report.writeText(modules.joinToString("\n", postfix = "\n"))
        logger.lifecycle("Bundled notices cover ${modules.size} resolved Android runtime modules")
    }
}
tasks.named("preBuild") { dependsOn(verifyBundledLicenses) }
