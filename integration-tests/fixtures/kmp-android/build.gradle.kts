plugins {
    kotlin("multiplatform") version "2.4.20"
    id("com.android.kotlin.multiplatform.library") version "9.0.0"
}

repositories { google(); mavenCentral() }
kotlin {
    jvm()
    androidLibrary {
        namespace = "example.shared"
        compileSdk = 36
        minSdk = 24
        withHostTestBuilder {}.configure {}
        compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
    jvmToolchain(17)
    sourceSets {
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmTest.dependencies { implementation(kotlin("test-junit5")) }
        getByName("androidHostTest").dependencies { implementation(kotlin("test-junit5")) }
    }
}
tasks.withType<Test>().configureEach { useJUnitPlatform() }
