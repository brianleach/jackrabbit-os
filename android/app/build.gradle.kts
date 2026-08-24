import java.util.Properties

plugins { id("com.android.application") }

val appVersion = Properties().apply {
    rootProject.file("app-version.properties").inputStream().use(::load)
}

// --- Spike: ElevenLabs voice -------------------------------------------------
// SPIKE ONLY credential handling. Do not ship this pattern: the key is baked
// into BuildConfig and therefore into the APK. Real credentials must never be
// committed; android/local.properties is gitignored and is the intended home.
//
// Three values, resolved in this order: android/local.properties, then a Gradle
// project property (-P), then an environment variable.
//
//   voice.eleven.enabled  boolean  default false  env ELEVEN_VOICE
//   eleven.apiKey         string   default ""     env ELEVEN_API_KEY
//   eleven.agentId        string   default ""     env ELEVEN_AGENT_ID
//
// Example android/local.properties entries:
//   voice.eleven.enabled=true
//   eleven.apiKey=sk_...
//   eleven.agentId=agent_...
val spikeLocalProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use(::load)
}

fun spikeProperty(key: String, environmentVariable: String): String? =
    spikeLocalProperties.getProperty(key)
        ?: project.findProperty(key) as String?
        ?: System.getenv(environmentVariable)

fun spikeStringLiteral(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val spikeElevenEnabled =
    spikeProperty("voice.eleven.enabled", "ELEVEN_VOICE")?.trim()?.toBoolean() ?: false
val spikeElevenApiKey = spikeProperty("eleven.apiKey", "ELEVEN_API_KEY")?.trim().orEmpty()
val spikeElevenAgentId = spikeProperty("eleven.agentId", "ELEVEN_AGENT_ID")?.trim().orEmpty()
// -----------------------------------------------------------------------------

android {
    namespace = "com.resonolabs.voice"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.resonolabs.voice"
        minSdk = 31
        targetSdk = 36
        ndk { abiFilters += listOf("arm64-v8a") }
        versionCode = appVersion.getProperty("VERSION_CODE").toInt()
        versionName = appVersion.getProperty("VERSION_NAME")

        // Spike only: ElevenLabs voice flag and credentials. See the block above.
        buildConfigField("boolean", "VOICE_ELEVEN", spikeElevenEnabled.toString())
        buildConfigField("String", "ELEVEN_API_KEY", spikeStringLiteral(spikeElevenApiKey))
        buildConfigField("String", "ELEVEN_AGENT_ID", spikeStringLiteral(spikeElevenAgentId))
    }

    buildFeatures { buildConfig = true }

    buildTypes {
        debug {
            applicationIdSuffix = ".engineering"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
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
}

dependencies {
    implementation(project(":core:design"))
    implementation(project(":core:input"))
    implementation(project(":core:power"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:voice"))
    // Spike only: alternate ElevenLabs voice page, gated by BuildConfig.VOICE_ELEVEN.
    implementation(project(":feature:voice-eleven"))
    implementation(project(":feature:cards"))
    implementation(project(":feature:camera"))
    implementation(project(":feature:creation-import"))
    implementation(project(":feature:background-run"))
    implementation(project(":core:motor"))
    implementation(project(":runtime-host"))
    testImplementation("junit:junit:4.13.2")
}
