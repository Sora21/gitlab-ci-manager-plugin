import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.1.20"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

val pluginVersionProvider = providers.gradleProperty("pluginVersion")
val skipVersionBump = providers.gradleProperty("skipVersionBump").map { it.toBoolean() }.orElse(false)

group = providers.gradleProperty("pluginGroup").get()
version = pluginVersionProvider.get()

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        create(
            providers.gradleProperty("platformType"),
            providers.gradleProperty("platformVersion")
        )
        pluginVerifier()
    }
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation("junit:junit:4.13.2")
}

kotlin {
    jvmToolchain(21)
}

intellijPlatform {
    pluginConfiguration {
        name = providers.gradleProperty("pluginName")
        version = pluginVersionProvider
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
        description = """
            View and manage self-hosted GitLab CI/CD pipelines directly inside IntelliJ IDEA 2025.
            Supports viewing pipelines and jobs, live/fetched job logs, running new pipelines with variables,
            retrying/canceling pipelines and jobs, playing manual jobs, self-signed SSL certificates, and HTTP proxies.
        """.trimIndent()
    }
    buildSearchableOptions = false
}

abstract class BumpPluginVersionTask : DefaultTask() {
    @get:Input
    abstract val currentVersion: Property<String>

    @get:Input
    abstract val skipBump: Property<Boolean>

    @get:Internal
    abstract val propertiesFile: RegularFileProperty

    @TaskAction
    fun bump() {
        if (skipBump.get()) return
        val file = propertiesFile.get().asFile
        val current = currentVersion.get().trim()
        val regex = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)(.*)$")
        val match = regex.matchEntire(current) ?: return
        val major = match.groupValues[1]
        val minor = match.groupValues[2]
        val nextPatch = match.groupValues[3].toInt() + 1
        val suffix = match.groupValues[4]
        val nextVersion = "$major.$minor.$nextPatch$suffix"

        val updated = file.readLines().joinToString("\n") { line ->
            if (line.trimStart().startsWith("pluginVersion")) {
                "pluginVersion = $nextVersion"
            } else {
                line
            }
        } + "\n"
        file.writeText(updated)
        logger.lifecycle("Bumped pluginVersion in gradle.properties: $current -> $nextVersion")
    }
}

val bumpPluginVersion = tasks.register<BumpPluginVersionTask>("bumpPluginVersion") {
    outputs.upToDateWhen { false }
    currentVersion.set(pluginVersionProvider)
    skipBump.set(skipVersionBump)
    propertiesFile.set(layout.projectDirectory.file("gradle.properties"))
}

tasks {
    wrapper {
        gradleVersion = "9.9.4"
    }

    buildPlugin {
        val distDir = layout.buildDirectory.dir("distributions")
        doFirst {
            distDir.get().asFile.listFiles { f -> f.isFile && f.extension == "zip" }?.forEach { it.delete() }
        }
        finalizedBy(bumpPluginVersion)
    }
}
