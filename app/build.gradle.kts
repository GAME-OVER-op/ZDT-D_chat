import org.gradle.api.JavaVersion
import org.gradle.api.artifacts.ArtifactRepositoryContainer
import org.gradle.api.tasks.testing.Test
import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signingInputs = listOf("STORE_FILE", "STORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD").associateWith {
    providers.environmentVariable("CHAT_SIGNING_$it").orNull
}
val signRelease = signingInputs.values.any { !it.isNullOrEmpty() }
if (signRelease) {
    require(signingInputs.values.all { !it.isNullOrEmpty() }) { "Set all four CHAT_SIGNING_* variables" }
}
val communityRoom = providers.environmentVariable("CHAT_COMMUNITY_ROOM_ID").orNull
val communityTopic = providers.environmentVariable("CHAT_COMMUNITY_RENDEZVOUS_TOPIC").orNull
if (signRelease || communityRoom != null || communityTopic != null) {
    require(communityRoom?.matches(Regex("[0-9a-f]{16}")) == true) { "Missing or invalid CHAT_COMMUNITY_ROOM_ID" }
    require(!communityTopic.isNullOrBlank() && communityTopic.none { it in "\u0000+#" }) {
        "Missing or invalid CHAT_COMMUNITY_RENDEZVOUS_TOPIC"
    }
}
val topicBase64 = Base64.getEncoder().encodeToString((communityTopic ?: "zdtd-chat/dev/v1").toByteArray(Charsets.UTF_8))

android {
    namespace = "com.zdtd.chat"
    compileSdk { version = release(37) }

    defaultConfig {
        applicationId = "com.zdtd.chat"
        minSdk = 26
        targetSdk = 36
        versionCode = 24
        versionName = "1.10.8"
        buildConfigField("String", "COMMUNITY_ROOM_ID", "\"${communityRoom.orEmpty()}\"")
        buildConfigField("String", "COMMUNITY_TOPIC_BASE64", "\"$topicBase64\"")
        ndk { abiFilters += listOf("arm64-v8a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (signRelease) create("releaseApp") {
            storeFile = rootProject.file(signingInputs.getValue("STORE_FILE")!!)
            storePassword = signingInputs.getValue("STORE_PASSWORD")
            keyAlias = signingInputs.getValue("KEY_ALIAS")
            keyPassword = signingInputs.getValue("KEY_PASSWORD")
        }
    }

    buildTypes {
        debug { isMinifyEnabled = false }
        release {
            if (signRelease) signingConfig = signingConfigs.getByName("releaseApp")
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
        compose = true
        buildConfig = true
    }

    testOptions { unitTests { isIncludeAndroidResources = true } }
}

tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", ArtifactRepositoryContainer.MAVEN_CENTRAL_URL)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.camera:camera-camera2:1.5.0")
    implementation("androidx.camera:camera-lifecycle:1.5.0")
    implementation("androidx.camera:camera-view:1.5.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("io.github.webrtc-sdk:android:150.7871.09")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
