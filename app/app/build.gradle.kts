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
        versionCode = 102
        versionName = "1.2.0"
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

dependencies {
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
