package io.freefall.core

import kotlin.test.Test
import kotlin.test.assertEquals

class CoreTest {
    @Test fun linesSpec() = assertEquals(0, LinesSpec.runAll(), "LinesSpec failures")
}
