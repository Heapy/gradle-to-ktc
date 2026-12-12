pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
rootProject.name = "example"
include(":app", ":core")
project(":core").projectDir = file("libs/messages")
