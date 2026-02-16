plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jackassistant.feature.voice"
    compileSdk = 34

    defaultConfig {
        minSdk = 33
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // JSON parsing for NoteClassifier / MarkdownNoteStore (api: MarkdownNoteStore exposes Gson in its API)
    api("com.google.code.gson:gson:2.10.1")

    // OkHttp (used by ClaudeStreamingClient references in VoiceLoopOrchestrator)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Fragment (FragmentActivity used for biometric prompts)
    implementation("androidx.fragment:fragment-ktx:1.6.2")

    // Media3 (AudioPlaybackManager uses MediaItem)
    implementation("androidx.media3:media3-exoplayer:1.2.1")
    implementation("androidx.media3:media3-datasource:1.2.1")

    api(project(":core:security"))
    api(project(":core:audio"))
    api(project(":core:database"))
    api(project(":core:network"))
}
