import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    android {
        namespace = "com.example.remotemonitor.shared"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()

        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }

        androidResources {
            enable = true
        }

        withHostTest {}
    }

    sourceSets {
        commonMain {
            kotlin.srcDir("src")
            dependencies {
                implementation(libs.compose.runtime)
                implementation(libs.compose.foundation)
                implementation(libs.compose.material3)
                implementation(libs.compose.ui)
                implementation(libs.compose.components.resources)
                implementation(libs.compose.ui.tooling.preview)
                implementation(libs.compose.hot.reload.runtime.api)
                implementation(libs.androidx.lifecycle.viewmodel.compose)
                implementation(libs.androidx.lifecycle.runtime.compose)
                api(libs.kotlinx.coroutines.core)
            }
        }

        androidMain {
            kotlin.srcDir("src@android")
            dependencies {
                api(libs.kotlinx.coroutines.android)
            }
        }

        commonTest {
            kotlin.srcDir("test")
            dependencies {
                implementation(kotlin("test"))
            }
        }

        getByName("androidHostTest") {
            kotlin.srcDir("test@android")
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "com.example.remotemonitor.resources"
    customDirectory(
        sourceSetName = "commonMain",
        directoryProvider = provider { layout.projectDirectory.dir("composeResources") },
    )
}

dependencies {
    androidRuntimeClasspath(libs.compose.ui.tooling)
}

tasks.withType<Test>().configureEach {
    val runLive = project.findProperty("runLiveApiTests")?.toString()
        ?: System.getProperty("runLiveApiTests")
    if (runLive.equals("true", ignoreCase = true)) {
        systemProperty("runLiveApiTests", "true")
    }
    listOf("runLiveDeviceTest", "hostIp", "hostPort", "hostPin").forEach { key ->
        val value = project.findProperty(key)?.toString() ?: System.getProperty(key)
        if (!value.isNullOrBlank()) {
            systemProperty(key, value)
        }
    }
}
