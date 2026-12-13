package com.metrolist.shared.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmartMixTest {
    @Test
    fun onlyLeastRecentlyPlayedAutoFilesMakeRoom() {
        val files = listOf(
            MixFile("pinned", 1000, 1, false),
            MixFile("new", 20, 10, true),
            MixFile("old", 30, 2, true),
        )
        assertTrue(smartMixEvictions(files, 50).isEmpty())
        assertEquals(setOf("old"), smartMixEvictions(files, 50, 25))
        assertEquals(setOf("old", "new"), smartMixEvictions(files, 0))
    }
}
