package example.app

import kotlin.test.Test
import kotlin.test.assertEquals

class LabelTest {
    @Test fun titleIsStable() {
        assertEquals("Conversion test", title())
    }
}
