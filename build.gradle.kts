import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.services.ServiceReference

plugins {
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidKmpLibrary) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.kotlinx.serialization) apply false
}

// Independent Gradle invocations can otherwise rebuild the same shared classes.jar
// while another compiler is reading it. Keep the OS lock for the module task graph.
abstract class WorkspaceBuildLock : BuildService<WorkspaceBuildLock.Parameters>, AutoCloseable {
    interface Parameters : BuildServiceParameters {
        val lockFile: RegularFileProperty
    }

    private var channel: FileChannel? = null

    fun acquire() {
        val path = parameters.lockFile.get().asFile.toPath()
        Files.createDirectories(path.parent)
        val opened = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        try {
            val lock = try {
                opened.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            }
            if (lock == null) throw GradleException("Another Gradle build is using this ReMoni checkout. Retry after it finishes.")
            channel = opened
        } finally {
            if (channel == null) opened.close()
        }
    }

    override fun close() {
        channel?.close()
    }
}

abstract class AcquireWorkspaceBuildLock : DefaultTask() {
    @get:ServiceReference("workspaceBuildLock")
    abstract val workspaceLock: Property<WorkspaceBuildLock>

    @TaskAction
    fun acquire() = workspaceLock.get().acquire()
}

val workspaceBuildLock = gradle.sharedServices.registerIfAbsent("workspaceBuildLock", WorkspaceBuildLock::class) {
    parameters.lockFile.set(layout.projectDirectory.file(".gradle/remoni-build.lock"))
}
val acquireWorkspaceBuildLock = tasks.register<AcquireWorkspaceBuildLock>("acquireWorkspaceBuildLock")

subprojects {
    tasks.configureEach {
        dependsOn(acquireWorkspaceBuildLock)
        usesService(workspaceBuildLock)
    }
}

val kotlinStdlibVersion = libs.versions.kotlin.get()

allprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jetbrains.kotlin" && requested.name.startsWith("kotlin-stdlib")) {
                useVersion(kotlinStdlibVersion)
            }
        }
    }
}
