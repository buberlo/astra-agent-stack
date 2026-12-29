import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Stable signing key (see docs/apk-signing.md). When all ASTRA_* signing variables are
// set, debug and release builds are signed with the same long-lived key so that
// `adb install -r` works across CI builds. When they are absent (local development,
// fork pull requests), the default debug signing is used.
val astraSigningEnv = listOf(
    "ASTRA_KEYSTORE_FILE",
    "ASTRA_KEYSTORE_PASSWORD",
    "ASTRA_KEY_ALIAS",
    "ASTRA_KEY_PASSWORD",
).associateWith { System.getenv(it)?.takeIf(String::isNotBlank) }
val astraSigningEnabled = astraSigningEnv.values.all { it != null }
if (!astraSigningEnabled && astraSigningEnv.values.any { it != null }) {
    throw GradleException(
        "Astra signing: only some ASTRA_* signing variables are set (" +
            astraSigningEnv.filterValues { it != null }.keys.joinToString() +
            "). Set all of ASTRA_KEYSTORE_FILE, ASTRA_KEYSTORE_PASSWORD, ASTRA_KEY_ALIAS and " +
            "ASTRA_KEY_PASSWORD, or none of them to use the default debug signing.",
    )
}

android {
    namespace = "com.buberlo.astraagent"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.buberlo.astraagent"
        minSdk = 29
        targetSdk = 35
        versionCode = 121
        versionName = "2.4.0"
        ndk { abiFilters += listOf("arm64-v8a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (astraSigningEnabled) {
            create("astra") {
                storeFile = file(astraSigningEnv.getValue("ASTRA_KEYSTORE_FILE")!!)
                storePassword = astraSigningEnv.getValue("ASTRA_KEYSTORE_PASSWORD")
                keyAlias = astraSigningEnv.getValue("ASTRA_KEY_ALIAS")
                keyPassword = astraSigningEnv.getValue("ASTRA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (astraSigningEnabled) {
                signingConfig = signingConfigs.getByName("astra")
            }
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (astraSigningEnabled) {
                signingConfigs.getByName("astra")
            } else {
                // Keep local/fork release builds signed (with the debug key).
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun ensureSherpaOnnx(target: File) {
    val expected = "0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"
    if (target.isFile && target.sha256() == expected) return
    target.parentFile.mkdirs()
    val temp = File.createTempFile("sherpa-", ".part", target.parentFile)
    try {
        val url = URI("https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/${target.name}")
        url.toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 120_000
        }.getInputStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
        if (temp.sha256() != expected) throw GradleException("SHA-256 mismatch for ${target.name}")
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        temp.delete()
    }
}

val sherpaOnnxAarFile = file("libs/sherpa-onnx-static-link-onnxruntime-2.0.4.aar")
ensureSherpaOnnx(sherpaOnnxAarFile)

dependencies {
    implementation(files(sherpaOnnxAarFile))
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}

// Bundle the daemon/Termux runtime sources (same file list as scripts/provision-astra-adb.sh)
// and the sync script into the APK assets so the app can update ~/.astra-agent-stack/repo itself.
val astraRepoRoot: File = rootProject.projectDir.parentFile
val generatedAstraAssets = layout.buildDirectory.dir("generated/astraAssets")
val packageDaemonSources =
    tasks.register("packageDaemonSources") {
        val daemonPy = fileTree(astraRepoRoot.resolve("daemon/astra_daemon")) { include("*.py", "web/*") }
        val termuxSh = fileTree(astraRepoRoot.resolve("termux")) { include("*.sh") }
        val meta = files(
            astraRepoRoot.resolve("daemon/pyproject.toml"),
            astraRepoRoot.resolve("daemon/README.md"),
        )
        inputs.files(daemonPy, termuxSh, meta)
        outputs.dir(generatedAstraAssets)
        doLast {
            val outDir = generatedAstraAssets.get().asFile
            outDir.deleteRecursively()
            outDir.mkdirs()
            val names =
                (daemonPy.files.map { it.relativeTo(astraRepoRoot).invariantSeparatorsPath } +
                    listOf("daemon/pyproject.toml", "daemon/README.md") +
                    termuxSh.files.map { "termux/${it.name}" }).sorted()
            val process =
                ProcessBuilder(
                    listOf("tar", "-czf", outDir.resolve("astra-repo.tgz").absolutePath) + names,
                ).directory(astraRepoRoot)
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .apply { environment()["COPYFILE_DISABLE"] = "1" }
                    .start()
            if (process.waitFor() != 0) {
                throw GradleException("packageDaemonSources: tar failed")
            }
            astraRepoRoot.resolve("termux/sync-daemon-sources.sh")
                .copyTo(outDir.resolve("sync-daemon-sources.sh"), overwrite = true)
        }
    }

android {
    sourceSets {
        getByName("main") {
            assets.srcDir(generatedAstraAssets)
        }
    }
}

tasks.matching { it.name.matches(Regex("^(merge|package).*Assets$")) || it.name.contains("lint", ignoreCase = true) }
    .configureEach { dependsOn(packageDaemonSources) }
tasks.named("preBuild") { dependsOn(packageDaemonSources) }
