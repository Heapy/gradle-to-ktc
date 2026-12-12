package example

import kotlin.test.Test
import kotlin.test.assertEquals

class JvmTest {
    @Test fun checksJvmActual() {
        assertEquals("hello jvm", greeting())
    }
}
