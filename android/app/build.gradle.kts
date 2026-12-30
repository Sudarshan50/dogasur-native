import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

fun loadLocalProperty(key: String, default: String): String {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        val props = Properties()
        file.inputStream().use { props.load(it) }
        props.getProperty(key)?.takeIf { it.isNotBlank() }?.let { return it }
    }
    return providers.gradleProperty(key).orNull?.takeIf { it.isNotBlank() }
        ?: System.getenv(key)?.takeIf { it.isNotBlank() }
        ?: default
}

android {
    namespace = "com.anonymous.bleunlock"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.anonymous.bleunlock"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "3.0.1"

        buildConfigField("String", "CLIENT_VERSION", "\"3.0.1\"")
        buildConfigField("String", "AUTH_API_URL", "\"${loadLocalProperty("AUTH_API_URL", "http://127.0.0.1:8787")}\"")
        buildConfigField("String", "BLE_SERVICE_UUID", "\"${loadLocalProperty("BLE_SERVICE_UUID", "6e400001-b5a3-f393-e0a9-e50e24dcca9e")}\"")
        buildConfigField("String", "BLE_WRITE_CHARACTERISTIC_UUID", "\"${loadLocalProperty("BLE_WRITE_CHARACTERISTIC_UUID", "6e400002-b5a3-f393-e0a9-e50e24dcca9e")}\"")
        buildConfigField("String", "BLE_READ_CHARACTERISTIC_UUID", "\"${loadLocalProperty("BLE_READ_CHARACTERISTIC_UUID", "6e400003-b5a3-f393-e0a9-e50e24dcca9e")}\"")
        buildConfigField("String", "BLE_WRITE_TYPE", "\"${loadLocalProperty("BLE_WRITE_TYPE", "withoutResponse")}\"")
        buildConfigField("long", "SCAN_TIMEOUT_MS", loadLocalProperty("SCAN_TIMEOUT_MS", "10000"))
        buildConfigField("long", "RESPONSE_TIMEOUT_MS", loadLocalProperty("RESPONSE_TIMEOUT_MS", "15000"))
        buildConfigField("long", "NOTIFY_SETUP_DELAY_MS", loadLocalProperty("NOTIFY_SETUP_DELAY_MS", "700"))
        buildConfigField("String", "LOG_SHARE_PASSWORD", "\"${loadLocalProperty("LOG_SHARE_PASSWORD", "")}\"")
        buildConfigField("String", "YC_DEFAULT_KEY_HEX", "\"${loadLocalProperty("YC_DEFAULT_KEY_HEX", "")}\"")
        buildConfigField("String", "YUMA_SDK_KEY_HEX", "\"${loadLocalProperty("YUMA_SDK_KEY_HEX", "")}\"")
        buildConfigField("String", "YUMA_SDK_NONCE_HEX", "\"${loadLocalProperty("YUMA_SDK_NONCE_HEX", "")}\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.security.crypto)
    implementation(libs.okhttp)

    testImplementation("junit:junit:4.13.2")
}
