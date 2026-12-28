package com.leyu.melora.playback

import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupRestoreJournalTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun recoversAnInterruptedRestoreWithAPreferencesJournalLargerThanAnImport() {
        val files = temporary.newFolder()
        val metadata = "章节信息".repeat(768)
        val original = (1..2_000).associate { "book:2:kw:$it" to metadata }
        val prefs = FakePreferences(original)
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = files
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                assertEquals(BookListeningProgress.PREFS, name)
                return prefs.sharedPreferences
            }
        }
        val journal = BackupRestoreTransaction.directory(context)
        try {
            BackupRestoreTransaction.prepare(context, setOf(BackupRestoreTransaction.Store.PROGRESS))
            val snapshot = journal.resolve("preferences.json")
            assertTrue(snapshot.length() > MAX_BACKUP_BYTES)
            assertThrows(IllegalArgumentException::class.java) { snapshot.inputStream().use { it.readBackupText() } }
            prefs.values.clear()
            prefs.values["partial"] = "unfinished restore"

            BackupRestoreTransaction.recover(context)

            assertEquals(original, prefs.values)
            assertNull(BackupRestoreTransaction.failure.value)
            assertFalse(journal.exists())
        } finally {
            journal.deleteRecursively()
            BackupRestoreTransaction.recover(context)
        }
    }
}
