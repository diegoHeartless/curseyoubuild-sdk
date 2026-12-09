plugins {
    `kotlin-dsl`
}

// buildSrc is a separate build: it does not see the root repositories block, and the Kotlin DSL
// needs kotlin-stdlib / kotlin-reflect to compile the helper in src/main/kotlin.
repositories {
    mavenCentral()
    gradlePluginPortal()
}

// Publishing.kt uses Gradle API types (MavenPom, PublishingExtension, GenerateModuleMetadata);
// they come with kotlin-dsl, the block documents the intent.
dependencies {
    implementation(gradleApi())
}
