plugins { id("com.android.library") }

android {
    namespace = "com.resonolabs.feature.voiceeleven"
    compileSdk = 36

    defaultConfig { minSdk = 31 }

    buildFeatures { buildConfig = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:design"))
    implementation(project(":core:input"))
    implementation(project(":runtime-host"))
    // ElevenLabs Agents (hosted STT + turn taking + TTS). Brings LiveKit/WebRTC,
    // OkHttp, Gson, and kotlinx-coroutines in transitively at runtime.
    implementation("io.elevenlabs:elevenlabs-android:0.12.1")
    // The SDK declares coroutines as a runtime-only dependency, so the compile
    // classpath needs it declared here for suspendCancellableCoroutine and friends.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
}
