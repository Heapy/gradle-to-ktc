plugins { java }

repositories {
    mavenCentral()
    maven { url = uri("https://example.invalid/repository?token=never-export-this") }
}
dependencies {
    implementation(files("vendor/unavailable.jar"))
    implementation("sample.invalid:unresolvable:1.0")
}
tasks.register("generateApi") {
    outputs.dir(layout.buildDirectory.dir("generated/api"))
    doLast { error("Inspection must never run the generator") }
}
tasks.test {
    systemProperty("api.password", "never-export-this")
    environment("API_KEY", "never-export-this")
    systemProperty("test.mode", "debug")
    systemProperty("test.binaries", layout.buildDirectory.file("generated/api/input.bin").get().asFile.absolutePath)
}
testing.suites.named<JvmTestSuite>("test") {
    useJUnitJupiter("5.13.4")
    targets.register("otherRuntime")
}
