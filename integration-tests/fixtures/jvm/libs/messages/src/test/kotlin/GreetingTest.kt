package example.messages

import kotlin.test.Test
import kotlin.test.assertEquals

class GreetingTest {
    @Test fun readsUtf8Resource() {
        assertEquals("gradle → ktc", greeting().content)
    }
}
