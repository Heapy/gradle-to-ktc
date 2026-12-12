package example

import kotlin.test.Test
import kotlin.test.assertEquals

class MainTest {
    @Test fun greetsInEnglish() {
        assertEquals("en", System.getProperty("app.language"))
        assertEquals("Hello, KTC", English.greet("KTC"))
    }
}
