plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.homeassistant.android.common)
    alias(libs.plugins.homeassistant.android.compose)
}

val homeAssistantAndroidPushUrl = providers.gradleProperty("homeAssistantAndroidPushUrl").get()
val homeAssistantAndroidRateLimitUrl = providers.gradleProperty("homeAssistantAndroidRateLimitUrl").get()

val versionName = project.version.toString()
val versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1

android {
    namespace = "io.homeassistant.companion.android.common"

    defaultConfig {
        buildConfigField("String", "PUSH_URL", "\"$homeAssistantAndroidPushUrl\"")
        buildConfigField("String", "RATE_LIMIT_URL", "\"$homeAssistantAndroidRateLimitUrl\"")
        buildConfigField("String", "VERSION_NAME", "\"$versionName-$versionCode\"")

        consumerProguardFiles("consumer-rules.pro")
    }

    sourceSets {
        // Adds exported schema location as test app assets.
        getByName("androidTest").assets.directories += "$projectDir/schemas"
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    api(libs.mdi.icons)

    implementation(libs.kotlin.stdlib)
    implementation(libs.kotlin.reflect)
    implementation(libs.kotlinx.coroutines.core)

    implementation(libs.appcompat)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.media)

    api(libs.androidx.room.runtime)
    api(libs.androidx.room.paging)
    ksp(libs.androidx.room.compiler)
    ksp(project(":provides-sensor-processor"))

    api(libs.androidx.work.runtime.ktx)

    // TODO should not expose retrofit outside of common https://github.com/home-assistant/android/issues/5421
    api(platform(libs.retrofit.bom))
    api(libs.retrofit)
    implementation(libs.retrofit.converter.kotlinx.serialization)
    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp.android)
    implementation(libs.okhttp.logging.interceptor)
    // XSalsa20 and Poly1305 for the encryption of webhooks (libsodium's crypto_secretbox)
    implementation(libs.bouncycastle.bcprov)
    implementation(libs.android.beacon.library)

    implementation(libs.emojiJava) {
        exclude(group = "org.json", module = "json")
    }

    androidTestImplementation(libs.bundles.androidx.test)
    androidTestImplementation(libs.androidx.room.testing)

    testImplementation(libs.androidx.work.testing)

    // This fix an issue: provided Metadata instance has version 2.1.0, while maximum supported version is 2.0.0. To support newer versions, update the kotlinx-metadata-jvm library
    lintChecks(libs.androidx.runtime.lint)

    implementation(libs.compose.material3)
    lintChecks(libs.compose.lint.checks)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource.okhttp)
    // The play-services-cronet dependency is excluded here because each app flavor provides its own Cronet implementation:
    // - full: uses Google Play Services Cronet (dynamically loaded via GMS)
    // - minimal: uses embedded Cronet (bundled in the APK)
    implementation(libs.media3.datasource.cronet) {
        exclude(group = "com.google.android.gms", module = "play-services-cronet")
    }
    implementation(libs.cronet)

    // Force patched protobuf-javalite version to fix CVE-2024-7254 (DoS via StackOverflow in nested groups/map fields)
    implementation(libs.protobuf.javalite)
}
