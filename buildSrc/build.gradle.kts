plugins {
    `kotlin-dsl`
}

// Publishing.kt uses Gradle API types (MavenPom, PublishingExtension, GenerateModuleMetadata);
// they come with kotlin-dsl, the block documents the intent.
dependencies {
    implementation(gradleApi())
}
