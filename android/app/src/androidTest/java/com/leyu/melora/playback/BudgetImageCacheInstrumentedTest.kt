package com.leyu.melora.playback

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BudgetImageCacheInstrumentedTest {
    @Test fun shrinkingWaitsForSnapshotsAndReusesTheOriginalDirectory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "budget-image-${System.nanoTime()}")
        val disk = BudgetImageCache(directory)
        try {
            fun edit(key: String) = checkNotNull(disk.openEditor(key)).also {
                it.data.toFile().writeBytes(ByteArray(1024))
            }
            edit("old").commit()
            val snapshot = checkNotNull(edit("new").commitAndOpenSnapshot())
            assertEquals(2048L, disk.trimTo(1200L))
            assertEquals(1024L, snapshot.data.toFile().length())
            val editor = checkNotNull(snapshot.closeAndOpenEditor())
            snapshot.close()
            assertEquals(2048L, disk.trimTo(1200L))
            editor.abort()
            assertEquals(1024L, disk.trimTo(1200L))
            assertNull(disk.openSnapshot("old"))
            assertEquals(1024L, disk.trimTo(4096L))
            checkNotNull(disk.openSnapshot("new")).close()
            disk.clear()
            assertEquals(0L, disk.size)
        } finally {
            disk.shutdown()
            directory.deleteRecursively()
        }
    }
}
