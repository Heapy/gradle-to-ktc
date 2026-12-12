plugins {
    id("com.android.application") version "9.0.0"
    kotlin("jvm") version "2.4.20" apply false
}

repositories { google(); mavenCentral() }
android {
    namespace = "example.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "example.play"
        minSdk = 24
        targetSdk = 36
        versionCode = 3
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.all { it.useJUnitPlatform() } }
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
dependencies {
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
