plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.1.20"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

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
        version = providers.gradleProperty("pluginVersion")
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

tasks {
    wrapper {
        gradleVersion = "8.10.2"
    }
}
