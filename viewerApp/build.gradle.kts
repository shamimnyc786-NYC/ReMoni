import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.FilterConfiguration
import java.io.File
import java.util.Properties
import java.util.concurrent.TimeUnit

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinx.serialization)
}

extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    val variantSuffix = if (variant.name == "debug") "" else "-${variant.name}"
    variant.outputs.forEach { output ->
        val abi = output.filters
            .firstOrNull { it.filterType == FilterConfiguration.FilterType.ABI }
            ?.identifier
        val abiSuffix = if (abi.isNullOrBlank()) "" else "-$abi"
        @Suppress("UnstableApiUsage")
        output.outputFileName.set("KonnectedMilon$variantSuffix$abiSuffix.apk")
    }
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.inputStream().use { load(it) }
    }
}

fun localPropString(key: String, default: String = ""): String {
    val prop = localProps.getProperty(key)?.trim()
    val envKey = when (key) {
        "transcriber.freellmapi.apiKey" -> System.getenv("FREELLMAPI_API_KEY")
        "transcriber.freellmapi.baseUrl" -> System.getenv("FREELLMAPI_BASE_URL")
        "transcriber.gemini.apiKey" -> System.getenv("GEMINI_API_KEY") ?: System.getenv("GOOGLE_API_KEY")
        "transcriber.nvidia.apiKey" -> System.getenv("NVIDIA_API_KEY")
        else -> null
    }?.trim()
    val raw = prop.takeUnless { it.isNullOrBlank() }
        ?: envKey.takeUnless { it.isNullOrBlank() }
        ?: default
    return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

fun deployConfigValue(propName: String): String =
    providers.gradleProperty(propName).orNull?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: localProps.getProperty(propName)?.trim().orEmpty()

// === DEPLOYMENT GUARD: Never install :viewerApp (KonnectedMilon) on Sole Host ===
val verifyViewerInstallTarget = tasks.register("verifyViewerInstallTarget") {
    group = "verification"
    description = "Blocks installing :viewerApp onto sole host SM_A566B / 100.80.120.118."
    notCompatibleWithConfigurationCache("Executes dynamic adb process queries.")

    doLast {
        val soleHostIp = "100.80.120.118"
        val soleHostModel = "SM_A566B"
        val adb = run {
            val androidHome = System.getenv("ANDROID_HOME")
            if (!androidHome.isNullOrBlank()) {
                val candidate = File(
                    androidHome,
                    if (System.getProperty("os.name").lowercase().contains("win")) "platform-tools/adb.exe" else "platform-tools/adb"
                )
                if (candidate.isFile) candidate.absolutePath else "adb"
            } else {
                "adb"
            }
        }

        fun runAdb(vararg args: String): String {
            val proc = ProcessBuilder(listOf(adb) + args).redirectErrorStream(true).start()
            val reader = proc.inputStream.bufferedReader()
            val out = StringBuilder()
            val finished = proc.waitFor(3, TimeUnit.SECONDS)
            if (finished) {
                out.append(reader.readText())
            } else {
                proc.destroyForcibly()
            }
            return out.toString().trim()
        }

        val injected = providers.gradleProperty("android.injected.device.serials").orNull
        val env = providers.environmentVariable("ANDROID_SERIAL").orNull
        val deploySerial = deployConfigValue("deploy.viewer.serial")
        val explicit = (injected ?: env ?: deploySerial.takeIf { it.isNotBlank() })
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

        val targetSerials = if (explicit.isNotEmpty()) {
            explicit
        } else {
            runAdb("devices")
                .lineSequence()
                .filter { it.endsWith("\tdevice") }
                .map { it.substringBefore("\t").trim() }
                .toList()
        }

        for (serial in targetSerials) {
            val rawModel = runAdb("-s", serial, "shell", "getprop", "ro.product.model")
            val normModel = rawModel.uppercase().replace("-", "_")
            val ipAddr = runAdb("-s", serial, "shell", "ip", "-4", "addr")

            val isSoleHost = serial.startsWith("$soleHostIp:") ||
                ipAddr.contains(soleHostIp) ||
                normModel.contains(soleHostModel)

            if (isSoleHost) {
                throw GradleException(
                    "BLOCKED DEPLOYMENT: :viewerApp (KonnectedMilon) must NEVER be installed on Sole Host " +
                        "$rawModel ($serial / $soleHostIp). Select SM_S908U1 (100.83.234.40:5555) or emulator-5554."
                )
            }
        }
    }
}

tasks.matching { it.name.startsWith("install") && !it.name.contains("Test") }.configureEach {
    dependsOn(verifyViewerInstallTarget)
}

android {
    namespace = "com.shamim.remotemonitor.viewer"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.shamim.remotemonitor.viewer"
        minSdk = providers.gradleProperty("sdk.minSdk").get().toInt()
        //noinspection OldTargetApi
        targetSdk = providers.gradleProperty("sdk.targetSdk").get().toInt()
        versionCode = 1
        versionName = "1.0"

        // Never bake developer API keys into release artifacts; see debug buildType below.
        buildConfigField("String", "DEFAULT_GEMINI_API_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_FREELLMAPI_BASE_URL", "\"http://127.0.0.1:3001/v1\"")
        buildConfigField("String", "DEFAULT_FREELLMAPI_API_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_HF_API_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_NVIDIA_API_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_MUSE_API_KEY", "\"\"")
        ndk {
            // Device builds ship arm64-v8a only (S22U). x86_64 is emulator-only and is included
            // when -Pemulator is passed, keeping sideloaded APKs small.
            abiFilters.clear()
            if (project.hasProperty("emulator")) {
                abiFilters += listOf("arm64-v8a", "x86_64")
            } else {
                abiFilters += "arm64-v8a"
            }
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
                localPropString("transcriber.freellmapi.baseUrl", "http://127.0.0.1:3001/v1"),
            )
            buildConfigField("String", "DEFAULT_FREELLMAPI_API_KEY", localPropString("transcriber.freellmapi.apiKey"))
            buildConfigField("String", "DEFAULT_HF_API_KEY", localPropString("transcriber.huggingface.apiKey"))
            buildConfigField("String", "DEFAULT_NVIDIA_API_KEY", localPropString("transcriber.nvidia.apiKey"))
            buildConfigField("String", "DEFAULT_MUSE_API_KEY", localPropString("transcriber.muse.apiKey"))
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    bundle {
        language { enableSplit = true }
        density { enableSplit = true }
        abi { enableSplit = true }
    }
}

tasks.register("deployKonnectedMilon") {
    group = "deployment"
    description = "Builds and installs KonnectedMilon.apk onto the configured Viewer ADB device."
    dependsOn("assembleDebug")
    val apkOutput = layout.buildDirectory.file("outputs/apk/debug/KonnectedMilon.apk")
    val targetSerial = deployConfigValue("deploy.viewer.serial")
    val expectedModel = deployConfigValue("deploy.viewer.expectedModel")
    doLast {
        if (targetSerial.isBlank()) {
            throw GradleException(
                "Missing target ADB serial. Configure deploy.viewer.serial in local.properties " +
                        "or pass -Pdeploy.viewer.serial=<serial>.",
            )
        }
        if (expectedModel.isNotBlank()) {
            val pb =
                ProcessBuilder("adb", "-s", targetSerial, "shell", "getprop", "ro.product.model")
            pb.redirectErrorStream(true)
            val p = pb.start()
            val modelRaw = p.inputStream.bufferedReader().readText().trim()
            val modelExit = p.waitFor()
            if (modelExit != 0) {
                throw GradleException(
                    "Failed to query ro.product.model on $targetSerial (exit=$modelExit): $modelRaw",
                )
            }
            val modelNorm = modelRaw.replace('_', '-')
            val expectedNorm = expectedModel.replace('_', '-')
            if (!modelNorm.equals(expectedNorm, ignoreCase = true)) {
                throw GradleException(
                    "CRITICAL ERROR: KonnectedMilon.apk expects device model $expectedModel. " +
                            "Target device $targetSerial model was '$modelRaw'.",
                )
            }
            println("Cross-install guard passed: Device $targetSerial model is $modelRaw ($expectedModel).")
        }

        val apkFile = apkOutput.get().asFile
        if (!apkFile.isFile) {
            throw GradleException("APK not found at ${apkFile.absolutePath}")
        }
        val installArgs = buildList {
            add("adb")
            add("-s")
            add(targetSerial)
            add("install")
            add("-r")
            add("--no-streaming")
            add(apkFile.absolutePath)
        }
        val installExit = ProcessBuilder(installArgs).inheritIO().start().waitFor()
        if (installExit != 0) {
            throw GradleException("Failed to install ${apkFile.name} on $targetSerial (exit=$installExit)")
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.datastore.preferences.core)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.kotlinx.coroutines.test)
    // android.jar only ships org.json stubs; JVM unit tests need the real implementation.
    testImplementation("org.json:json:20261213")
}
