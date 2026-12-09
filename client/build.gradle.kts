import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `maven-publish`
    signing
}

group = "com.curseyoubuild"
version = rootProject.version

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
    withJavadocJar()
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":protocol"))
    testImplementation(libs.junit)
}

// POM metadata (name, description, url, license, developers, scm) comes from the shared script.
apply(from = rootProject.file("gradle/publishing.gradle.kts"))

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifactId = "curseyoubuild-client"
            pom {
                name.set("curseyoubuild-client")
                description.set(
                    "Agent-side client of Curse You Build: loopback discovery, JSON-RPC and REST calls, persisted pairing tokens, OpenAI tool bridging.",
                )
                fillPom()
            }
        }
    }
}

centralStagingRepository()

// GPG: sign only when a secret key is available (locally via signing.* properties, in CI via
// ORG_GRADLE_PROJECT_signing.*). Plain builds and staged JReleaser runs stay keyless.
signing {
    isRequired = false
    val signingKey = findProperty("signing.key") as String?
    val signingKeyId = findProperty("signing.keyId") as String?
    val signingPassword = findProperty("signing.password") as String?
    if (!signingKey.isNullOrBlank()) {
        useInMemoryPgpKeys(signingKeyId, signingKey, signingPassword)
    }
    sign(publishing.publications["maven"])
}
