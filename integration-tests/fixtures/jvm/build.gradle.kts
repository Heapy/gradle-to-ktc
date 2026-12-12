plugins {
    base
    kotlin("jvm") version "2.4.20" apply false
}
subprojects {
    repositories { mavenCentral() }
    tasks.withType<JavaCompile>().configureEach { options.release.set(17) }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
}
