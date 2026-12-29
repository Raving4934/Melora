package com.leyu.melora.playback.local

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.MeloraDataSourceFactory
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.DownloadMetadataWriter
import com.leyu.melora.playback.DsdToPcmPipeline
import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.playback.PcmEffectsAudioProcessor
import com.leyu.melora.playback.PcmPipeline
import com.leyu.melora.playback.PlaybackAudioProcessorChain
import com.leyu.melora.playback.PlaybackRenderersFactory
import com.leyu.melora.playback.TrackRegistry
import com.leyu.melora.playback.UiTrack
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class LocalDecoderInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val root = Files.createTempDirectory(context.cacheDir.toPath(), "local-decode").toFile()
    private val factory = MeloraDataSourceFactory(context, DefaultDataSource.Factory(context))

    @After fun cleanup() { root.deleteRecursively() }

    private fun fixture(asset: String) = File(root, asset.substringAfterLast('/')).also { file ->
        instrumentation.context.assets.open(asset).use { input -> file.outputStream().use(input::copyTo) }
    }

    @Test fun flacSixPointOneKeepsBackCenterBeforeSideChannels() {
        val header = "664c6143800000221000100000008e01500f17700d7000001006".hexToByteArray().copyOf(42)
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setInitializationData(listOf(header)).build()
        NativeFlacDecoder(format).use {
            assertEquals(7, it.pcmFormat.channelCount)
            assertEquals(0x1c3c, androidx.media3.common.util.Util.getAudioTrackChannelConfig(it.pcmFormat))
        }
    }

    @Test fun flacPreservesIntegerLowBitsAcrossShortWritesAndFlush() {
        // 合成 48 kHz 双声道，每帧 32 对样本，左侧最大正值、右侧最小负值加一。
        fun verify(encoding: Int, streamInfo: String, frame: String, pair: String) {
            val header = ("664c614380000022" + streamInfo).hexToByteArray().copyOf(42)
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC)
                .setInitializationData(listOf(header)).build()
            val packet = frame.hexToByteArray()
            val input = ByteBuffer.allocateDirect(packet.size + 1)
            val expected = pair.repeat(32).hexToByteArray()
            NativeFlacDecoder(format).use { decoder ->
                assertEquals(encoding, decoder.pcmFormat.pcmEncoding)
                assertEquals(48_000, decoder.pcmFormat.sampleRate)
                input.position(1)
                input.put(packet).position(1)
                val pcm = decoder.decode(input)
                assertFalse(input.hasRemaining())
                val actual = ByteArray(expected.size)
                pcm.get(actual, 0, 5)
                assertSame(pcm, decoder.decode(input))
                pcm.get(actual, 5, actual.size - 5)
                assertArrayEquals(expected, actual)
                assertFalse(decoder.decode(input).hasRemaining())

                // 48 kHz 下 250 µs 正好 12 个采样帧，重试不能再次裁剪。
                val sampleBytes = expected.size / 32
                decoder.decode(input.apply { position(1) }, 250).get()
                assertEquals(20 * sampleBytes - 1, decoder.decode(input, 250).remaining())
                val clip = decoder.decode(input.apply { position(1) }, 250, 500)
                assertEquals(12 * sampleBytes, clip.position())
                assertEquals(24 * sampleBytes, clip.limit())
                clip.get()
                assertEquals(12 * sampleBytes - 1, decoder.decode(input).remaining())
                assertEquals(0, decoder.decode(input.apply { position(1) }, 500, 500).limit())
                assertEquals(0, decoder.decode(input.apply { position(1) }, 667).limit())
                assertEquals(sampleBytes, decoder.decode(input.apply { position(1) }, 646).remaining())
                decoder.flush()
                assertFalse(pcm.hasRemaining())
                input.put(packet.size, (packet.last().toInt() xor 1).toByte())
                assertThrows(IOException::class.java) { decoder.decode(input.apply { position(1) }) }
                decoder.flush()
                input.put(packet.size, packet.last())
                decoder.decode(input.apply { position(1) }).get(actual)
                assertArrayEquals(expected, actual)
            }
        }
        verify(C.ENCODING_PCM_16BIT, "0020002000000f00000f0bb802f000000020", "fff86a18001fd8007fff008001450f", "ff7f0180")
        verify(C.ENCODING_PCM_24BIT, "002000200000110000110bb8037000000020", "fff86a1c001f73007fffff008000017876", "ffff7f010080")
        verify(C.ENCODING_PCM_32BIT, "002000200000130000130bb803f000000020", "fff86a1e001fa5007fffffff00800000015c49", "ffffff7f01000080")
        assertThrows(IOException::class.java) { NativeFlacDecoder(Format.Builder().build()) }
    }

    @Test fun commonFilesKeepTheirOriginalBytes() {
        for (name in listOf("fixture-128.mp3", "fixture-16.flac", "fixture-lyrics.m4a", "fixture-lyrics.opus",
            "scheduling-short-blocks.ogg")) {
            val file = fixture("audio/$name")
            assertArrayEquals(name, file.readBytes(), read(DataSpec(Uri.fromFile(file))))
        }
    }

    @Test fun compressedCueSeeksMatchSequentialPcmWithoutChangingWholeFiles() {
        for ((name, codec, frames) in listOf(
            Triple("fixture-128.mp3", "MP3", 44_100),
            Triple("fixture-lyrics.opus", "Opus", 12_000),
            Triple("fixture-lyrics.m4a", "AAC", 12_000),
            Triple("fixture-itunsmpb-aac.m4a", "AAC", 12_000),
        )) {
            val file = fixture("audio/$name")
            val uri = Uri.fromFile(file)
            val raw = JSONObject().put("localUri", uri.toString()).put("cue", CueTrack(2, 13, 226).toJson())
            val track = UiTrack("local_" + root.name + name, name, "", "", LocalSong.SOURCE, raw = raw)
            TrackRegistry.register(track)
            try {
                val spec = DataSpec(TrackRegistry.songUri(track.uid))
                val pcm = read(spec)
                assertEquals(name, 44 + frames * 2, pcm.size)
                assertEquals(name, frames * 2, ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).getInt(40))
                assertEquals(codec, TrackRegistry.resolved(track.uid, spec.uri)?.decodedSource?.codecLabel)
                for (offset in listOf(44, 45, 4_139, pcm.size - 1, 44)) {
                    val end = minOf(pcm.size, offset + 1_031)
                    assertArrayEquals(name, pcm.copyOfRange(offset, end), read(spec.subrange(offset.toLong(), 1_031)))
                }
                assertArrayEquals(file.readBytes(), read(DataSpec(uri)))
            } finally {
                TrackRegistry.forget(listOf(track.uid))
            }
        }
    }

    @Test fun cueMp3KeepsItsByteLayoutAcrossReopens() {
        val file = fixture("audio/fixture-128.mp3")
        // 跳过此夹具的 ID3 和 Info 帧，保留不带时长表的完整 MPEG 音频帧。
        val original = file.readBytes().let { it.copyOfRange(528, it.size) }
        file.writeBytes(original)
        val uri = Uri.fromFile(file)
        val resolution = TrackRegistry.Resolution("local", "localmedia", localUri = uri.toString(), cue = true)
        val spec = DataSpec.Builder().setUri(uri).setCustomData(resolution).build()
        val source = LocalPlaybackDataSource(context, DefaultDataSource.Factory(context).createDataSource())
        val pcm = read(spec, source)
        assertEquals(44 + 46_080 * 2, pcm.size)
        val offset = 50_003
        val range = spec.subrange(offset.toLong(), 511)
        val expected = pcm.copyOfRange(offset, offset + 511)
        assertArrayEquals(expected, read(range, source))

        // 先改变源长度，再让原生探测失败。两种情况都不能用 WAV 的偏移去找 MP3 字节。
        val nearStart = spec.subrange(48, 511)
        file.appendBytes(byteArrayOf(0))
        assertThrows(IOException::class.java) { read(nearStart, source) }
        val undecodable = ByteArray(original.size)
        file.writeBytes(undecodable)
        assertThrows(IOException::class.java) { read(nearStart, source) }

        val fallback = LocalPlaybackDataSource(context, DefaultDataSource.Factory(context).createDataSource())
        val fallbackSpec = spec.buildUpon().setCustomData(resolution.copy()).build()
        assertArrayEquals(undecodable, read(fallbackSpec, fallback))
        file.writeBytes(original)
        assertArrayEquals(expected, read(range, source))
        assertArrayEquals(original.copyOfRange(44, 555), read(fallbackSpec.subrange(44, 511), fallback))
    }

    @Test fun mp3ScanReadAheadDrainsAndResetsAtSourceBoundaries() {
        val bytes = ByteArray(128) { (it * 31).toByte() }
        val requested = mutableListOf<Int>()
        val data = ByteArrayDataSource(bytes)
        val shortReads = object : DataSource by data {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length > 0) requested += length
                return data.read(buffer, offset, minOf(length, 11))
            }
        }
        val source = LocalPlaybackDataSource(context, shortReads)
        val received = ByteArray(20)
        fun expectRead(position: Int, limit: Int, count: Int) {
            assertEquals(count, source.read(received, 2, limit))
            if (count > 0) {
                assertArrayEquals(bytes.copyOfRange(position, position + count), received.copyOfRange(2, 2 + count))
            }
        }

        try {
            assertEquals(128L, source.open(DataSpec(Uri.fromFile(root.resolve("first.mp3")))))
            val first = source.responseHeaders as LocalStreamInfo
            first.setMp3ScanReadAhead(true)
            expectRead(0, 0, 0)
            assertTrue(requested.isEmpty())
            expectRead(0, 5, 5)
            assertTrue(requested.single() > 11)

            first.setMp3ScanReadAhead(false)
            expectRead(5, 0, 0)
            expectRead(5, 12, 6)
            assertEquals(1, requested.size)
            expectRead(11, 7, 7)
            assertEquals(7, requested.last())

            first.setMp3ScanReadAhead(true)
            expectRead(18, 3, 3)
            source.close()

            val other = DataSpec.Builder().setUri(Uri.fromFile(root.resolve("other.mp3")))
                .setPosition(125).setLength(3).build()
            assertEquals(3L, source.open(other))
            first.setMp3ScanReadAhead(true)
            expectRead(125, 1, 1)
            assertEquals(1, requested.last())
            (source.responseHeaders as LocalStreamInfo).setMp3ScanReadAhead(true)
            expectRead(126, 15, 2)
            assertTrue(requested.last() > 15)
            expectRead(128, 4, C.RESULT_END_OF_INPUT)
            expectRead(128, 0, 0)
            source.close()

            source.open(DataSpec(Uri.parse("https://example.invalid/audio.mp3")))
            assertFalse(source.responseHeaders is LocalStreamInfo)
            first.setMp3ScanReadAhead(true)
            expectRead(0, 4, 4)
            assertEquals(4, requested.last())
        } finally {
            source.close()
        }
    }

    @Test fun mp3ScanResumesBlockReadsAfterAnInterruptedSeek() {
        // 48 kHz 单声道，每个静音帧 24 ms。长度超过初次加载区间，定位到末秒时仍需补扫。
        val frameCount = 2_048
        val frame = ByteBuffer.allocate(768).putInt(0xfffbd4c0.toInt()).array()
        val file = root.resolve("retry.mp3")
        file.outputStream().buffered().use { out -> repeat(frameCount) { out.write(frame) } }
        var blocks = 0
        var interrupted = false
        var resumedAt = 0L
        val sources = DataSource.Factory {
            val source = factory.createDataSource()
            source.addTransferListener(object : TransferListener {
                override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                    if (interrupted) resumedAt = dataSpec.position
                }
                override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                    if (bytesTransferred == 64 * 1024) blocks++
                }
            })
            object : DataSource by source {
                override fun getResponseHeaders() = source.responseHeaders
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (!interrupted && blocks == 3) {
                        interrupted = true
                        throw IOException("中断补扫")
                    }
                    return source.read(buffer, offset, length)
                }
            }
        }
        val bytes = play(listOf(file), listOf(null), startMs = frameCount * 24L - 1_000, sources = sources)
        assertTrue("补扫中断后应从文件中途续读", resumedAt > 0L)
        assertEquals(48_000L * 2, bytes)
        assertTrue("续读时未恢复块预读", blocks > 3)
    }

    @Test fun opusSeekAfterReadingToEndKeepsTheLastPageAligned() {
        // 将单页夹具的 13 个 20 ms 包扩展为三页，末页仍按原值裁尾。
        val file = fixture("audio/fixture-lyrics.opus")
        val page = OggPage()
        val input = DataInputStream(file.readBytes().inputStream())
        file.outputStream().use { out ->
            repeat(2) {
                check(page.read(input))
                out.write(page.bytes, 0, page.size)
            }
            check(page.read(input) && page.last && page.segmentCount == 13)
            val header = OGG_PAGE_HEADER_BYTES
            val payload = page.size - page.payloadOffset
            val block = ByteBuffer.allocate(header + 4 * (page.size - header)).order(ByteOrder.LITTLE_ENDIAN)
            block.put(page.bytes, 0, header).put(header - 1, (4 * page.segmentCount).toByte())
            repeat(4) { block.put(page.bytes, header, page.segmentCount) }
            repeat(4) { block.put(page.bytes, page.payloadOffset, payload) }
            val samples = page.segmentCount * 960L
            val padding = samples - page.granule
            repeat(3) { index ->
                val last = index == 2
                val granule = (index + 1) * 4 * samples - if (last) padding else 0L
                block.put(5, (if (last) OGG_PAGE_LAST else 0).toByte()).putLong(6, granule).putInt(18, index + 2)
                block.putInt(22, oggChecksum(block.array(), block.capacity()))
                out.write(block.array())
            }
        }
        requireNotNull(DecodedAudio.open(context, Uri.fromFile(file), playback = true, cue = true)).use { audio ->
            val all = ByteArray(audio.length.toInt())
            assertEquals(44, audio.read(all, 0, all.size))
            assertEquals(all.size - 44, audio.read(all, 44, all.size - 44))
            val chunk = ByteArray(4096)
            for (offset in listOf(44 + (all.size - 44) / 2, all.size - 10_000, all.size - 14)) {
                audio.seek(offset.toLong())
                val size = audio.read(chunk, 0, chunk.size)
                val expected = all.copyOfRange(offset, minOf(all.size, offset + chunk.size))
                assertArrayEquals(expected, chunk.copyOf(size))
            }
        }
    }

    @Test fun alacRangeIsSampleAccurateIncludingUnalignedOffsetsAndEndOfInput() {
        val uri = Uri.fromFile(fixture("audio/fixture-alac.m4a"))
        val spec = DataSpec(uri)
        val all = read(spec)
        assertEquals("RIFF", String(all, 0, 4, Charsets.US_ASCII))
        assertEquals(44 + 44100 * 4, all.size)
        for (position in listOf(0, 21, 44, 45, 12345, 80008, all.size - 1, all.size)) {
            assertArrayEquals("offset=$position", all.copyOfRange(position, minOf(all.size, position + 511)),
                read(spec.subrange(position.toLong(), 511)))
        }
        // 同一解码器反复跨越 ALAC 包边界、读到末尾后再回退，不得复用上一段样本。
        requireNotNull(DecodedAudio.open(context, uri, playback = true)).use { audio ->
            val chunk = ByteArray(513)
            for (position in listOf(all.size - 1, 44, 16427, 16428, 16429, 88031, 16427, 45)) {
                audio.seek(position.toLong())
                val size = audio.read(chunk, 0, chunk.size)
                assertEquals(minOf(all.size - position, chunk.size), size)
                assertArrayEquals(all.copyOfRange(position, position + size), chunk.copyOf(size))
            }
        }
        assertThrows(androidx.media3.datasource.DataSourceException::class.java) {
            read(spec.subrange(all.size.toLong() + 1))
        }
    }

    @Test fun wmaLengthMatchesDecodedFramesAndLastSampleIsSeekable() {
        val spec = DataSpec(Uri.fromFile(fixture("audio/fixture-v2.wma")))
        val all = read(spec)
        // ASF 标称 1 秒，实际为 21 个 2048 采样的单声道块。
        assertEquals(44 + 21 * 2048 * 2, all.size)
        assertEquals(all.size - 44, java.nio.ByteBuffer.wrap(all).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(40))
        assertArrayEquals(all.takeLast(17).toByteArray(), read(spec.subrange(all.size - 17L)))
    }

    @Test fun cueRescanUpdatesExistingClipsAndLyricsWithoutReplacingOtherItems() {
        val file = fixture("audio/fixture-alac.m4a")
        val song = LocalSong(root.name, Uri.fromFile(file).toString(), "专辑", "", "", 1000L,
            file.length(), "audio/alac", 44100, 0, 1, 1, folder = root.name)
        fun split(frame: Int) = requireNotNull(parseCueSheet(
            "FILE \"fixture-alac.m4a\" WAVE\nTRACK 01 AUDIO\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 00:00:$frame",
            mapOf(file.name to song),
        )).values.single()
        val original = LocalMediaStore.snapshot().songs
        val old = split(30)
        val tracks = old.map { UiTrack.fromOnline(it.toOnlineSong()) }
        try {
            LocalMediaStore.replaceAll(original + old)
            TrackRegistry.registerAll(tracks)
            val items = tracks.map(PlaybackController::buildItem)
            val other = MediaItem.fromUri(Uri.fromFile(file))
            LocalMediaStore.replaceAll(original + split(45))
            instrumentation.runOnMainSync {
                val player = ExoPlayer.Builder(context).build()
                try {
                    player.setMediaItems(items + other + items.last(), 1, 180L)
                    assertTrue(PlaybackController.refreshCueClips(player))
                    assertEquals(600L, player.getMediaItemAt(0).clippingConfiguration.endPositionMs)
                    for (i in listOf(1, 3)) {
                        val item = player.getMediaItemAt(i)
                        assertEquals(600L, item.clippingConfiguration.startPositionMs)
                        val cue = requireNotNull(CueTrack.fromJson(TrackRegistry.get(item)?.raw))
                        assertEquals(50L, cue.relativeLyrics(listOf(LyricLine(650L, "词"))).single().startMs)
                    }
                    assertEquals(other, player.getMediaItemAt(2))
                    assertEquals(1, player.currentMediaItemIndex)
                    assertEquals(180L, player.currentPosition)
                    assertFalse(player.playWhenReady)
                    assertFalse(PlaybackController.refreshCueClips(player))
                } finally { player.release() }
            }
        } finally {
            TrackRegistry.forget(tracks.map(UiTrack::audioUid))
            LocalMediaStore.replaceAll(original)
        }
    }

    @Test fun cueQueueSeeksInsideEachClipAndStopsAtItsBoundary() {
        val file = fixture("audio/fixture-alac.m4a")
        val song = LocalSong(root.name, Uri.fromFile(file).toString(), "专辑", "", "", 1000L,
            file.length(), "audio/alac", 44100, 0, 1, 1, folder = root.name)
        val sheet = "FILE \"fixture-alac.m4a\" WAVE\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n" +
            "TRACK 02 AUDIO\nINDEX 01 00:00:30"
        val songs = requireNotNull(parseCueSheet(sheet, mapOf(file.name to song))).values.single()
        val items = songs.map { local ->
            val track = UiTrack.fromOnline(local.toOnlineSong())
            TrackRegistry.register(track)
            PlaybackController.buildItem(track)
        }
        val done = CountDownLatch(1)
        val durations = linkedMapOf<Int, Long>()
        val order = mutableListOf<Int>()
        var seekAt = -1L
        var failure: PlaybackException? = null
        lateinit var player: ExoPlayer
        try {
            instrumentation.runOnMainSync {
                player = ExoPlayer.Builder(context, PlaybackRenderersFactory(context, PcmEffectsAudioProcessor()))
                    .setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build()
                player.volume = 0f
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) { failure = error; done.countDown() }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (mediaItem != null) order += player.currentMediaItemIndex
                    }
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (player.playbackState == Player.STATE_READY) {
                            val index = player.currentMediaItemIndex
                            durations[index] = player.duration
                            if (index == 1 && seekAt < 0) {
                                player.seekTo(180)
                                seekAt = player.currentPosition
                            }
                        }
                        if (player.playbackState == Player.STATE_ENDED) done.countDown()
                    }
                })
                player.setMediaItems(items)
                player.prepare()
                player.play()
            }
            assertTrue(done.await(15, TimeUnit.SECONDS))
            failure?.let { throw it }
            assertEquals(listOf(0, 1), order)
            assertEquals(mapOf(0 to 400L, 1 to 600L), durations)
            assertTrue("seek=$seekAt", seekAt in 180..200)
        } finally {
            instrumentation.runOnMainSync { player.release() }
            TrackRegistry.forget(items.map { it.mediaId })
        }
    }

    @Test fun dsfTagSizeDoesNotChangePcmDurationOrSamples() {
        val file = File(root, "block.dsf")
        val size = 92 + 8192
        file.writeBytes(ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("DSD ".toByteArray()).putLong(28).putLong(size.toLong()).putLong(0)
            put("fmt ".toByteArray()).putLong(52).putInt(1).putInt(0).putInt(2).putInt(2)
            putInt(2822400).putInt(1).putLong(32768).putInt(4096).putInt(0)
            put("data".toByteArray()).putLong(8204).put(ByteArray(8192) { 0x55 })
        }.array())
        val spec = DataSpec(Uri.fromFile(file))
        val before = read(spec)
        assertEquals("MDSD", String(before, 0, 4, Charsets.US_ASCII))
        assertEquals(MELORA_DSD_HEADER_SIZE + 4096 * 2, before.size)
        // 0x55 LSB-first reverses to 0xAA MSB-first in canonical AV_SAMPLE_FMT_DSD.
        assertEquals(0xAA.toByte(), before[MELORA_DSD_HEADER_SIZE])
        assertEquals(0xAA.toByte(), before.last())
        val lyric = EmbeddedLyrics("[00:00.00]" + "测试".repeat(1500))
        DownloadMetadataWriter.write(file, ".dsf", "", "", "", null, lyric)
        assertEquals(lyric, LocalTagReader.embeddedLyrics(context, spec.uri.toString()))
        assertArrayEquals(before, read(spec))
        // 文件总长能覆盖伪造采样数，但 ID3 不能补齐缺失的双声道帧。
        file.writeBytes(file.readBytes().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putLong(64, 32_776) })
        assertNull(DecodedAudio.open(context, spec.uri, playback = true)?.use { it.metadata })
    }

    @Test fun dsdPcmSpeedHandoffDrainsAllConverterSamplesEvenWithShortWrites() {
        val pcmFormat = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_32BIT).setSampleRate(88_200).setChannelCount(2).build()

        fun render(trackEnd: Boolean, reference: ByteArray? = null): ByteArray {
            val pcm = PcmPipeline(
                pcmFormat, null, C.ENCODING_PCM_32BIT, true, reference != null,
                PlaybackParameters.DEFAULT, PlaybackAudioProcessorChain(PcmEffectsAudioProcessor()),
            )
            val stream = ByteBuffer.allocateDirect(65_538)
            repeat(stream.capacity()) { i -> stream.put(if (i / 8 % 2 == 0) 0x69.toByte() else 0x96.toByte()) }
            stream.flip()
            val bytes = ByteArrayOutputStream()
            fun collect(buffer: ByteBuffer): Boolean {
                val chunk = ByteArray(minOf(56, buffer.remaining()))
                buffer.get(chunk)
                bytes.write(chunk)
                return !buffer.hasRemaining()
            }
            return DsdToPcmPipeline(352_800, 2, 88_200, pcm).use { pipeline ->
                var calls = 0
                if (reference != null) {
                    // 故意在非整窗位置切速。转换器仍有右窗，不能在旧速度段补零排空它。
                    stream.limit(32_770)
                    while (!pipeline.write(stream, ::collect)) check(++calls < 2_000)
                    val cut = bytes.size()
                    assertTrue(cut in 1 until 32_770)
                    while (!pipeline.changeSpeed(PlaybackParameters(1.5f), ::collect)) check(++calls < 2_000)
                    assertArrayEquals(reference.copyOf(cut), bytes.toByteArray())
                    assertEquals(cut / 8 * 1_000_000L / 88_200, pipeline.sourceDurationUs)
                    stream.limit(stream.capacity())
                }
                while (!pipeline.write(stream, ::collect)) check(++calls < 2_000)
                val beforeDrain = bytes.size()
                while (!pipeline.drain(trackEnd, ::collect)) check(++calls < 2_000)
                val complete = bytes.toByteArray()
                assertTrue("expected resampler tail", complete.size > beforeDrain)
                if (reference != null) {
                    assertTrue(complete.size < reference.size)
                    assertEquals(reference.size / 8 * 1_000_000L / 88_200, pipeline.sourceDurationUs)
                }
                assertTrue(pipeline.drain(trackEnd, ::collect))
                assertArrayEquals(complete, bytes.toByteArray())
                complete
            }
        }

        val reference = render(true)
        assertArrayEquals(reference, render(false))
        render(true, reference)
    }

    @Test fun nativeDsdToPcmConverterAndExoPlayerDsfFallbackWork() {
        // 1. Direct libswresample AV_SAMPLE_FMT_DSD -> S32 PCM sanity check.
        NativeDsdToPcm(352_800, 2, 88_200).use { conv ->
            assertTrue("NativeDsdToPcm failed to open", conv.isOpen)
            val silenceIn = ByteBuffer.allocateDirect(4096)
            repeat(4096) { silenceIn.put(0x69.toByte()) }
            silenceIn.flip()
            val pcmOut = ByteBuffer.allocateDirect(65_536).order(ByteOrder.LITTLE_ENDIAN)
            val wroteSil = conv.convert(silenceIn, silenceIn.remaining(), pcmOut)
            assertTrue("expected silence PCM bytes, got $wroteSil", wroteSil > 0)
            pcmOut.flip()
            var maxAbsSil = 0L
            while (pcmOut.remaining() >= 4) {
                val sample = kotlin.math.abs(pcmOut.int.toLong())
                if (sample > maxAbsSil) maxAbsSil = sample
            }
            assertTrue("DSD 0x69 silence amplitude too high: $maxAbsSil", maxAbsSil < (1L shl 26))

            // Alternating 0xFF/0x00 yields strong audible PCM energy.
            val toneIn = ByteBuffer.allocateDirect(8192)
            for (i in 0 until 8192) toneIn.put(if ((i / 8) % 2 == 0) 0xFF.toByte() else 0x00.toByte())
            toneIn.flip()
            pcmOut.clear()
            val wroteTone = conv.convert(toneIn, toneIn.remaining(), pcmOut)
            assertTrue("expected tone PCM bytes, got $wroteTone", wroteTone > 0)
            pcmOut.flip()
            var maxAbsTone = 0L
            while (pcmOut.remaining() >= 4) {
                val sample = kotlin.math.abs(pcmOut.int.toLong())
                if (sample > maxAbsTone) maxAbsTone = sample
            }
            assertTrue("DSD tone amplitude too low: $maxAbsTone", maxAbsTone > (1L shl 24))
        }

        // 2. End-to-end ExoPlayer DSF playback + mid-track seek + honest DSD -> PCM signal reporting.
        val block = 4096
        val blocksPerCh = 44 // ~0.51s at DSD64
        val audioBytes = blocksPerCh * block * 2
        val totalSamplesPerCh = blocksPerCh.toLong() * block.toLong() * 8L
        val file = File(root, "playback.dsf")
        file.writeBytes(ByteBuffer.allocate(92 + audioBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("DSD ".toByteArray()).putLong(28).putLong((92 + audioBytes).toLong()).putLong(0)
            put("fmt ".toByteArray()).putLong(52).putInt(1).putInt(0).putInt(2).putInt(2)
            putInt(2822400).putInt(1).putLong(totalSamplesPerCh).putInt(block).putInt(0)
            put("data".toByteArray()).putLong((12 + audioBytes).toLong())
            put(ByteArray(audioBytes) { 0x69 })
        }.array())

        val uid = "local_dsf_" + root.name
        val raw = JSONObject().put("localUri", Uri.fromFile(file).toString())
        TrackRegistry.register(UiTrack(uid, file.name, "", "", LocalSong.SOURCE, raw = raw))
        val item = MediaItem.Builder().setMediaId(uid).setUri(TrackRegistry.songUri(uid)).build()
        val done = CountDownLatch(1)
        val seenSignals = mutableListOf<OutputSignal>()
        var failure: PlaybackException? = null
        var sought = false
        lateinit var player: ExoPlayer
        try {
            instrumentation.runOnMainSync {
                val renderers = PlaybackRenderersFactory(
                    context,
                    PcmEffectsAudioProcessor(),
                    publish = { sig -> sig?.let(seenSignals::add) },
                )
                player = ExoPlayer.Builder(context, renderers)
                    .setMediaSourceFactory(playbackSources(factory))
                    .build()
                player.volume = 0f
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) { failure = error; done.countDown() }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY && !sought) {
                            sought = true
                            player.seekTo(200L)
                        }
                        if (playbackState == Player.STATE_ENDED) done.countDown()
                    }
                })
                player.setMediaItem(item)
                player.prepare()
                player.play()
            }
            assertTrue("DSF playback timed out", done.await(20, TimeUnit.SECONDS))
            failure?.let { throw it }
            assertTrue("expected seek during playback", sought)
            assertTrue(
                "expected DSD64 -> PCM in signals: $seenSignals",
                seenSignals.any { it.processing.contains("DSD64 → PCM") },
            )
            AudioOutputSignal.reset()
        } finally {
            instrumentation.runOnMainSync { player.release() }
            TrackRegistry.forget(listOf(uid))
        }
    }

    @Test fun rewrittenWmaKeepsPcmAndSeekRanges() {
        val file = fixture("audio/fixture-v2.wma")
        val spec = DataSpec(Uri.fromFile(file))
        val before = read(spec)
        val lyric = EmbeddedLyrics("[00:00.00]原文", "<tt><body><p begin=\"0s\" end=\"1s\">原文</p></body></tt>")
        DownloadMetadataWriter.write(file, ".wma", "", "", "", null, lyric)
        assertEquals(lyric, LocalTagReader.embeddedLyrics(context, spec.uri.toString()))
        assertArrayEquals(before, read(spec))
        assertArrayEquals(before.copyOfRange(54321, 54832), read(spec.subrange(54321, 511)))
    }

    private fun read(spec: DataSpec, source: DataSource = factory.createDataSource()): ByteArray {
        val result = ByteArrayOutputStream()
        try {
            source.open(spec)
            val buffer = ByteArray(1031)
            while (true) {
                val count = source.read(buffer, 2, 1029)
                if (count == -1) break
                assertTrue(count > 0)
                result.write(buffer, 2, count)
            }
        } finally {
            source.close()
            source.close()
        }
        return result.toByteArray()
    }

    @Test fun playsThroughAppQueueAndSwitchesBetweenNativeAndPlatformDecoders() {
        val files = listOf("fixture-alac.m4a", "fixture-128.mp3", "fixture-v2.wma", "fixture-lyrics.m4a")
        play(files.map { fixture("audio/$it") }, listOf("ALAC", null, "WMA", null))
    }

    @Test fun opusEosWritesOnlyAudibleFrames() {
        val song = fixture("audio/fixture-lyrics.opus")
        // 250 ms 单声道，20 ms 一包，预跳过 6.5 ms。覆盖首包、跨包、包边界和最后一包。
        for (seekMs in listOf(0L, 4L, 14L, 20L, 239L, 249L)) {
            assertEquals("seek=$seekMs", (250 - seekMs) * 48 * 2, play(listOf(song), listOf(null), startMs = seekMs))
        }
    }

    @Test fun opusSeekAfterPreparingKeepsTheLastAudibleSamples() {
        val song = fixture("audio/fixture-lyrics.opus")
        for (seekMs in listOf(20L, 239L, 249L)) {
            val bytes = play(listOf(song), listOf(null), startMs = seekMs, seekWhenReady = true)
            assertEquals("seek=$seekMs", (250 - seekMs) * 48 * 2, bytes)
        }
    }

    @Test fun opusCueRejectsAnUnverifiedEndPage() {
        val file = fixture("audio/fixture-lyrics.opus")
        val data = file.readBytes()
        file.writeBytes(data + byteArrayOf(0))
        val uri = Uri.fromFile(file)
        assertNull(DecodedAudio.open(context, uri, playback = true, cue = true)?.use { it.metadata })
        assertArrayEquals(file.readBytes(), read(DataSpec(uri)))
    }

    @Test fun opusCueCutsAcrossPreSkipAndPacketEdges() {
        val file = fixture("audio/fixture-lyrics.opus")
        val clips = listOf(CueTrack(1, 0, 151), CueTrack(2, 151, 178), CueTrack(3, 178, null))
        for ((clip, ms) in clips.zip(listOf(151L, 27L, 72L))) {
            assertEquals(ms * 96, play(listOf(file), listOf("Opus"), clips = listOf(clip)))
        }
        assertEquals(250L * 96, play(clips.map { file }, clips.map { "Opus" }, clips = clips))
    }

    @Test fun cueWithOnlyFileNamesKeepsOneOutputAcrossContiguousCuts() {
        val clips = listOf(CueTrack(1, 0, 70), CueTrack(2, 70, 130), CueTrack(3, 130, 200))
        // 200 ms 单声道，24 位 ALAC 由 32 位 PCM 承载，其余样本为 16 位。
        for ((name, codec, expectedBytes) in listOf(
            Triple("fixture-lyrics.m4a", "AAC", 9_600L * 2),
            Triple("fixture-alac.m4a", "ALAC", 8_820L * 4),
            Triple("fixture-v2.wma", "WMA", 8_820L * 2),
            Triple("scheduling-short-blocks.ogg", null, 9_600L * 2),
        )) {
            val file = fixture("audio/$name")
            val bytes = play(clips.map { file }, clips.map { codec }, clips = clips)
            assertEquals(name, expectedBytes, bytes)
        }
    }

    @Test fun flacClipWritesOnlySamplesBetweenCueBoundaries() {
        assertClipBoundaries(fixture("audio/fixture-16.flac"))
    }

    @Test fun mp3CueKeepsOneOutputAndCutsInsideDecoderFrames() {
        val file = fixture("audio/fixture-128.mp3")
        val clips = listOf(CueTrack(1, 0, 400), CueTrack(2, 400, 413), CueTrack(3, 413, null))
        assertEquals(1_146L, play(listOf(file), listOf("MP3"), clips = listOf(clips[1])))
        assertEquals(88_200L, play(clips.map { file }, clips.map { "MP3" }, clips = clips))
    }

    @Test fun mp3SeekMatchesTheAudibleFrameCountBeforeAndAfterPreparation() {
        val file = fixture("audio/fixture-128.mp3")
        for (ready in listOf(false, true)) {
            // 995 ms 恰好落在 43879.5 帧。编码延迟转微秒再裁剪会少裁一帧。
            for (ms in listOf(48L, 310L, 995L, 999L)) {
                val frames = 44_100 - (ms * 44_100 + 500) / 1_000
                assertEquals("ready=$ready seek=$ms", 2 * frames,
                    play(listOf(file), listOf(null), startMs = ms, seekWhenReady = ready))
            }
        }
        assertEquals(3L * 44_100, play(listOf(file, file), listOf(null, null), startMs = 500))
    }

    @Test fun mp3UsesOriginalXingTrimWhenSwitchingTracks() {
        val song = fixture("audio/fixture-128.mp3")
        val bytes = play(listOf(song, song), listOf(null, null)) { format ->
            assertEquals(576, format.encoderDelay)
            assertEquals(1_404, format.encoderPadding)
        }
        assertEquals(2L * 44_100 * 2, bytes)
    }

    @Test fun mp3ShortPaddingKeepsTheSeekMapInSyncWithPcm() {
        val song = fixture("audio/fixture-128.mp3")
        // 该样本包含 40 个音频帧。把 Info 中的 12 位尾填充改为 128，覆盖小于 529 的情况。
        val data = song.readBytes()
        val tag = data.toString(Charsets.ISO_8859_1).indexOf("Lavc")
        assertTrue(tag > 0)
        data[tag + 22] = (data[tag + 22].toInt() and 0xF0).toByte()
        data[tag + 23] = 128.toByte()
        song.writeBytes(data)
        val frames = 40 * 1152 - 576 - 128
        val bytes = play(listOf(song), listOf(null), expectedDurationMs = frames * 1000L / 44_100) {
            assertEquals(576, it.encoderDelay)
            assertEquals(128, it.encoderPadding)
        }
        assertEquals(frames * 2L, bytes)
    }

    @Test fun wavClipWritesOnlySamplesBetweenCueBoundaries() {
        val file = File(root, "clip.wav")
        file.writeBytes(pcmHeader(48_000, 1, 2, 48_000) + ByteArray(96_000))
        assertClipBoundaries(file)
    }

    @Test fun pcmClipDoesNotRewindPartialWrites() {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_24BIT).setChannelCount(2).setSampleRate(44_100).build()
        val pcm = ByteBuffer.allocateDirect(441 * 6)
        pcm.trimPcm(format, 1_000, 6_000)
        assertEquals(44 * 6, pcm.position())
        assertEquals(265 * 6, pcm.limit())
        pcm.position(100 * 6)
        pcm.trimPcm(format, 1_000, 6_000)
        assertEquals(100 * 6, pcm.position())
        assertEquals(265 * 6, pcm.limit())
        pcm.clear()
        pcm.trimPcm(format, 10_000, Long.MAX_VALUE)
        assertFalse(pcm.hasRemaining())
    }

    private fun assertClipBoundaries(file: File) {
        fun bytes(vararg cuts: Long, seek: Long = 0): Long {
            val clips = List(cuts.size - 1) { CueTrack(it + 1, cuts[it], cuts[it + 1]) }
            return play(clips.map { file }, clips.map { null }, startMs = seek, clips = clips)
        }
        // 短分轨落在单个音频块内。逐段检查，不能由相邻轨的多写和少写抵消。
        assertEquals(400L * 96, bytes(0, 400))
        assertEquals(13L * 96, bytes(400, 413))
        assertEquals(9L * 96, bytes(400, 413, seek = 4))
        assertEquals(587L * 96, bytes(413, 1000))
        assertEquals(96_000L, bytes(0, 400, 413, 1000))
        assertEquals(96_000L, bytes(0, 400, 800, 1000))
    }

    @Test fun flacSeekKeepsTheOverlappingBlockAcrossContainers() {
        // 同一秒 48 kHz 单声道静音，最后一个 FLAC 块从 960 ms 开始。
        for (name in listOf("fixture-16.flac", "fixture-16-flac.ogg", "fixture-16-flac.m4a", "fixture-16-flac.mka")) {
            val file = fixture("audio/$name")
            for (start in listOf(500L, 980L)) {
                assertEquals("$name at $start", (1000 - start) * 48 * 2, play(listOf(file), listOf(null), start))
            }
        }
    }

    @Test fun unsupportedDefaultFlacTrackFallsBackToPlayableAac() {
        val file = fixture("audio/fixture-flac-fallback.mka")
        val bytes = play(listOf(file), listOf(null)) { format ->
            assertEquals(MimeTypes.AUDIO_AAC, format.sampleMimeType)
            assertEquals(48_000, format.sampleRate)
        }
        assertTrue(bytes > 0)
    }

    @Test fun mp4FlacReportsSourceDepthIndependentlyOfDeviceOutput() {
        val file = fixture("audio/fixture-24-flac.m4a")
        val bytes = play(listOf(file), listOf(null)) { format ->
            assertEquals(MimeTypes.AUDIO_FLAC, format.sourceMimeType)
            assertEquals(24, AudioSpecification.fromFormat(format).bitDepth)
        }
        assertTrue(bytes > 0)
    }

    private fun play(
        files: List<File>,
        codecs: List<String?>,
        startMs: Long = 0,
        clips: List<CueTrack> = emptyList(),
        seekWhenReady: Boolean = false,
        expectedDurationMs: Long? = null,
        sources: DataSource.Factory = factory,
        checkSelected: ((Format) -> Unit)? = null,
    ): Long {
        val items = files.mapIndexed { index, file ->
            val uid = "local_" + root.name + file.name + index
            val raw = JSONObject().put("localUri", Uri.fromFile(file).toString())
            clips.getOrNull(index)?.let { raw.put("cue", it.toJson()) }
            val track = UiTrack(uid, file.name, "", "", LocalSong.SOURCE, raw = raw)
            TrackRegistry.register(track)
            PlaybackController.buildItem(track)
        }
        val done = CountDownLatch(1)
        var failure: PlaybackException? = null
        var selected: Format? = null
        lateinit var player: ExoPlayer
        var opened = 0
        var totalBytes = 0L
        try {
            instrumentation.runOnMainSync {
                val effects = PcmEffectsAudioProcessor()
                val renderers = PlaybackRenderersFactory(context, effects)
                val probe = renderers.outputProbe
                // 预读下一轨、重开输出都会清零探针。在播放线程逐轮累计，不能只看末轨快照。
                val measuring = RenderersFactory { handler, video, audio, text, metadata ->
                    renderers.createRenderers(handler, video, audio, text, metadata).map { renderer ->
                        if (renderer !== probe.renderer) renderer else object : ForwardingRenderer(renderer) {
                            override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) {
                                super.resetPosition(positionUs, sampleStreamIsResetToKeyFrame)
                                // 准备期间可能已写入首批 PCM，只统计实际定位后的输出。
                                if (seekWhenReady) totalBytes = 0L
                            }

                            override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                                val before = probe.snapshot
                                super.render(positionUs, elapsedRealtimeUs)
                                probe.sample(head = null, minimumFrames = 1)
                                val after = probe.snapshot
                                totalBytes += after.writtenBytes -
                                    if (after.generation == before.generation) before.writtenBytes else 0L
                            }
                        }
                    }.toTypedArray()
                }
                player = ExoPlayer.Builder(context, measuring)
                    .setMediaSourceFactory(playbackSources(sources)).build()
                player.volume = 0f
                player.addAnalyticsListener(object : AnalyticsListener {
                    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                        opened++
                    }
                })
                player.addListener(object : Player.Listener {
                    override fun onTracksChanged(tracks: Tracks) {
                        for (group in tracks.groups) {
                            if (group.type != C.TRACK_TYPE_AUDIO) continue
                            for (i in 0 until group.length) if (group.isTrackSelected(i)) selected = group.getTrackFormat(i)
                        }
                    }
                    override fun onPlayerError(error: PlaybackException) { failure = error; done.countDown() }
                    private var seekPending = seekWhenReady

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (seekPending && playbackState == Player.STATE_READY) {
                            seekPending = false
                            player.seekTo(startMs)
                            player.play()
                        }
                        if (playbackState == Player.STATE_ENDED) done.countDown()
                    }
                })
                player.setMediaItems(items, 0, if (seekWhenReady) 0L else startMs)
                player.prepare()
                if (!seekWhenReady) player.play()
            }
            assertTrue("播放未结束", done.await(25, TimeUnit.SECONDS))
            failure?.let { throw it }
            if (clips.size > 1) assertEquals("同源分轨不应重开音轨", 1, opened)
            checkSelected?.invoke(requireNotNull(selected))
            if (expectedDurationMs != null) {
                var durationMs = C.TIME_UNSET
                instrumentation.runOnMainSync { durationMs = player.duration }
                assertEquals(expectedDurationMs, durationMs)
            }
            items.forEachIndexed { index, item ->
                val result = requireNotNull(TrackRegistry.resolved(item.mediaId, item.localConfiguration?.uri))
                assertEquals(files[index].name, codecs[index], result.decodedSource?.codecLabel)
            }
            return totalBytes
        } finally {
            instrumentation.runOnMainSync { player.release() }
            TrackRegistry.forget(items.map { it.mediaId })
        }
    }
}
