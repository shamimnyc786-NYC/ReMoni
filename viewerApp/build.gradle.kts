import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.inputStream().use { load(it) }
    }
}

fun localPropString(key: String, default: String = ""): String {
    val raw = localProps.getProperty(key, default).orEmpty().trim()
    return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

android {
    namespace = "com.example.remotemonitor.viewer"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.example.remotemonitor.viewer"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"

        // Never bake developer API keys into release artifacts; see debug buildType below.
        buildConfigField("String", "DEFAULT_GEMINI_API_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_FREELLMAPI_BASE_URL", "\"http://127.0.0.1:31415/v1\"")
        buildConfigField("String", "DEFAULT_FREELLMAPI_API_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_HF_API_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_NVIDIA_API_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_MUSE_API_KEY", "\"\"")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    buildTypes {
        debug {
            buildConfigField("String", "DEFAULT_GEMINI_API_KEY", localPropString("transcriber.gemini.apiKey"))
            buildConfigField(
                "String",
                "DEFAULT_FREELLMAPI_BASE_URL",
                localPropString("transcriber.freellmapi.baseUrl", "http://127.0.0.1:31415/v1"),
            )
            buildConfigField("String", "DEFAULT_FREELLMAPI_API_KEY", localPropString("transcriber.freellmapi.apiKey"))
            buildConfigField("String", "DEFAULT_HF_API_KEY", localPropString("transcriber.huggingface.apiKey"))
            buildConfigField("String", "DEFAULT_NVIDIA_API_KEY", localPropString("transcriber.nvidia.apiKey"))
            buildConfigField("String", "DEFAULT_MUSE_API_KEY", localPropString("transcriber.muse.apiKey"))
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(kotlin("test-junit"))
}
