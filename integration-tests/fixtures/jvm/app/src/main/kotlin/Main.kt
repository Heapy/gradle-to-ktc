package example.app

import example.messages.greeting
import kotlinx.serialization.json.JsonPrimitive

fun main() {
    val result: JsonPrimitive = greeting()
    println(result.content)
}
