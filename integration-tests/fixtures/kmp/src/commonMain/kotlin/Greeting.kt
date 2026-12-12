package example

expect fun platformName(): String

fun greeting() = "hello ${platformName()}"
