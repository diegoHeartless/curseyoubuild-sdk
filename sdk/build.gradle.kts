import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
    signing
}

group = "com.curseyoubuild"
version = rootProject.version

android {
    namespace = "com.curseyoubuild.sdk"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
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
        create<MavenPublication>("release") {
            afterEvaluate { from(components["release"]) }
            artifactId = "curseyoubuild-sdk"
            pom {
                name.set("curseyoubuild-sdk")
                description.set(
                    "Debug-only embedded MCP server for Android apps: inspect and drive the running app over loopback HTTP (UI, input, logs, crashes, network, prefs, SQLite, files, checks).",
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
    sign(publishing.publications["release"])
}
