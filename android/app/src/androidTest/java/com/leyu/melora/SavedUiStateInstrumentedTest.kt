package com.leyu.melora

import android.os.Bundle
import android.os.Parcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedUiStateInstrumentedTest {
    @Test fun currentInstallationRestoresItsParceledState() {
        val saved = savedBundle("/current/base.apk")

        assertSame(saved, compatibleSavedUiState(saved, "/current/base.apk"))
        assertEquals("Playback", saved.getBundle("registry")?.getString("page"))
    }

    @Test fun oldOrUnmarkedStateIsAlsoClearedForFrameworkRestore() {
        for (path in listOf(null, "/previous/base.apk")) {
            val saved = savedBundle(path)

            assertNull(compatibleSavedUiState(saved, "/current/base.apk"))
            assertTrue(saved.isEmpty)
        }
    }

    private fun savedBundle(path: String?): Bundle {
        val source = Bundle().apply {
            if (path != null) putString(SAVED_UI_APK_PATH, path)
            putBundle("registry", Bundle().apply { putString("page", "Playback") })
        }
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(source)
            parcel.setDataPosition(0)
            return checkNotNull(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
    }
}
