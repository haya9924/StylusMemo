plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.stylusmemo.app"

    /**
     * Installable release builds without committing a keystore.
     *
     * Preference order: a real upload key from CI secrets / local properties; otherwise the debug
     * keystore, so `assembleRelease` always produces an APK that can be installed for testing.
     * The build type keeps a stable file name either way.
     */
    signingConfigs {
        create("release") {
            val storePath = System.getenv("STYLUSMEMO_KEYSTORE")
                ?: project.findProperty("stylusmemo.keystore") as String?
            if (!storePath.isNullOrBlank()) {
                storeFile = file(storePath)
                storePassword = System.getenv("STYLUSMEMO_KEYSTORE_PASSWORD")
                    ?: project.findProperty("stylusmemo.keystorePassword") as String?
                keyAlias = System.getenv("STYLUSMEMO_KEY_ALIAS")
                    ?: project.findProperty("stylusmemo.keyAlias") as String?
                keyPassword = System.getenv("STYLUSMEMO_KEY_PASSWORD")
                    ?: project.findProperty("stylusmemo.keyPassword") as String?
            } else {
                // Debug keystore fallback. AGP only creates it for debug builds, so a clean
                // machine (CI) would fail `assembleRelease`; the workflow generates it up front.
                // If it is still missing, fall back to signing nothing rather than failing.
                val debugStore = file(System.getenv("ANDROID_DEBUG_KEYSTORE")
                    ?: "${System.getProperty("user.home")}/.android/debug.keystore")
                if (debugStore.isFile) {
                    storeFile = debugStore
                    storePassword = "android"
                    keyAlias = "androiddebugkey"
                    keyPassword = "android"
                }
            }
        }
    }
    compileSdk = 36

    defaultConfig {
        applicationId = "com.stylusmemo.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "0.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // R8 shrinks and optimises the whole app (including Compose and the plugins reachable
            // through META-INF/services); proguard-rules.pro keeps the reflective entry points.
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            // Keep debug builds fast to assemble and easy to inspect.
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":model"))
    implementation(project(":plugin-api"))
    implementation(project(":plugins:export-markdown"))
    implementation(project(":plugins:export-ai-markdown"))
    implementation(project(":plugins:memorize"))
    implementation(project(":plugins:highlighter"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.coil.compose)

    implementation(libs.androidx.ink.authoring)
    implementation(libs.androidx.ink.rendering)
    implementation(libs.androidx.ink.strokes)
    implementation(libs.androidx.ink.brush)
    implementation(libs.androidx.ink.geometry)
    implementation(libs.androidx.ink.storage)

    implementation(libs.androidx.startup.runtime)
    implementation(libs.androidx.documentfile)
    // Applies the baseline profile packaged in app/src/main/baseline-prof.txt so the first
    // launch of the home screen is already AOT-compiled instead of interpreted.
    implementation(libs.androidx.profileinstaller)

    testImplementation(libs.junit)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
}
