import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/** Runs git in the project folder; null when git or the history isn't there (e.g. a source zip). */
fun git(vararg args: String): String? = runCatching {
    providers.exec { commandLine("git", *args); isIgnoreExitValue = true }.standardOutput.asText.get().trim().ifEmpty { null }
}.getOrNull()

// Versions come from git: the code is the number of commits (so every update installs over the last), and the name is
// the latest release tag (vMAJOR.MINOR) plus the commits since it, e.g. v0.2 + 3 commits = 0.2.3. Tag v0.3 to start 0.3.0.
// GitHub tags each release with its full name (v0.2.3), which isn't a starting point, so those are left out.
val lastTag = git("describe", "--tags", "--abbrev=0", "--match", "v[0-9]*", "--exclude", "v*.*.*")
// Without the whole history (no git, or a shallow clone such as CI's default) the numbers come out too low, and the
// build won't install over the copy on the phone: say so.
if (git("rev-parse", "--is-shallow-repository") != "false")
    logger.warn("Awake: no full git history here, so the version code and name are placeholders. Use a full clone.")
val appVersionCode = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1
val appVersionName = if (lastTag == null) "0.1.$appVersionCode"
    else lastTag.removePrefix("v") + "." + (git("rev-list", "--count", "$lastTag..HEAD") ?: "0")

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "dev.awake"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "dev.awake"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
    }

    // GitHub signs with the key from its AWAKE_KEYSTORE secret; a computer signs with its own debug key.
    signingConfigs {
        System.getenv("AWAKE_KEYSTORE_FILE")?.let { key ->
            getByName("debug") {
                storeFile = file(key); storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
            }
        }
    }

    buildTypes {
        getByName("release") { isMinifyEnabled = false }
    }

    kotlin {
        compilerOptions {
            jvmTarget = JvmTarget.fromTarget("17")
            optIn.addAll(
                "androidx.compose.material3.ExperimentalMaterial3Api",
                "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        aidl = true // the Island (com.sameerasw.island)
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.systemProperty("robolectric.pixelCopyRenderMode", "hardware") } // so that the glass is in the pictures
        }
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.core.ktx)
    implementation(libs.play.services.auth)
    implementation(libs.androidx.work)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    // Bundled model: works offline, no Google Play services download.
    implementation(libs.mlkit.face)
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)
    implementation(libs.gson)
}
