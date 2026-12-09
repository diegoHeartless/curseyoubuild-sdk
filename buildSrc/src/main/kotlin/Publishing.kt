// Build logic on buildSrc's classpath, callable from every module script.
// It lives in Kotlin source and not in a .gradle.kts script attached with apply(from = …): such a
// script is compiled in isolation, and its functions are invisible to the scripts that apply it.

import org.gradle.api.Project
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPom
import org.gradle.api.publish.tasks.GenerateModuleMetadata

/**
 * POM metadata required by Maven Central (url, license, developers, scm), overridable with
 * -P (POM_URL, POM_DEVELOPER_*, POM_SCM_*).
 *
 * The receiver is the module's own `Project`: reading properties through it avoids relying on
 * Gradle's internal DefaultMavenPom, which is not public API.
 */
fun Project.fillCentralPom(pom: MavenPom) {
    val prop = { name: String -> findProperty(name) as String? }
    val repoUrl = prop("POM_URL") ?: "https://github.com/diegoHeartless/curseyoubuild-sdk"
    with(pom) {
        url.set(repoUrl)
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set(prop("POM_DEVELOPER_ID") ?: "diegoHeartless")
                name.set(prop("POM_DEVELOPER_NAME") ?: "Curse You Build")
                url.set(prop("POM_DEVELOPER_URL") ?: repoUrl)
            }
        }
        scm {
            url.set(prop("POM_SCM_URL") ?: repoUrl)
            connection.set(
                prop("POM_SCM_CONNECTION")
                    ?: "scm:git:git://github.com/diegoHeartless/curseyoubuild-sdk.git",
            )
            developerConnection.set(
                prop("POM_SCM_DEVELOPER_CONNECTION")
                    ?: "scm:git:ssh://git@github.com/diegoHeartless/curseyoubuild-sdk.git",
            )
        }
    }
}

/**
 * A local `build/staging-deploy` Maven repository that JReleaser signs and uploads to the Sonatype
 * Central Publisher Portal (see jreleaser.yml and .github/workflows/publish-maven-central.yml).
 *
 * Gradle module metadata is switched off: Central wants artifact + POM + sources + javadoc (and
 * their .asc files), and the extra .module file would be one more unverified file.
 */
fun Project.stagingRepositoryForCentral() {
    tasks.withType(GenerateModuleMetadata::class.java).configureEach { isEnabled = false }
    extensions.configure(PublishingExtension::class.java) {
        repositories {
            maven {
                name = "staging"
                url = uri(layout.buildDirectory.dir("staging-deploy"))
            }
        }
    }
}
