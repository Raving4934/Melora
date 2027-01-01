package com.leyu.melora.ui.player

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.DetailPageHost
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerBackdropInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun disableAutomaticClockAdvance() {
        composeRule.mainClock.autoAdvance = false
    }

    @Test
    fun diffusionCoversThePlayerWithoutArtworkBoundsAndFadesWithTheSheet() {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        val entry = PlayerBackdropCacheEntry(bitmap, null)
        val style = mutableStateOf(PlayerCoverStyle.Default)
        val opacity = mutableFloatStateOf(1f)
        composeRule.setContent {
            Box(Modifier.size(96.dp, 144.dp).background(Color.Black).testTag(BACKDROP_TAG)) {
                PlayerCoverDiffusion(
                    enabled = true, style = style.value, entry = entry, motionEnabled = false,
                    timeSeconds = { 0f },
                    bounds = { null }, opacity = { opacity.floatValue },
                )
            }
        }
        // 信息页、歌词页没有可见封面，标题和操作栏仍然需要同一底色。
        fun corners(): List<Int> {
            advanceClock(64L)
            val image = captureBackdrop()
            return listOf(1, image.height - 2).flatMap { y ->
                listOf(1, image.width - 2).map { x -> android.graphics.Color.red(image.getPixel(x, y)) }
            }
        }
        composeRule.awaitStable(BACKDROP_TAG)
        composeRule.waitUntil(5_000L) { corners().all { it > 20 } }
        val before = corners()
        composeRule.runOnIdle { style.value = PlayerCoverStyle.FluidGlow }
        assertEquals(before, corners())
        composeRule.runOnIdle { opacity.floatValue = 0f }
        assertTrue(corners().all { it == 0 })
    }

    @Test
    fun diffusionFlowsWithPlaybackAndFreezesInPlaceWhenPausedOrHidden() {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        for (y in 0..15) for (x in 0..15) {
            bitmap.setPixel(x, y, if (x < 8) android.graphics.Color.RED else android.graphics.Color.BLUE)
        }
        val entry = PlayerBackdropCacheEntry(bitmap, null)
        val playing = mutableStateOf(false)
        val visible = mutableStateOf(true)
        composeRule.setContent {
            val time = rememberPlayerBackdropTime(
                playing = playing.value, hasArtwork = true, motionEnabled = visible.value, diffusionEnabled = true,
            )
            Box(Modifier.size(128.dp, 192.dp).background(Color.Black).testTag(BACKDROP_TAG)) {
                PlayerCoverDiffusion(
                    enabled = true, style = PlayerCoverStyle.Circle, entry = entry, motionEnabled = visible.value,
                    timeSeconds = time, bounds = { null }, opacity = { 1f },
                )
            }
        }
        composeRule.awaitStable(BACKDROP_TAG)
        composeRule.waitUntil(5_000L) {
            advanceClock(64L)
            android.graphics.Color.red(captureBackdrop().getPixel(2, 2)) > 20
        }
        advanceClock(500L)
        val initial = captureBackdrop()
        composeRule.runOnIdle { playing.value = true }
        advanceClock(2_500L)
        val moved = captureBackdrop()
        assertFalse(initial.sameAs(moved))
        for (gate in listOf(playing, visible)) {
            composeRule.runOnIdle { gate.value = false }
            advanceClock(400L)
            val frozen = captureBackdrop()
            assertFalse("暂停时回到了初始构图", frozen.sameAs(initial))
            advanceClock(1_500L)
            assertTrue(frozen.sameAs(captureBackdrop()))
            composeRule.runOnIdle { gate.value = true }
            advanceClock(1_500L)
            assertFalse(frozen.sameAs(captureBackdrop()))
        }
    }

    @Test
    fun detailPausesDecorationOnlyAfterCoveringPlayerAndResumesOnReturn() {
        val target = mutableStateOf<String?>(null)
        var covered = false
        composeRule.setContent {
            DetailPageHost(target.value, onCoveredChange = { covered = it }, detail = {}) {}
        }
        composeRule.runOnIdle { target.value = "artist" }
        advanceClock(96L)
        assertFalse(covered)
        composeRule.runOnIdle { target.value = null }
        advanceClock(500L)
        assertFalse(covered)
        composeRule.runOnIdle { target.value = "album" }
        advanceClock(500L)
        assertTrue(covered)
        composeRule.runOnIdle { target.value = null }
        advanceClock(64L)
        assertFalse(covered)
    }

    @Test
    fun api33RuntimeBackdropFreezesWhilePausedAndContinuesAfterResume() {
        assumeRuntimeShaderDevice()
        val artwork = createGradientPng()
        try {
            val entry = mutableStateOf<PlayerBackdropCacheEntry?>(null)
            val playing = mutableStateOf(true)
            val visible = mutableStateOf(true)
            val loaded = AtomicReference<PlayerBackdropCacheEntry?>(null)
            val lifecycle = AtomicReference(Lifecycle.State.INITIALIZED)

            setBackdropContent(artwork, entry, playing, visible, loaded, lifecycle)
            awaitBackdropLoaded(loaded, lifecycle)
            advanceClock(500L) // finish the existing 240ms crossfade before sampling.

            composeRule.runOnIdle { playing.value = false }
            advanceClock(400L) // process cancellation and settle on the last shader time.
            val pausedBefore = captureBackdrop()
            advanceClock(800L)
            val pausedAfter = captureBackdrop()
            assertTrue("paused RuntimeShader pixels changed", pausedBefore.sameAs(pausedAfter))

            composeRule.runOnIdle { playing.value = true }
            advanceClock(1_000L)
            val resumed = captureBackdrop()
            assertFalse("RuntimeShader did not continue after resume", pausedAfter.sameAs(resumed))
        } finally {
            artwork.delete()
        }
    }

    @Test
    fun api33RuntimeBackdropFreezesWhileNotVisibleAndContinuesWhenVisibleAgain() {
        assumeRuntimeShaderDevice()
        val artwork = createGradientPng()
        try {
            val entry = mutableStateOf<PlayerBackdropCacheEntry?>(null)
            val playing = mutableStateOf(true)
            val visible = mutableStateOf(true)
            val loaded = AtomicReference<PlayerBackdropCacheEntry?>(null)
            val lifecycle = AtomicReference(Lifecycle.State.INITIALIZED)

            setBackdropContent(artwork, entry, playing, visible, loaded, lifecycle)
            awaitBackdropLoaded(loaded, lifecycle)
            advanceClock(500L)

            composeRule.runOnIdle { visible.value = false }
            advanceClock(400L) // process the visibility gate and freeze the last shader time.
            val hiddenBefore = captureBackdrop()
            advanceClock(800L)
            val hiddenAfter = captureBackdrop()
            assertTrue("invisible RuntimeShader pixels changed", hiddenBefore.sameAs(hiddenAfter))

            composeRule.runOnIdle { visible.value = true }
            advanceClock(1_000L)
            val visibleAgain = captureBackdrop()
            assertFalse("RuntimeShader did not continue after becoming visible", hiddenAfter.sameAs(visibleAgain))
        } finally {
            artwork.delete()
        }
    }

    private fun setBackdropContent(
        artwork: File,
        entry: MutableState<PlayerBackdropCacheEntry?>,
        playing: MutableState<Boolean>,
        visible: MutableState<Boolean>,
        loaded: AtomicReference<PlayerBackdropCacheEntry?>,
        lifecycle: AtomicReference<Lifecycle.State>,
    ) {
        composeRule.setContent {
            val owner = LocalLifecycleOwner.current
            val lifecycleOwner = owner.lifecycle
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, _ ->
                    lifecycle.set(lifecycleOwner.currentState)
                }
                lifecycleOwner.addObserver(observer)
                lifecycle.set(lifecycleOwner.currentState)
                onDispose { lifecycleOwner.removeObserver(observer) }
            }
            PlayerBackdrop(
                artwork = Uri.fromFile(artwork).toString(),
                entry = entry.value,
                onEntryReady = { ready ->
                    entry.value = ready
                    loaded.set(ready)
                },
                modifier = Modifier.fillMaxSize().testTag(BACKDROP_TAG),
                isVisible = visible.value,
                timeSeconds = rememberPlayerBackdropTime(
                    playing = playing.value, hasArtwork = entry.value != null,
                    motionEnabled = rememberPlayerMotionEnabled(visible.value), diffusionEnabled = false,
                ),
            )
        }
    }

    private fun awaitBackdropLoaded(
        loaded: AtomicReference<PlayerBackdropCacheEntry?>,
        lifecycle: AtomicReference<Lifecycle.State>,
    ) {
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.mainClock.advanceTimeByFrame()
            loaded.get() != null && lifecycle.get() == Lifecycle.State.RESUMED
        }
    }

    private fun advanceClock(durationMillis: Long) {
        composeRule.mainClock.advanceTimeBy(durationMillis)
    }

    private fun captureBackdrop(): Bitmap = composeRule
        .onNodeWithTag(BACKDROP_TAG)
        .captureToImage()
        .asAndroidBitmap()

    private fun createGradientPng(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("player-backdrop-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 128) {
                for (x in 0 until 128) {
                    val red = 16 + x * 220 / 127
                    val green = 16 + y * 220 / 127
                    val blue = 32 + (x + y) * 96 / 254
                    bitmap.setPixel(x, y, android.graphics.Color.rgb(red, green, blue))
                }
            }
            file.outputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    "failed to write temporary backdrop PNG"
                }
            }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private fun assumeRuntimeShaderDevice() {
        assumeTrue(
            "RuntimeShader backdrop requires API 33+",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        )
        assumeTrue("system animations must be enabled", ValueAnimator.areAnimatorsEnabled())
        val powerManager = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .getSystemService(PowerManager::class.java)
        assumeFalse("power saver must be disabled for motion assertions", powerManager?.isPowerSaveMode == true)
    }

    private companion object {
        const val BACKDROP_TAG = "player-backdrop-instrumented"
    }
}

@RunWith(AndroidJUnit4::class)
class PlayerMotionStartupInstrumentedTest {
    private val motionScale = LazilyInitializedMotionScale()

    @get:Rule
    val composeRule = createComposeRule(ComposeUiTestConfig(effectContext = motionScale))

    @Test
    fun firstScaleReadInitializesOutsideReadonlySnapshotAndStillObservesChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeFalse(context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true)
        val before = MeloraSettings.eInkMode.value
        MeloraSettings.eInkMode.value = false
        try {
            val enabled = AtomicReference<Boolean?>(null)
            composeRule.setContent {
                val allowMotion = rememberPlayerMotionEnabled(isVisible = true)
                SideEffect { enabled.set(allowMotion) }
            }
            composeRule.waitUntil(5_000L) { enabled.get() == false }
            composeRule.runOnIdle { motionScale.factor.floatValue = 1f }
            composeRule.waitUntil(5_000L) { enabled.get() == true }
            composeRule.runOnIdle { motionScale.factor.floatValue = 0f }
            composeRule.waitUntil(5_000L) { enabled.get() == false }
        } finally {
            MeloraSettings.eInkMode.value = before
        }
    }

    @Test
    fun vinylKeepsItsRotationSpeedAtEachPositiveScaleAndStopsAtZero() {
        composeRule.mainClock.autoAdvance = false
        val rotation = AtomicReference<() -> Float>()
        composeRule.setContent {
            val angle = rememberVinylRotation(playing = true, style = PlayerCoverStyle.Vinyl)
            SideEffect { rotation.set(angle) }
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.runOnIdle {
            assertEquals(0f, motionScale.factor.floatValue, 0f)
            assertEquals(0f, rotation.get().invoke(), 0f)
        }
        for (factor in listOf(1f, 0.5f, 0.25f)) {
            composeRule.runOnIdle { motionScale.factor.floatValue = factor }
            composeRule.mainClock.advanceTimeBy(64L)
            val start = composeRule.runOnIdle { rotation.get().invoke() }
            composeRule.mainClock.advanceTimeBy(2_400L)
            // 每 24 秒一圈。2.4 秒应转过 36 度，允许一帧内的测量误差。
            val delta = composeRule.runOnIdle { rotation.get().invoke() - start }
            assertEquals("rotation speed at scale $factor", 36f, delta, 0.5f)
        }
        composeRule.runOnIdle { motionScale.factor.floatValue = 0f }
        composeRule.mainClock.advanceTimeByFrame()
        val stoppedAngle = composeRule.runOnIdle { rotation.get().invoke() }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.runOnIdle { assertEquals(stoppedAngle, rotation.get().invoke(), 0f) }
    }

    private class LazilyInitializedMotionScale : MotionDurationScale {
        val factor = mutableFloatStateOf(1f)
        private var initialized = false

        override val scaleFactor: Float
            get() {
                if (!initialized) {
                    factor.floatValue = 0f
                    initialized = true
                }
                return factor.floatValue
            }
    }
}
