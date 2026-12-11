plugins {
    // JReleaser (and other tooling) expects the standard `clean` task on the root project.
    id("base")
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.jreleaser)
}

group = "com.groundspaceteam"
version = providers.gradleProperty("version").get()

// jreleaserDeploy does not auto-stage modules — the workflow publishes every
// staging repository first, then JReleaser signs and uploads the whole layout.
val jreleaserConfigFileName =
    (findProperty("jreleaserConfigFile") as String?)
        ?: System.getenv("JRELEASER_CONFIG_FILE")
        ?: "jreleaser.yml"

jreleaser {
    dependsOnAssemble = false
    configFile.set(rootProject.layout.projectDirectory.file(jreleaserConfigFileName))
}

tasks.named("jreleaserDeploy") {
    // Intentionally no dependsOn; see .github/workflows/publish-maven-central.yml
}
