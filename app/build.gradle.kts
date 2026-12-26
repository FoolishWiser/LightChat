import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Optional local overrides; this file and local.properties are git-ignored.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun setting(property: String, environment: String, default: String = ""): String =
    (providers.gradleProperty(property).orNull
        ?: localProperties.getProperty(property)
        ?: System.getenv(environment)
        ?: default).trim()

fun uncheckedHttpsUrl(name: String, value: String): String {
    require(value.isEmpty() || value.startsWith("https://")) { "$name must be an https:// URL" }
    return value
}

// Public update endpoints. Gitee is the primary source for mainland China;
// GitHub is consulted when Gitee is unavailable or reports no newer release.
val updateManifestUrl = uncheckedHttpsUrl(
    "lightchat.updateManifestUrl",
    setting(
        "lightchat.updateManifestUrl",
        "LIGHTCHAT_UPDATE_MANIFEST_URL",
        "https://gitee.com/FoolishWiser/LightChat/raw/updates/update.json"
    )
)
val updateMirrorManifestUrl = uncheckedHttpsUrl(
    "lightchat.updateMirrorManifestUrl",
    setting(
        "lightchat.updateMirrorManifestUrl",
        "LIGHTCHAT_UPDATE_MIRROR_MANIFEST_URL",
        "https://raw.githubusercontent.com/FoolishWiser/LightChat/updates/update.json"
    )
)

// Robolectric downloads its Android runtime jar separately from Gradle.
// Default to Maven Central; contributors behind a slow link can select an HTTPS mirror.
val robolectricRepoUrl = uncheckedHttpsUrl(
    "lightchat.robolectricRepoUrl",
    setting(
        "lightchat.robolectricRepoUrl",
        "ROBOLECTRIC_DEPENDENCY_REPO_URL",
        "https://repo1.maven.org/maven2/"
    )
)

// Release signing is always supplied from the environment or user Gradle
// properties. No keystore, alias password or signing key is stored in the repo.
val releaseStorePath = setting("lightchat.release.storeFile", "LIGHTCHAT_RELEASE_STORE_FILE")
val releaseStorePassword = setting("lightchat.release.storePassword", "LIGHTCHAT_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = setting("lightchat.release.keyAlias", "LIGHTCHAT_RELEASE_KEY_ALIAS")
val releaseKeyPassword = setting("lightchat.release.keyPassword", "LIGHTCHAT_RELEASE_KEY_PASSWORD")
val hasReleaseSigning = listOf(releaseStorePath, releaseStorePassword, releaseKeyAlias, releaseKeyPassword).all { it.isNotBlank() }
val partiallyConfiguredSigning = listOf(releaseStorePath, releaseStorePassword, releaseKeyAlias, releaseKeyPassword).any { it.isNotBlank() } && !hasReleaseSigning

fun buildConfigString(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.qingyu.aichat"
    compileSdk = 35
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.qingyu.aichat"
        minSdk = 26
        targetSdk = 34
        versionCode = 7
        versionName = "1.4.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
        buildConfigField("String", "UPDATE_MANIFEST_URL", buildConfigString(updateManifestUrl))
        buildConfigField("String", "UPDATE_MIRROR_MANIFEST_URL", buildConfigString(updateMirrorManifestUrl))
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            // Uses the standard local Android debug keystore.
        }
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Example: ROBOLECTRIC_DEPENDENCY_REPO_URL=https://maven.aliyun.com/repository/public
            it.systemProperty("robolectric.dependency.repo.url", robolectricRepoUrl)
            it.testLogging {
                events("started", "passed", "skipped", "failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Surface incomplete signing configuration only for release tasks, so debug
// builds and unit tests work without any private signing material.
gradle.taskGraph.whenReady {
    val requestsRelease = allTasks.any { it.name in setOf("assembleRelease", "bundleRelease", "packageRelease", "signReleaseBundle") }
    if (partiallyConfiguredSigning && requestsRelease) {
        throw GradleException("Release signing is incomplete: set all LIGHTCHAT_RELEASE_* variables or none of them.")
    }
    if (requestsRelease && hasReleaseSigning && !rootProject.file(releaseStorePath).isFile) {
        throw GradleException("Release keystore not found at the path provided by LIGHTCHAT_RELEASE_STORE_FILE.")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.drawerlayout:drawerlayout:1.1.1")
    implementation("ru.noties:jlatexmath-android:0.2.0")

    testImplementation("junit:junit:4.13.2")
    // Provide a real org.json implementation for local JVM tests.
    testImplementation("org.json:json:20240303")
    // Android local tests do not expose the JDK jdk.httpserver module by default.
    testImplementation("com.sun.net.httpserver:http:20070405")
    testImplementation("org.robolectric:robolectric:4.13")
}
