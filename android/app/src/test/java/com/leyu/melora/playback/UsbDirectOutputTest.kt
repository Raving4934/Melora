package com.leyu.melora.playback

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbDirectOutputTest {
    @After fun reset() = UsbDirectOutput.reset()

    private val first = UsbDirectOutput.Endpoint(1, 11, "first")
    private val second = UsbDirectOutput.Endpoint(2, 22, "second")

    @Test fun mixerCanRetryCleanupWithoutRestartingEndOfTrackPolling() {
        val attempts = UsbPcmMixer.ClearAttempts()
        assertTrue(attempts.take())
        assertTrue(attempts.take())
        repeat(100) { assertFalse(attempts.take()) }
        assertTrue(attempts.take(retry = true))
        repeat(100) { assertFalse(attempts.take()) }
        assertTrue(attempts.take(retry = true))
    }

    @Test fun onlyTheCurrentConnectionCanBeApproved() {
        UsbDirectOutput.added(first)
        assertFalse(UsbDirectOutput.allowed(first))
        val previous = checkNotNull(UsbDirectOutput.request.value)
        UsbDirectOutput.removed(first.id)
        UsbDirectOutput.added(first)
        assertFalse(UsbDirectOutput.allowed(first))
        UsbDirectOutput.answer(previous, true)
        assertFalse(UsbDirectOutput.allowed(first))
        UsbDirectOutput.answer(checkNotNull(UsbDirectOutput.request.value), true)
        assertTrue(UsbDirectOutput.allowed(first))
    }

    @Test fun switchingBetweenConnectedDevicesKeepsEachDecision() {
        UsbDirectOutput.added(first)
        UsbDirectOutput.added(second)
        assertFalse(UsbDirectOutput.allowed(first))
        UsbDirectOutput.answer(checkNotNull(UsbDirectOutput.request.value), true)
        assertFalse(UsbDirectOutput.allowed(second))
        val secondRequest = checkNotNull(UsbDirectOutput.request.value)
        UsbDirectOutput.answer(secondRequest, false)
        UsbDirectOutput.answer(secondRequest, true)
        assertTrue(UsbDirectOutput.allowed(first))
        assertFalse(UsbDirectOutput.allowed(second))
        assertFalse(checkNotNull(UsbDirectOutput.request.value?.granted))
    }

    @Test fun anUnobservedDeviceCannotReuseAnotherPortWithTheSameId() {
        UsbDirectOutput.added(first)
        assertFalse(UsbDirectOutput.allowed(first))
        UsbDirectOutput.answer(checkNotNull(UsbDirectOutput.request.value), true)
        val replacement = first.copy(address = "replaced")
        assertFalse(UsbDirectOutput.allowed(replacement))
        assertFalse(UsbDirectOutput.granted(first))
        UsbDirectOutput.added(replacement)
        assertFalse(UsbDirectOutput.allowed(replacement))
    }
}
