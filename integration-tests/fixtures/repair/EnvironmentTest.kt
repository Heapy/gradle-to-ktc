package example.messages

import kotlin.test.Test
import kotlin.test.assertEquals

class EnvironmentTest {
    @Test fun usesTheConfiguredLanguage() {
        assertEquals("en", System.getenv("MESSAGE_LANGUAGE"))
    }
}
