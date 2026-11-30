package com.leyu.melora.playback

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupScheduleTest {
    @Test
    fun scheduleUsesFullDaySinceSuccessAndHandlesClockRollback() {
        val hour = 60 * 60 * 1000L
        assertEquals(0L, backupDelay(0L, 24 * hour))
        assertEquals(12 * hour, backupDelay(2 * hour, 14 * hour))
        assertEquals(0L, backupDelay(hour, 25 * hour))
        assertEquals(0L, backupDelay(3 * hour, 2 * hour))
    }

    @Test
    fun localPruningRecognizesOnlyManagedNames() {
        val id = BackupFileId(1_000L, "deadbeef", UUID.randomUUID())
        assertEquals(id, BackupFileId.parseLocalName(id.localName))
        assertEquals("melora-local-backup-1970-01-01_00-00-01.000Z-deadbeef-${id.uuid}.zip", id.localName)
        val legacy = id.copy(legacy = true)
        assertEquals(legacy, BackupFileId.parseLocalName(legacy.localName))
        assertNull(BackupFileId.parseLocalName(id.networkName))
        assertNull(BackupFileId.parseLocalName("melora-local-backup-1000-deadbeef.json"))
        assertNull(BackupFileId.parseLocalName("${id.localName}.txt"))
    }
}
