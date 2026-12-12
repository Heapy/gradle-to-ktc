package example

import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidTest {
    @Test fun checksAndroidActual() {
        assertEquals("hello android", greeting())
    }
}
