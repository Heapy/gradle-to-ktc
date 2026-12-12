package example.messages

import kotlinx.serialization.json.JsonPrimitive

fun greeting(): JsonPrimitive = JsonPrimitive(
    checkNotNull(object {}.javaClass.getResourceAsStream("/greeting.txt"))
        .bufferedReader().use { it.readText().trim() }
)
