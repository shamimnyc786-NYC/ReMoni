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
        output.outputFileName.set("KonnectedHost$variantSuffix$abiSuffix.apk")
    }
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.inputStream().use { load(it) }
    }
}

fun deployConfigValue(propName: String): String =
    providers.gradleProperty(propName).orNull?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: localProps.getProperty(propName)?.trim().orEmpty()

fun quotedBuildConfig(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val configuredVisionBaseUrl = deployConfigValue("vision.freellmapi.baseUrl")
    .ifBlank { deployConfigValue("transcriber.freellmapi.baseUrl") }
val configuredVisionToken = deployConfigValue("vision.freellmapi.apiKey")
    .ifBlank { deployConfigValue("transcriber.freellmapi.apiKey") }

// === DEPLOYMENT GUARD: Only install :androidApp (KonnectedHost) on Sole Host ===
val verifyHostInstallTarget = tasks.register("verifyHostInstallTarget") {
    group = "verification"
    description = "Allows installing :androidApp ONLY on sole host SM_A566B / 100.80.120.118."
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
        val deploySerial = deployConfigValue("deploy.host.serial")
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

            if (!isSoleHost) {
                throw GradleException(
                    "BLOCKED DEPLOYMENT: :androidApp (KonnectedHost) may ONLY be installed on Sole Host " +
                        "$soleHostModel ($soleHostIp). Refused target: $rawModel ($serial)."
                )
            }
        }
    }
}

tasks.matching { it.name.startsWith("install") && !it.name.contains("Test") }.configureEach {
    dependsOn(verifyHostInstallTarget)
}

android {
    namespace = "com.shamim.remotemonitor"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.shamim.remotemonitor"
        buildConfigField("String", "FREE_LLM_API_BASE_URL", quotedBuildConfig(configuredVisionBaseUrl))
        buildConfigField("String", "FREE_LLM_API_TOKEN", quotedBuildConfig(configuredVisionToken))
        minSdk = providers.gradleProperty("sdk.minSdk").get().toInt()
        //noinspection OldTargetApi
        targetSdk = providers.gradleProperty("sdk.targetSdk").get().toInt()
        versionCode = 1
        versionName = "1.0"
        ndk {
            // Device builds ship arm64-v8a only (A56 / S22U). x86_64 is emulator-only and is
            // included when -Pemulator is passed, keeping sideloaded APKs small.
            abiFilters.clear()
            if (project.hasProperty("emulator")) {
                abiFilters += listOf("arm64-v8a", "x86_64")
            } else {
                abiFilters += "arm64-v8a"
            }
        }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("src/AndroidManifest.xml")
            kotlin.directories.add("src")
            java.directories.add("src")
            res.directories.add("res")
        }
        getByName("test") {
            kotlin.directories.add("test")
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
        release {
            buildConfigField("String", "FREE_LLM_API_TOKEN", "\"\"")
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

tasks.register("deployKonnectedHost") {
    group = "deployment"
    description = "Builds and installs KonnectedHost.apk onto the configured Host ADB device."
    dependsOn("assembleDebug")
    val apkOutput = layout.buildDirectory.file("outputs/apk/debug/KonnectedHost.apk")
    val targetSerial = deployConfigValue("deploy.host.serial")
    val expectedModel = deployConfigValue("deploy.host.expectedModel")
    val useFastDeploy = deployConfigValue("deploy.fastdeploy").equals("true", ignoreCase = true)
    doLast {
        if (targetSerial.isBlank()) {
            throw GradleException(
                "Missing target ADB serial. Configure deploy.host.serial in local.properties " +
                        "or pass -Pdeploy.host.serial=<serial>.",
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
                    "CRITICAL ERROR: KonnectedHost.apk expects device model $expectedModel. " +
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
            if (useFastDeploy) {
                add("--deprecated-fastdeploy")
            } else {
                add("--no-streaming")
            }
            add(apkFile.absolutePath)
        }
        val installProc = ProcessBuilder(installArgs).redirectErrorStream(true).start()
        val installOutput = installProc.inputStream.bufferedReader().readText().trim()
        val installExit = installProc.waitFor()
        if (installOutput.isNotEmpty()) {
            println(installOutput)
        }
        if (installExit != 0) {
            throw GradleException(
                "Failed to install ${apkFile.name} on $targetSerial (exit=$installExit): $installOutput",
            )
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.compose)
    implementation(libs.mlkit.vision.face)
    implementation(libs.mlkit.vision.objects)
    implementation(libs.mlkit.vision.labeling)
    implementation(libs.okhttp)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(kotlin("test-junit"))
}

// Optional side-by-side QA build without replacing primary com.shamim.remotemonitor install
val qaDebugEnabled = providers.gradleProperty("qaDebug").map { it.equals("true", ignoreCase = true) }.orElse(false)
if (qaDebugEnabled.get()) {
    android {
        defaultConfig {
            applicationIdSuffix = ".qa"
        }
    }
}
