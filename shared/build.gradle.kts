import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.sqldelight)
    alias(libs.plugins.kotlinx.serialization)
}

sqldelight {
    databases {
        register("FamilyDatabase") {
            packageName.set("com.shamim.remotemonitor.family.db")
        }
    }
}

kotlin {
    android {
        namespace = "com.shamim.remotemonitor.shared"
        compileSdk = providers.gradleProperty("sdk.compileSdk").get().toInt()
        minSdk = providers.gradleProperty("sdk.minSdk").get().toInt()

        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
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
                implementation(libs.androidx.lifecycle.viewmodel.compose)
                implementation(libs.androidx.lifecycle.runtime.compose)
                implementation(libs.sqldelight.runtime)
                api(libs.kotlinx.coroutines.core)
            }
        }

        androidMain {
            kotlin.srcDir("src@android")
            dependencies {
                api(libs.kotlinx.coroutines.android)
                implementation("androidx.navigation:navigation-compose:2.8.8")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
                implementation(libs.sqldelight.android.driver)
                implementation(libs.sqlcipher.android)
                implementation(libs.tink.android)
                implementation(libs.onnxruntime.android)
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
            dependencies {
                implementation(libs.sqldelight.sqlite.driver)
            }
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "com.shamim.remotemonitor.resources"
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
