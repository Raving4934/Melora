package com.leyu.melora

import android.os.BadParcelableException
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import androidx.test.filters.SdkSuppress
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

    @Test
    @SdkSuppress(maxSdkVersion = 32) // 老系统读取一个键时会解包整个 Bundle。
    fun unreadableStateIsAlsoClearedForFrameworkRestore() {
        UnreadableSavedValue.reads = 0
        val saved = parcelled(Bundle().apply {
            // ArrayMap 按键的 hash 排列：先留下窗口状态，再在读取后面的值时失败。
            putBundle("android:viewHierarchyState", Bundle().apply { putString("window", "stale") })
            putParcelable(SAVED_UI_APK_PATH, UnreadableSavedValue())
        })

        assertNull(compatibleSavedUiState(saved, "/current/base.apk"))
        assertEquals(1, UnreadableSavedValue.reads)
        assertTrue(saved.isEmpty)
    }

    private fun savedBundle(path: String?): Bundle {
        val source = Bundle().apply {
            if (path != null) putString(SAVED_UI_APK_PATH, path)
            putBundle("registry", Bundle().apply { putString("page", "Playback") })
        }
        return parcelled(source)
    }

    private fun parcelled(source: Bundle): Bundle {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(source)
            parcel.setDataPosition(0)
            return checkNotNull(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
    }

    class UnreadableSavedValue : Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(destination: Parcel, flags: Int) { destination.writeInt(1) }

        companion object {
            var reads = 0
            @JvmField val CREATOR = object : Parcelable.Creator<UnreadableSavedValue> {
                override fun createFromParcel(source: Parcel): UnreadableSavedValue {
                    reads++
                    throw BadParcelableException("saved class cannot be restored")
                }

                override fun newArray(size: Int): Array<UnreadableSavedValue?> = arrayOfNulls(size)
            }
        }
    }
}
