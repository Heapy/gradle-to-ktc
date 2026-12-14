pluginManagement {
    repositories {
        mavenCentral()
        maven { url = uri("https://repo1.maven.org/maven2/") }
        gradlePluginPortal()
    }
}
rootProject.name = "example"
include(":app", ":core")
project(":core").projectDir = file("libs/messages")
