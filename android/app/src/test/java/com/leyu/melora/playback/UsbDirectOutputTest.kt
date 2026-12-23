package com.leyu.melora.playback

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbDirectOutputTest {
    @After fun reset() = UsbDirectOutput.reset()

    @Test fun onlyTheCurrentConnectionCanBeApproved() {
        assertFalse(UsbDirectOutput.allowed(1))
        val previous = checkNotNull(UsbDirectOutput.request.value)
        UsbDirectOutput.reset()
        assertFalse(UsbDirectOutput.allowed(1))
        UsbDirectOutput.answer(previous, true)
        assertFalse(UsbDirectOutput.allowed(1))
        UsbDirectOutput.answer(checkNotNull(UsbDirectOutput.request.value), true)
        assertTrue(UsbDirectOutput.allowed(1))
        assertFalse(UsbDirectOutput.allowed(2))
        val current = checkNotNull(UsbDirectOutput.request.value)
        UsbDirectOutput.answer(current, false)
        UsbDirectOutput.answer(current, true)
        assertFalse(UsbDirectOutput.allowed(2))
        assertFalse(checkNotNull(UsbDirectOutput.request.value?.granted))
    }
}
