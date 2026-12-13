package com.metrolist.shared.ui.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class LocalMusicFilterControlsTest {
    @Test
    fun picksMultipleFoldersWithoutDroppingStoredPathsOrAddingDuplicates() {
        val original = "Music/Albums\n\nD:/Backups"
        val result = addMusicFilterFolders(original, listOf("primary:Music/Albums", "primary:Music/Albums", "ABCD-1234:Music"))

        assertEquals(
            listOf("Music/Albums", "D:/Backups", "primary:Music/Albums", "ABCD-1234:Music"),
            musicFilterFolders(result),
        )
    }

    @Test
    fun ignoresPickerPathsThatCannotFitInOnePreferenceLine() {
        assertEquals("Music", addMusicFilterFolders("Music", listOf("", "../broken\nfolder")))
    }
}
