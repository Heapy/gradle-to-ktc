package example.app

import example.messages.greeting
import kotlinx.serialization.json.JsonPrimitive

fun main() {
    val result: JsonPrimitive = greeting()
    System.out.bufferedWriter(Charsets.UTF_8).use { it.appendLine(result.content) }
}
