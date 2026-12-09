// Shared publishing block for protocol, client and sdk.
//
// 1. POM metadata required by Maven Central: name, description, url, license, developers, scm.
//    Overridable with -P / ~/.gradle/gradle.properties (POM_URL, POM_DEVELOPER_*, POM_SCM_*).
// 2. A local `staging` repository (build/staging-deploy) that JReleaser signs and uploads to the
//    Sonatype Central Portal (see jreleaser.yml and .github/workflows/publish-maven-central.yml).

fun MavenPom.fillPom() {
    val repoUrl = (findProperty("POM_URL") as String?)
        ?: "https://github.com/diegoHeartless/curseyoubuild-sdk"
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
            id.set((findProperty("POM_DEVELOPER_ID") as String?) ?: "diegoHeartless")
            name.set((findProperty("POM_DEVELOPER_NAME") as String?) ?: "Curse You Build")
        }
    }
    scm {
        val scmUrl = (findProperty("POM_SCM_URL") as String?) ?: repoUrl
        url.set(scmUrl)
        connection.set(
            (findProperty("POM_SCM_CONNECTION") as String?)
                ?: "scm:git:git://github.com/diegoHeartless/curseyoubuild-sdk.git",
        )
        developerConnection.set(
            (findProperty("POM_SCM_DEVELOPER_CONNECTION") as String?)
                ?: "scm:git:ssh://git@github.com/diegoHeartless/curseyoubuild-sdk.git",
        )
    }
}

// Central wants a fully signed layout and does not need Gradle module metadata: without it the
// staged repository holds only the primary artifact, POM, sources and javadoc (plus their .asc).
fun Project.centralStagingRepository() {
    tasks.withType<org.gradle.api.publish.tasks.GenerateModuleMetadata>().configureEach {
        enabled = false
    }
    publishing {
        repositories {
            maven {
                name = "staging"
                url = uri(layout.buildDirectory.dir("staging-deploy"))
            }
        }
    }
}
