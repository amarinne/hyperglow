import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val traceLoggingOverride = providers.gradleProperty("traceLogging").orNull?.let { value ->
    require(value == "true" || value == "false") {
        "traceLogging must be true or false"
    }
    value.toBoolean()
}
val diagnosticIntakeUrl = providers.gradleProperty("diagnosticIntakeUrl")
    .orElse("https://reports.eza.dpdns.org/v1/reports")
val diagnosticIntakeUri = URI(diagnosticIntakeUrl.get())
require(
    diagnosticIntakeUri.scheme == "https" &&
        !diagnosticIntakeUri.host.isNullOrBlank() &&
        diagnosticIntakeUri.userInfo == null &&
        diagnosticIntakeUri.query == null &&
        diagnosticIntakeUri.fragment == null
) {
    "diagnosticIntakeUrl must be an HTTPS URL without embedded credentials"
}

val signingKeystoreFile = providers.environmentVariable("SIGNING_KEYSTORE_FILE").orNull
val signingStorePassword = providers.environmentVariable("SIGNING_STORE_PASSWORD").orNull
val signingKeyAlias = providers.environmentVariable("SIGNING_KEY_ALIAS").orNull
val signingKeyPassword = providers.environmentVariable("SIGNING_KEY_PASSWORD").orNull
val signingEnvValues = listOf(
    "SIGNING_KEYSTORE_FILE" to signingKeystoreFile,
    "SIGNING_STORE_PASSWORD" to signingStorePassword,
    "SIGNING_KEY_ALIAS" to signingKeyAlias,
    "SIGNING_KEY_PASSWORD" to signingKeyPassword
)
val anySigningEnvConfigured = signingEnvValues.any { !it.second.isNullOrBlank() }
val releaseSigningConfigured = signingEnvValues.all { !it.second.isNullOrBlank() }
if (anySigningEnvConfigured) {
    val missing = signingEnvValues.filter { it.second.isNullOrBlank() }.map { it.first }
    require(releaseSigningConfigured) {
        "Incomplete release signing environment; missing: ${missing.joinToString(", ")}"
    }
    val keystoreFile = file(requireNotNull(signingKeystoreFile))
    require(keystoreFile.isFile) {
        "SIGNING_KEYSTORE_FILE does not exist or is not a file: ${keystoreFile.path}"
    }
}

android {
    namespace = "com.eza.hyperglow"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.eza.hyperglow"
        // One UI 4.1.1 (Android 12) is still a supported Samsung target: it ships AOD 7.x, whose
        // plugin seam this module hooks. Nothing in the module needs API 33.
        minSdk = 31
        targetSdk = 37
        versionCode = 293
        versionName = "0.4.14"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField(
            "String",
            "DIAGNOSTIC_INTAKE_URL",
            "\"$diagnosticIntakeUri\""
        )
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = file(requireNotNull(signingKeystoreFile))
                storePassword = requireNotNull(signingStorePassword)
                keyAlias = requireNotNull(signingKeyAlias)
                keyPassword = requireNotNull(signingKeyPassword)
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField(
                "boolean",
                "TRACE_LOGGING_AVAILABLE",
                (traceLoggingOverride ?: true).toString()
            )
        }
        release {
            isMinifyEnabled = true
            signingConfigs.findByName("release")?.let { signingConfig = it }
            buildConfigField(
                "boolean",
                "TRACE_LOGGING_AVAILABLE",
                (traceLoggingOverride ?: true).toString()
            )
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        aidl = true
        buildConfig = true
        compose = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    val composeBom = platform("androidx.compose:compose-bom:2026.04.01")
    implementation(composeBom)
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-rc05")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.5-rc05")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    implementation("org.luckypray:dexkit:2.3.1")
    compileOnly("io.github.libxposed:api:102.0.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
