package com.metrolist.android.ui.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AndroidMusicFolderPickerTest {
    @Test
    fun retainsTheVolumeOfTheChosenFolder() {
        assertEquals("primary:Music/Albums", deviceMusicFolderKey("primary:Music/Albums/"))
        assertEquals("primary:Music/Albums", deviceMusicFolderKey("external_primary:Music//Albums/"))
        assertEquals("abcd-1234:Music/Albums", deviceMusicFolderKey("ABCD-1234:Music/Albums"))
        assertEquals("primary:", deviceMusicFolderKey("primary:"))
    }

    @Test
    fun rendersVolumeNamesAndKeepsLegacyPreferencesReadable() {
        assertEquals("Device / Music/Albums", deviceMusicFolderLabel("primary:Music/Albums", "Device"))
        assertEquals("ABCD-1234 / Music/Albums", deviceMusicFolderLabel("abcd-1234:Music/Albums", "Device"))
        assertEquals("Music/Albums", deviceMusicFolderLabel("Music/Albums", "Device"))
    }

    @Test
    fun rejectsTreeIdsThatCannotRepresentAnIndexedFolder() {
        assertNull(deviceMusicFolderKey("Music/Albums"))
        assertNull(deviceMusicFolderKey("primary:Music/../Albums"))
        assertNull(deviceMusicFolderKey("primary:Music\nAlbums"))
        assertNull(deviceMusicFolderKey("/path:Music"))
    }
}
