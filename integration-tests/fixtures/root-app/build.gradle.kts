plugins {
    kotlin("jvm") version "2.2.21"
    application
}

repositories { mavenCentral() }
application { mainClass.set("example.MainKt") }
kotlin {
    jvmToolchain(17)
    compilerOptions { allWarningsAsErrors.set(true) }
}
tasks.test {
    useJUnitPlatform()
    systemProperty("app.language", "en")
}
dependencies {
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
