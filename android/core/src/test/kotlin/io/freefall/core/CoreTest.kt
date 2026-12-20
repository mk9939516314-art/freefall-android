package io.freefall.core

import kotlin.test.Test
import kotlin.test.assertEquals

class CoreTest {
    @Test fun allSpecs() = assertEquals(0, CoreSpecs.runAll(), "CoreSpecs failures (see output)")
}
