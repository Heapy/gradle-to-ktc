plugins {
    kotlin("multiplatform") version "2.4.20"
}

repositories { mavenCentral() }
kotlin {
    compilerOptions { allWarningsAsErrors.set(true) }
    jvm()
    linuxX64()
    jvmToolchain(17)
    sourceSets {
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmTest.dependencies { implementation(kotlin("test-junit5")) }
    }
}
tasks.withType<Test>().configureEach { useJUnitPlatform() }
