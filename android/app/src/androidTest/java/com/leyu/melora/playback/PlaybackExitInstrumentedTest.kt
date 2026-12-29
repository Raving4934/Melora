package com.leyu.melora.playback

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Process
import android.util.Log
import androidx.test.filters.SdkSuppress
import com.leyu.melora.playback.local.pcmHeader
import com.leyu.melora.playback.sdk.OnlineSong
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import androidx.media3.session.SessionResult
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 真实Service/通知退出命令/同进程重新连接；仅独立测试包、本地静音音频，不依赖在线音源。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackExitInstrumentedTest {
    // Android 15+ 只允许前台应用/合规前台服务取得音频焦点；测试需提供真实前台宿主。
    @get:Rule val activity = ActivityScenarioRule(ComponentActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs get() = context.getSharedPreferences("melora-queue", Context.MODE_PRIVATE)
    private val checkpointPrefs get() = context.getSharedPreferences(PlaybackController.PREFS_QUEUE_POSITION, Context.MODE_PRIVATE)
    private fun readSavedPosition() = savedQueuePosition(prefs.all, checkpointPrefs.all) ?: -1L
    private lateinit var audio: File
    private var autoPlay = false
    private var rememberProgress = true
    private var librarySnapshot: String? = null

    @Before fun setUp() {
        check(context.packageName.endsWith(".debug")) { "Service tests require an isolated debug package" }
        MeloraSettings.init(context)
        UserLibrary.init(context)
        librarySnapshot = UserLibrary.exportSnapshot()
        main {
            autoPlay = MeloraSettings.autoPlayOnStart.value
            rememberProgress = MeloraSettings.rememberProgress.value
            MeloraSettings.autoPlayOnStart.value = false
            MeloraSettings.rememberProgress.value = true
            PlaybackController.clearQueue()
            PlaybackController.exitPlayback()
        }
        context.stopService(Intent(context, PlaybackService::class.java))
        await { !PlaybackService.isRunning }
        prefs.edit().clear().commit()
        checkpointPrefs.edit().clear().commit()
        audio = File.createTempFile("exit-fixture", ".wav", context.cacheDir).apply {
            outputStream().use {
                it.write(pcmHeader(8_000, 1, 2, 8_000L * 60))
                it.write(ByteArray(8_000 * 2 * 60))
            }
        }
        main { PlaybackController.init(context) }
        await { PlaybackController.state.value.ready }
        main {
            val tracks = listOf("first", "selected").map { id ->
                UiTrack("local_exit_$id", "Exit $id", "Fixture", "Fixture", "local", raw = JSONObject()
                    .put("source", "local").put("songmid", "exit_$id")
                    .put("localUri", Uri.fromFile(audio).toString()).put("name", "Exit $id")
                    .put("singer", "Fixture").put("interval", 60))
            }
            TrackRegistry.registerAll(tracks)
            controller().setMediaItems(tracks.map {
                MediaItem.Builder().setMediaId(it.audioUid).setUri(Uri.fromFile(audio)).build()
            }, 1, 12_000)
            controller().prepare()
        }
        await { controller().playbackState == Player.STATE_READY && controller().currentPosition == 12_000L }
    }

    @After fun tearDown() {
        // stopService不能销毁仍被Media3内部控制器绑定的服务；与被测退出同样释放session。
        main {
            MeloraSettings.autoPlayOnStart.value = false
            if (PlaybackService.isRunning && controllerOrNull() == null) PlaybackController.init(context)
        }
        if (main { PlaybackService.isRunning }) {
            await { controllerOrNull() != null }
            main { PlaybackController.clearQueue() }
            exitFromNotification()
        }
        main {
            PlaybackController.clearQueue()
            PlaybackController.exitPlayback()
            MeloraSettings.autoPlayOnStart.value = autoPlay
            MeloraSettings.rememberProgress.value = rememberProgress
        }
        prefs.edit().clear().commit()
        checkpointPrefs.edit().clear().commit()
        if (::audio.isInitialized) audio.delete()
        librarySnapshot?.let(UserLibrary::replaceFromBackup)
    }

    @Test fun selectingAnotherCollectionRecordsASkipButRemovingAQueueItemDoesNot() = withLibraryDatabase {
        val previous = main { checkNotNull(controller().currentMediaItem).mediaId }
        fun track(id: String) = UiTrack.fromOnline(OnlineSong(JSONObject()
            .put("source", "local").put("songmid", id)
            .put("name", id).put("singer", "Fixture").put("localUri", Uri.fromFile(audio).toString())))
        val selected = track("feedback-collection-selected")
        val next = track("feedback-collection-next")
        try {
            main { controller().play() }
            await { controller().isPlaying && controller().currentPosition >= 13_000 }
            main { PlaybackController.playQueue(context, listOf(selected, next), queueId = "test.feedback-collection") }
            await { UserLibrary.musicSignals.any { it.uid == previous && it.shortTerm == -4.0 } }
            await { controller().isPlaying && controller().currentMediaItem?.mediaId == selected.audioUid &&
                controller().currentPosition >= 1_000 }
            main { PlaybackController.removeFromQueue(0) }
            await { controller().isPlaying && controller().currentMediaItem?.mediaId == next.audioUid &&
                controller().currentPosition >= 500 }
            runBlocking { UserLibrary.enqueueWrite {}.await() }
            assertEquals(listOf(previous), UserLibrary.musicSignals.map(MusicSignal::uid))
        } finally {
            main { PlaybackController.clearQueue() }
        }
    }

    /** 仅静音样本。可指定 -e hifiSeconds 15，扩大每档采样窗口。 */
    @SdkSuppress(minSdkVersion = 31)
    @Test fun graphicEqRetainsSourceRateAndPlaybackSurvivesTransientFocusLoss() {
        val manager = checkNotNull(context.getSystemService(AudioManager::class.java))
        val battery = checkNotNull(context.getSystemService(BatteryManager::class.java))
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setOnAudioFocusChangeListener { }.build()
        val saved = MeloraSettings.soundTuning.value
        val pause = MeloraSettings.pauseOnOtherAudio.value
        val seconds = InstrumentationRegistry.getArguments().getString("hifiSeconds")?.toIntOrNull()?.coerceIn(1, 120) ?: 1
        val eq = GraphicEq(List(10) { if (it % 2 == 0) 2f else -2f })
        val silence = File.createTempFile("session-", ".wav", context.cacheDir)
        val equalizer = context.getString(R.string.dsp_equalizer)
        val manual = context.getString(R.string.dsp_eq)
        val pending = context.getString(R.string.audio_pcm_effects_pending)
        fun measure(label: String, output: String) {
            await {
                controller().isPlaying && AudioOutputSignal.state.value?.let {
                    it.routed && it.output.startsWith(output) && pending !in it.processing &&
                        "96 kHz" in it.output && when (label) {
                            "manual" -> manual in it.processing
                            "pop" -> context.getString(R.string.dsp_tone_pop) in it.processing
                            else -> equalizer !in it.processing && manual !in it.processing
                        }
                } == true
            }
            Thread.sleep(350)
            val state = checkNotNull(AudioOutputSignal.state.value)
            val start = SystemClock.elapsedRealtime()
            val cpu = Process.getElapsedCpuTime()
            val samples = mutableListOf<Int>()
            var previous = main { controller().currentPosition }
            repeat(seconds) {
                Thread.sleep(1000)
                val now = main {
                    assertNull(controller().playerError)
                    assertTrue(controller().isPlaying)
                    controller().currentPosition
                }
                assertTrue("playback stalled at $now", now != previous)
                previous = now
                val current = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                if (current != Int.MIN_VALUE) samples.add(current)
            }
            Log.i("MeloraPcmTest", "sample=$label output=${state.output} wallMs=${SystemClock.elapsedRealtime() - start} " +
                "cpuMs=${Process.getElapsedCpuTime() - cpu} charging=${battery.isCharging} " +
                "currentUA=${samples.average()} route=${state.device.substringBefore('·')}")
        }
        try {
            silence.outputStream().use { out ->
                out.write(pcmHeader(96_000, 2, 3, 96_000L * 30))
                val second = ByteArray(96_000 * 6)
                repeat(30) { out.write(second) }
            }
            main {
                MeloraSettings.pauseOnOtherAudio.value = true
                MeloraSettings.soundTuning.value = SoundTuning()
                controller().setMediaItem(MediaItem.fromUri(Uri.fromFile(silence)))
                controller().prepare()
                controller().repeatMode = Player.REPEAT_MODE_ONE
                controller().volume = 0f
                controller().play()
            }
            await { controller().isPlaying && AudioOutputSignal.state.value?.routed == true }
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(focus))
            try {
                await { !controller().isPlaying && controller().playWhenReady }
            } finally {
                manager.abandonAudioFocusRequest(focus)
            }
            await { controller().isPlaying }
            measure("PCM", "24 bit")
            MeloraSettings.soundTuning.value = SoundTuning(SoundTuning.MANUAL, eq)
            measure("manual", "24 bit")
            MeloraSettings.soundTuning.value = SoundTuning("pop")
            measure("pop", "24 bit")
            MeloraSettings.soundTuning.value = SoundTuning()
            measure("PCM", "24 bit")
        } finally {
            main {
                controller().pause()
                MeloraSettings.pauseOnOtherAudio.value = pause
                MeloraSettings.soundTuning.value = saved
            }
            silence.delete()
        }
    }

    @Test fun continuousPlaybackKeepsLyricSamplesStableAcrossSessionPositionUpdates() {
        main { controller().volume = 0f; controller().play() }
        await { PlaybackController.state.value.positionAdvancing && controller().isPlaying }
        // 等待 AudioTrack 起播，随后跨过至少两个 MediaSession 周期校正点。
        Thread.sleep(800)
        var previous = main { lyricPositionAt(PlaybackController.state.value, SystemClock.elapsedRealtime()) }
        val first = previous
        var largestRetreat = 0L
        val deadline = SystemClock.elapsedRealtime() + 7_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val current = main { lyricPositionAt(PlaybackController.state.value, SystemClock.elapsedRealtime()) }
            largestRetreat = maxOf(largestRetreat, previous - current)
            previous = current
            Thread.sleep(16)
        }
        assertTrue("歌词时钟必须持续前进", previous > first + 6_000L)
        assertTrue("连续播放出现可见的周期校正回退: ${largestRetreat}ms", largestRetreat <= 32L)
        main { controller().pause(); controller().seekTo(1_000L) }
        await { !PlaybackController.state.value.positionAdvancing && PlaybackController.state.value.positionMs == 1_000L }
        main {
            assertEquals("真实向后Seek不能被当成抖动吞掉", 1_000L,
                lyricPositionAt(PlaybackController.state.value, SystemClock.elapsedRealtime() + 1_000L))
        }
    }

    @Test fun standardStopIsNotConsideredContinuableByTaskRemovalPolicy() {
        main { controller().play() }
        await { controller().playbackState == Player.STATE_READY && controller().isPlaying }
        main { controller().stop() }
        await { controller().playbackState == Player.STATE_IDLE }

        main {
            val player = controller()
            assertTrue("Media3 standard Stop retains playWhenReady", player.playWhenReady)
            assertEquals(2, player.mediaItemCount)
            assertFalse(player.canContinuePlaybackAfterTaskRemoved())
        }
    }

    @Test fun recreatedSessionDoesNotReuseRemovedNotificationIdentity() {
        val notifications = context.getSystemService(NotificationManager::class.java)
        fun mediaNotifications() = notifications.activeNotifications.filter {
            it.notification.category == Notification.CATEGORY_TRANSPORT
        }
        main { controller().volume = 0f; controller().play() }
        await { controller().isPlaying && mediaNotifications().size == 1 }
        val previousId = main { mediaNotifications().single().id }
        main { controller().pause() }
        await { !controller().isPlaying && mediaNotifications().size == 1 }
        main { assertEquals("同一会话的通知更新不能换ID", previousId, mediaNotifications().single().id) }

        exitFromNotification()
        main { PlaybackController.init(context) }
        await { PlaybackController.state.value.ready }
        main { controller().volume = 0f; controller().play() }
        await { controller().isPlaying && mediaNotifications().size == 1 }
        main {
            assertNotEquals("旧通知的迟到移除不能命中新会话", previousId, mediaNotifications().single().id)
            // 旧通知的清理仍只能针对旧键，不能删除新会话的前台通知。
            notifications.cancel(previousId)
            assertEquals(1, mediaNotifications().size)
            assertTrue(controller().isPlaying)
        }
    }

    @Test fun notificationExitStopsServiceAndReopeningRestoresPausedMiniWithoutSelectingASong() {
        exitFromNotification()
        assertEquals(1, prefs.getInt("index", -1))
        assertEquals(12_000L, readSavedPosition())
        assertTrue(prefs.contains("queue"))
        main {
            assertNull(PlaybackController.state.value.current)
            assertFalse(PlaybackController.state.value.playing)
            // MainActivity.onResume使用的同一入口；Application没有重建。
            PlaybackController.init(context)
        }
        await { PlaybackController.state.value.current?.uid == "local_exit_selected" }
        main {
            assertEquals(2, PlaybackController.state.value.queue.size)
            assertEquals(12_000L, controller().currentPosition)
            assertFalse(controller().playWhenReady)
            assertEquals(Player.STATE_IDLE, controller().playbackState)
            val connected = controller()
            repeat(3) { PlaybackController.init(context) }
            assertSame("回到前台不能重置仍然连接的播放器", connected, controller())
            assertEquals(12_000L, controller().currentPosition)
        }
    }

    @Test fun musicAndBookKeepTheirOwnSpeedsAcrossChapterAdvanceAndServiceRecreation() {
        val musicSpeed = 0.8f
        val lastMusicIntent = 1.4f
        val exitMusicIntent = 1.6f
        val bookSpeed = 1.8f
        val settings = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        val musicKey = MeloraSettings.KEY_MUSIC_PLAYBACK_SPEED
        val bookKey = MeloraSettings.KEY_BOOK_PLAYBACK_SPEED
        val missingKeys = listOf(musicKey, bookKey).filterNot(settings::contains)
        val previousMusic = MeloraSettings.musicPlaybackSpeed.value
        val previousBook = MeloraSettings.bookPlaybackSpeed.value
        val autoClear = MeloraSettings.autoClearPlayed.value
        val audioUri = Uri.fromFile(audio)
        val chapters = (1..2).map { number ->
            val id = "exit_speed_chapter_$number"
            val name = "测试章节 $number"
            UiTrack("local_$id", name, "Fixture", "Fixture", "local", raw = JSONObject()
                .put("source", "local").put("songmid", id).put("name", name)
                .put("localUri", audioUri.toString()).put("interval", 60).put("isBookChapter", true))
        }
        val musicUid = "local_exit_selected"
        val first = chapters.first().audioUid
        val second = chapters.last().audioUid

        fun atSpeed(uid: String, speed: Float): Boolean {
            val player = controllerOrNull() ?: return false
            return player.currentMediaItem?.mediaId == uid && player.playbackParameters == PlaybackParameters(speed, 1f)
        }

        try {
            main {
                MeloraSettings.updatePlaybackSpeed(false, 1f)
                MeloraSettings.updatePlaybackSpeed(true, 1f)
                MeloraSettings.autoClearPlayed.value = false
                TrackRegistry.registerAll(chapters)
                val player = controller()
                player.volume = 0f
                player.repeatMode = Player.REPEAT_MODE_OFF
                player.shuffleModeEnabled = false
                val music = requireNotNull(player.currentMediaItem)
                player.setMediaItems(listOf(music) + chapters.map {
                    MediaItem.Builder().setMediaId(it.audioUid).setUri(audioUri).build()
                }, 0, 0L)
                player.prepare()
            }
            await { atSpeed(musicUid, 1f) && controller().playbackState == Player.STATE_READY }
            main { controller().play() }
            await { controller().isPlaying }
            main {
                assertTrue(PlaybackController.setSpeed(1.1f))
                assertTrue(PlaybackController.setSpeed(1f))
                assertTrue(PlaybackController.setSpeed(0.9f))
                assertTrue(PlaybackController.setSpeed(0.75f))
                PlaybackController.publish()
                assertEquals(musicSpeed, PlaybackController.state.value.speed, 0f)
                assertEquals(1f, PlaybackController.state.value.positionSampleSpeed, 0f)
                assertTrue("连点中不应逐档切换播放器", atSpeed(musicUid, 1f))
            }
            await {
                atSpeed(musicUid, musicSpeed) && MeloraSettings.musicPlaybackSpeed.value == musicSpeed &&
                    PlaybackController.state.value.positionSampleSpeed == musicSpeed
            }

            main {
                assertTrue(PlaybackController.setSpeed(lastMusicIntent))
                assertEquals(lastMusicIntent, PlaybackController.state.value.speed, 0f)
                assertTrue(atSpeed(musicUid, musicSpeed))
                controller().seekTo(1, 0L)
                controller().pause()
            }
            await { atSpeed(first, 1f) && controller().playbackState == Player.STATE_READY }
            // 覆盖系统 MediaController 调速，确认持久化来自真实播放器回调。
            main { controller().setPlaybackSpeed(1.75f) }
            await {
                atSpeed(first, bookSpeed) && MeloraSettings.bookPlaybackSpeed.value == bookSpeed &&
                    settings.getFloat(musicKey, -1f) == lastMusicIntent && settings.getFloat(bookKey, -1f) == bookSpeed
            }
            assertEquals(lastMusicIntent, settings.getFloat(musicKey, -1f), 0f)
            assertEquals(bookSpeed, settings.getFloat(bookKey, -1f), 0f)
            main {
                controller().setPlaybackParameters(PlaybackParameters(bookSpeed, 0.8f))
                assertEquals(0.8f, controller().playbackParameters.pitch, 0f)
            }
            await { atSpeed(first, bookSpeed) }

            main {
                controller().seekTo(59_600L)
                controller().play()
            }
            await { atSpeed(second, bookSpeed) && controller().isPlaying }
            main {
                controller().pause()
                controller().seekTo(0, 0L)
            }
            await { atSpeed(musicUid, lastMusicIntent) }
            main { controller().seekTo(2, 10_000L) }
            await { atSpeed(second, bookSpeed) && !controller().playWhenReady }

            exitFromNotification()
            main {
                // 清掉测试章节的内存分类，重建时必须从持久化队列重新读取 isBookChapter。
                TrackRegistry.register(chapters.last().copy(uid = second, raw = null))
                PlaybackController.init(context)
            }
            await { PlaybackService.isRunning && atSpeed(second, bookSpeed) && !controller().playWhenReady }
            main { controller().seekTo(0, 0L) }
            await { atSpeed(musicUid, lastMusicIntent) }

            main {
                controller().prepare()
                controller().play()
            }
            await { controller().isPlaying && atSpeed(musicUid, lastMusicIntent) }
            main {
                assertTrue(PlaybackController.setSpeed(exitMusicIntent))
                assertTrue(atSpeed(musicUid, lastMusicIntent))
                PlaybackController.requestExit()
            }
            await {
                !PlaybackService.isRunning && settings.getFloat(musicKey, -1f) == exitMusicIntent &&
                    settings.getFloat(bookKey, -1f) == bookSpeed
            }
        } finally {
            main {
                PlaybackController.clearQueue()
                MeloraSettings.updatePlaybackSpeed(false, previousMusic)
                MeloraSettings.updatePlaybackSpeed(true, previousBook)
                MeloraSettings.autoClearPlayed.value = autoClear
            }
            settings.edit().apply { missingKeys.forEach { remove(it) } }.apply()
            context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE).edit().apply {
                chapters.forEach {
                    remove(it.uid)
                    remove("duration:${it.uid}")
                    remove("completed:${it.uid}")
                }
            }.apply()
        }
    }

    @Test fun appExitStopsPlayingServiceThroughTheNotificationExitChain() {
        main { controller().volume = 0f; controller().play() }
        await { controller().isPlaying }
        main { PlaybackController.requestExit() }
        awaitExited()
        assertEquals(1, prefs.getInt("index", -1))
        assertTrue("应用内退出必须保留真实断点", readSavedPosition() >= 12_000L)
        assertTrue(prefs.contains("queue"))
        main {
            assertNull(PlaybackController.state.value.current)
            assertFalse(PlaybackController.state.value.playing)
            // 已退出后再次点击：没有控制器，不能重新拉起服务。
            PlaybackController.requestExit()
        }
        Thread.sleep(300)
        instrumentation.waitForIdleSync()
        assertFalse(main { PlaybackService.isRunning })
    }

    @Test fun appExitWhileReconnectingStopsTheExistingServicePlayer() {
        main { controller().volume = 0f; controller().play() }
        await { controller().isPlaying }
        main {
            // 模拟控制器重连窗口：真实服务仍在播放，不能只解除新连接而遗留后台声音。
            PlaybackController.javaClass.getDeclaredMethod("releaseController").apply { isAccessible = true }
                .invoke(PlaybackController)
            assertNull(controllerOrNull())
            assertTrue(PlaybackService.isRunning)
            PlaybackController.init(context)
            assertNull("异步连接必须尚未完成", controllerOrNull())
            PlaybackController.requestExit()
        }
        awaitExited()
        assertEquals(1, prefs.getInt("index", -1))
        assertTrue("重连中退出也必须保存服务端实际位置", readSavedPosition() >= 12_000L)
        assertTrue(prefs.contains("queue"))
    }

    @Test fun notificationExitDoesNotAutoRestartUntilReopenAndThenHonorsAutoPlay() {
        main { MeloraSettings.autoPlayOnStart.value = true }
        exitFromNotification()
        Thread.sleep(400)
        main { assertFalse(PlaybackService.isRunning); assertNull(PlaybackController.state.value.current) }
        main { PlaybackController.init(context) }
        await { PlaybackController.state.value.playing && controller().playbackState == Player.STATE_READY }
        main {
            assertEquals("local_exit_selected", controller().currentMediaItem?.mediaId)
            assertTrue(controller().currentPosition >= 12_000L)
        }
    }

    @Test fun nextRequestAfterServiceRecreationKeepsRestoredPositionAndShuffle() {
        val mode = MeloraSettings.musicPlayMode.value
        try {
            main {
                MeloraSettings.updateMusicPlayMode(PlayMode.Shuffle)
                PlaybackController.applyMusicPlayMode()
            }
            await { controller().shuffleModeEnabled }
            exitFromNotification()
            main { PlaybackController.init(context) }
            await { PlaybackController.state.value.ready }
            main {
                assertTrue(controller().isSessionCommandAvailable(PlaybackSessionCallback.QueueNext))
                repeat(3) { PlaybackController.addToQueueNext(context, checkNotNull(TrackRegistry.get("local_exit_first"))) }
            }
            await {
                val player = controller()
                player.mediaItemCount == 2 && player.getMediaItemAt(0).mediaId == "local_exit_selected" &&
                    player.getMediaItemAt(1).mediaId == "local_exit_first" && player.nextMediaItemIndex == 1
            }
            main {
                assertTrue(PlaybackService.isRunning)
                assertTrue(controller().shuffleModeEnabled)
                assertEquals("local_exit_selected", controller().currentMediaItem?.mediaId)
                assertEquals(12_000L, controller().currentPosition)
                assertFalse(controller().playWhenReady)
                PlaybackController.next()
            }
            await { controller().isPlaying && controller().currentMediaItem?.mediaId == "local_exit_first" }
        } finally {
            main { MeloraSettings.updateMusicPlayMode(mode); PlaybackController.applyMusicPlayMode() }
        }
    }

    private fun servicePlayer(): Player = PlaybackController.sleepTimer.run {
        javaClass.getDeclaredField("player").apply { isAccessible = true }.get(this) as Player
    }

    @Test fun permanentFocusLossRetiresTheDirectoryRequestButDoesNotBlockManualResume() {
        val manager = checkNotNull(context.getSystemService(AudioManager::class.java))
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setOnAudioFocusChangeListener { }.build()
        val pause = MeloraSettings.pauseOnOtherAudio.value
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            main {
                MeloraSettings.pauseOnOtherAudio.value = true
                controller().play()
            }
            await { controller().isPlaying }
            main {
                PlaybackController.requestQueue(context, "focus-test", null, songs = { song: OnlineSong -> listOf(song) }) {
                    started.complete(Unit)
                    try {
                        release.await()
                        OnlineSong(JSONObject().put("source", "local").put("songmid", "exit_first")
                            .put("localUri", Uri.fromFile(audio).toString()))
                    } finally {
                        stopped.complete(Unit)
                    }
                }
            }
            await { started.isCompleted && PlaybackController.state.value.pendingQueueId == "focus-test" }
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(focus))
            try {
                await { !controller().playWhenReady && stopped.isCompleted && PlaybackController.state.value.pendingQueueId == null }
                release.complete(Unit)
            } finally {
                manager.abandonAudioFocusRequest(focus)
            }
            instrumentation.waitForIdleSync()
            main {
                assertFalse(controller().playWhenReady)
                assertEquals("local_exit_selected", controller().currentMediaItem?.mediaId)
                PlaybackController.toggle()
            }
            await { controller().isPlaying && controller().currentMediaItem?.mediaId == "local_exit_selected" }
        } finally {
            release.cancel()
            main { MeloraSettings.pauseOnOtherAudio.value = pause }
        }
    }

    @Test fun noisyRouteRetiresPendingPlaybackBeforeTheDirectoryReturns() {
        main { controller().play() }
        await { controller().isPlaying }
        main {
            val job = Job()
            val owner = PlaybackController
            owner.javaClass.getDeclaredField("queueLoadJob").apply { isAccessible = true }.set(owner, job)
            val player = servicePlayer()
            // 系统广播受保护，从真实 ExoPlayer 的同一入口触发路由中断。
            val listener = player.javaClass.getDeclaredField("componentListener").apply { isAccessible = true }
                .get(player) as androidx.media3.common.audio.AudioBecomingNoisyManager.Listener
            listener.onAudioBecomingNoisy()
            assertFalse(player.playWhenReady)
            assertTrue(job.isCancelled)
        }
        await { !controller().playWhenReady }
        main { PlaybackController.toggle() }
        await { controller().isPlaying && controller().currentMediaItem?.mediaId == "local_exit_selected" }
    }

    @Test fun exitDuringConnectionCannotRestoreOrAutoPlayFromALateCallback() {
        exitFromNotification()
        val savedQueue = prefs.getString("queue", null)
        assertNotNull(savedQueue)
        val pendingJob = Job()
        val pendingField = PlaybackController.javaClass.getDeclaredField("pendingPlayback").apply { isAccessible = true }
        val futureField = PlaybackController.javaClass.getDeclaredField("controllerFuture").apply { isAccessible = true }
        main {
            MeloraSettings.autoPlayOnStart.value = true
            PlaybackController.init(context)
            assertNull(controllerOrNull())
            assertNotNull(futureField.get(PlaybackController))
            PlaybackController.javaClass.getDeclaredField("queueLoadJob").apply { isAccessible = true }
                .set(PlaybackController, pendingJob)
            pendingField.set(PlaybackController, PendingPlaybackSelection(emptyList()))
            PlaybackController.requestExit()
            PlaybackController.requestExit()
            assertTrue(pendingJob.isCancelled)
            assertNull(futureField.get(PlaybackController))
            assertNull(pendingField.get(PlaybackController))
        }
        Thread.sleep(600)
        instrumentation.waitForIdleSync()
        main {
            assertNull(controllerOrNull())
            assertNull(PlaybackController.state.value.current)
            assertFalse(PlaybackController.state.value.playing)
            assertEquals(savedQueue, prefs.getString("queue", null))
            assertEquals(12_000L, readSavedPosition())
        }
        awaitExited()
        main { MeloraSettings.autoPlayOnStart.value = false; PlaybackController.init(context) }
        await { PlaybackController.state.value.current?.uid == "local_exit_selected" }
        main {
            assertFalse("显式重新进入仍可恢复暂停队列", controller().playWhenReady)
            assertEquals(12_000L, controller().currentPosition)
        }
    }

    @Test fun notificationExitCancelsSleepTimerBeforeAnotherSessionStarts() {
        main {
            PlaybackController.setSleepTimer(5, extendToFinishTrack = false)
            assertNotNull(PlaybackController.sleepRemaining.value)
        }
        exitFromNotification()
        main { assertNull("退出不能把旧定时任务留给下一次播放", PlaybackController.sleepRemaining.value) }
    }

    @Test fun sleepTimerWaitsForTheActualEndAndRemainsCancellable() {
        main { controller().seekTo(58_000); controller().play() }
        await { controller().isPlaying && controller().currentPosition >= 58_000L }
        main { PlaybackController.setSleepTimer(0, extendToFinishTrack = true) }
        Thread.sleep(700)
        main {
            assertTrue("等待播完不能提前截掉曲尾", controller().playWhenReady)
            assertEquals("等待曲尾期间开关应保持开启并可取消", 0, PlaybackController.sleepRemaining.value)
        }
        await { !controller().playWhenReady }
        main {
            assertTrue("应完整播放到60秒末尾", controller().currentPosition >= 59_900L)
            assertNull(PlaybackController.sleepRemaining.value)
        }
    }

    @Test fun sleepTimerIgnoresNotificationMetadataAndStopsBeforeRepeating() {
        main { controller().repeatMode = Player.REPEAT_MODE_ONE; controller().play() }
        await { controller().isPlaying }
        main {
            PlaybackController.setSleepTimer(0, extendToFinishTrack = true)
            // 使用服务绑定的真实 ExoPlayer，不能用不产生 Media3 回调的代理证明此契约。
            val player = servicePlayer()
            syncNotificationMetadata(player, null, lyricsEnabled = false, coverEnabled = false)
            syncNotificationMetadata(player, null, lyricsEnabled = true, coverEnabled = false)
            assertEquals(0, PlaybackController.sleepRemaining.value)
            assertTrue(player.playWhenReady)
            player.seekTo(58_000)
        }
        await { !controller().playWhenReady }
        main {
            assertEquals("单曲循环不能绕过定时停止", 1, controller().currentMediaItemIndex)
            assertTrue("应播完而非提前暂停或重播", controller().currentPosition >= 59_900L)
            assertNull(PlaybackController.sleepRemaining.value)
        }
    }

    private fun exitFromNotification() {
        val result = main { controller().sendCustomCommand(SessionCommand("com.leyu.melora.action.EXIT", Bundle.EMPTY), Bundle.EMPTY) }
        assertEquals("退出命令必须完成，不能靠Media3的30秒解绑超时", SessionResult.RESULT_SUCCESS,
            result.get(3, TimeUnit.SECONDS).resultCode)
        awaitExited()
    }

    private fun awaitExited() {
        await {
            !PlaybackService.isRunning && controllerOrNull() == null &&
                context.getSystemService(NotificationManager::class.java).activeNotifications.none {
                    it.notification.category == Notification.CATEGORY_TRANSPORT
                }
        }
    }

    private fun controllerOrNull(): MediaController? = PlaybackController.javaClass.getDeclaredField("controller")
        .apply { isAccessible = true }.get(PlaybackController) as? MediaController
    private fun controller() = requireNotNull(controllerOrNull())
    private fun await(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (!main(predicate)) {
            assertTrue("Playback service transition timed out", SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(20)
        }
    }
    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }
}
