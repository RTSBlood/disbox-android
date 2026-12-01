plugins {
    alias(libs.plugins.android.application)
}

val appVersionName = "1.0.0"

// APKs are named disbox-android-<version>-<buildType>.apk instead of app-<buildType>.apk.
base {
    archivesName = "disbox-android-$appVersionName"
}

android {
    namespace = "io.github.rtsblood.disbox"
    // androidx.core 1.19 and OkHttp 5.5 require compiling against API 37.
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.rtsblood.disbox"
        // Android 10: scoped storage + MediaStore.Downloads without legacy permissions.
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = appVersionName
    }

    buildTypes {
        release {
            // No dedicated release key: the release build (minified, WebView debugging off) is
            // signed with the machine's auto-generated debug key so it installs as-is. Updates
            // only install over a previous version signed by the same machine's debug key.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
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

    buildFeatures {
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    // Real org.json for JVM unit tests (android.jar only ships stubs).
    testImplementation(libs.org.json)
}

// Runs the injected bridge script against the exact call patterns of the live Disbox
// bundle in Node (optional: requires Node 20+ on PATH).
tasks.register<Exec>("shimTest") {
    group = "verification"
    description = "Runs the disbox_bridge.js contract tests with node --test."
    workingDir = rootDir
    commandLine("node", "--test", "tools/shim-test/bridge.test.mjs")
}
