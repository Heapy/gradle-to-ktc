// Kotlin check() stays enabled without JVM assertion flags.
var completed = 0

fun test(name: String, run: () -> Unit) {
    try {
        run()
    } catch (failure: Throwable) {
        throw AssertionError("FAIL $name", failure)
    }
    completed++
    println("PASS $name")
}

fun expectFailure(message: String, run: () -> Unit) {
    val failure = runCatching { run() }.exceptionOrNull() ?: error("Expected failure containing '$message'")
    check(message in failure.message.orEmpty()) { "Expected '$message', got $failure" }
}
