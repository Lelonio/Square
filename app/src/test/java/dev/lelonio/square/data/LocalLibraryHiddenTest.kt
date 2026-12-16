package dev.lelonio.square.data

import org.junit.Assert.*
import org.junit.Test

class LocalLibraryHiddenTest {
    private val root = "/storage/emulated/0"

    @Test fun hidesFilesInTheFolderAndTheFoldersUnderIt() {
        val hidden = setOf("$root/WhatsApp/Media/WhatsApp Voice Notes")
        assertTrue(LocalLibrary.isHidden("$root/WhatsApp/Media/WhatsApp Voice Notes/PTT-1.opus", hidden))
        assertTrue(LocalLibrary.isHidden("$root/WhatsApp/Media/WhatsApp Voice Notes/202451/PTT-2.opus", hidden))
    }

    @Test fun keepsFilesOutsideAndInFoldersThatOnlyShareTheName() {
        val hidden = setOf("$root/Music/Rock")
        assertFalse(LocalLibrary.isHidden("$root/Music/song.mp3", hidden))
        assertFalse(LocalLibrary.isHidden("$root/Music/Rockabilly/song.mp3", hidden))
        assertFalse(LocalLibrary.isHidden(null, hidden))
        assertFalse(LocalLibrary.isHidden("$root/Music/Rock/song.mp3", emptySet()))
    }

    @Test fun ignoresCaseAndATrailingSlash() {
        assertTrue(LocalLibrary.isHidden("$root/music/rock/song.mp3", setOf("$root/Music/Rock/")))
    }

    private val storage = LocalLibrary.EXTERNAL_STORAGE_AUTHORITY
    private val downloads = LocalLibrary.DOWNLOADS_AUTHORITY

    @Test fun turnsStorageIdsIntoPaths() {
        assertEquals("$root/Music/Rock", LocalLibrary.folderOfTreeId(storage, "primary:Music/Rock", root))
        assertEquals(root, LocalLibrary.folderOfTreeId(storage, "primary:", root))
        assertEquals("$root/Documents/Notes", LocalLibrary.folderOfTreeId(storage, "home:Notes", root))
        assertEquals("/storage/1A2B-3C4D/Music", LocalLibrary.folderOfTreeId(storage, "1A2B-3C4D:Music", root))
        // A USB drive whose volume id is not a memory card's serial.
        assertEquals("/storage/0A1B2C3D4E5F6A7B", LocalLibrary.folderOfTreeId(storage, "0A1B2C3D4E5F6A7B:", root))
    }

    @Test fun turnsDownloadsIdsIntoPaths() {
        assertEquals("$root/Download", LocalLibrary.folderOfTreeId(downloads, "downloads", root))
        assertEquals("$root/Download/Sub", LocalLibrary.folderOfTreeId(downloads, "raw:$root/Download/Sub/", root))
    }

    @Test fun refusesIdsWithNoPathToGive() {
        assertNull(LocalLibrary.folderOfTreeId(downloads, "msd:42", root))
        assertTrue(LocalLibrary.isDownloadsWithoutPath(downloads, "msd:42"))
        assertFalse(LocalLibrary.isDownloadsWithoutPath(storage, "primary:Download"))
        assertNull(LocalLibrary.folderOfTreeId(downloads, "raw:", root))
        assertNull(LocalLibrary.folderOfTreeId(storage, "", root))
        assertNull(LocalLibrary.folderOfTreeId("com.google.android.apps.docs.storage", "acc=1;doc=encoded=abc", root))
        assertNull(LocalLibrary.folderOfTreeId(null, "primary:Music", root))
    }
}
