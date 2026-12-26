package com.leyu.melora.ui.my

import android.os.StrictMode
import android.os.strictmode.DiskWriteViolation
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import com.leyu.melora.MeloraApplication
import com.leyu.melora.playback.DownloadCenter
import com.leyu.melora.playback.sdk.CoverAddressCache
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.CoverImageCacheInstrumentedTest.ImageServer
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(DelicateCoilApi::class)
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 28)
class DownloadArtworkBackfillTest {
    @get:Rule val compose = createComposeRule()

    @Test fun openingDownloadsBackfillsMissingCoverWithoutMainThreadDiskWrites() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "download-artwork-io-").toFile()
        val center = DownloadCenter
        val storageField = center.javaClass.getDeclaredField("file").apply { isAccessible = true }
        val readableField = center.javaClass.getDeclaredField("hasReadablePrimary").apply { isAccessible = true }
        val records = center.records as MutableStateFlow<List<DownloadCenter.Record>>
        val previousStorage = storageField.get(center)
        val previousReadable = readableField.getBoolean(center)
        val previousRecords = records.value
        val previousLoader = SingletonImageLoader.get(context)
        val loader = MeloraApplication().newImageLoader(context).newBuilder().diskCache(null).build()
        val visible = mutableStateOf(true)
        val violations = CopyOnWriteArrayList<DiskWriteViolation>()
        var previousThreadPolicy: StrictMode.ThreadPolicy? = null
        var contentSet = false

        try {
            ImageServer().use { server ->
                val artworkUrl = server.url(1)
                val fixture = List(81) { index ->
                    val name = if (index == 0) "缺图下载记录" else "离线下载记录 $index"
                    val song = OnlineSong(JSONObject().put("source", "fixture")
                        .put("songmid", "${directory.name}-$index").put("name", name).put("singer", "测试歌手")
                        .apply { if (index != 0) put("img", artworkUrl) })
                    DownloadCenter.Record(
                        id = song.audioUid, name = name, song = song, status = DownloadCenter.Status.Done,
                        percent = 100, detail = "已完成", fileName = "fixture-$index.flac", updatedAt = 100L - index,
                    )
                }
                val target = fixture.first()
                val file = directory.resolve("downloads.json")
                file.writeText(JSONArray().also { array -> fixture.forEach { array.put(center.recordToJson(it)) } }.toString())
                storageField.set(center, null)
                center.init(directory)
                assertEquals(fixture.size, records.value.size)
                assertNull(records.value.first().img)

                // 预置地址命中，用本机回环返回图片。下载记录本身在打开页面前仍然缺图。
                val addressesField = CoverLoader.javaClass.getDeclaredField("resolved").apply { isAccessible = true }
                val addresses = addressesField.get(CoverLoader) as CoverAddressCache
                addresses.put(target.id, artworkUrl)
                SingletonImageLoader.setUnsafe(loader)
                instrumentation.runOnMainSync {
                    previousThreadPolicy = StrictMode.getThreadPolicy()
                    StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskWrites()
                        .penaltyListener(Executor { it.run() }) { violation ->
                            if (violation is DiskWriteViolation && violation.stackTrace.any {
                                    it.className.startsWith(DownloadCenter::class.java.name)
                                } && violation.stackTrace.any { it.methodName == "writeFileAtomically" }
                            ) violations.add(violation)
                        }.build())
                }
                compose.setContent { if (visible.value) MeloraTheme { DownloadsPage(onBack = {}) } }
                contentSet = true
                compose.onNodeWithText(target.name).assertExists()
                compose.waitUntil(5_000) { records.value.firstOrNull()?.img == artworkUrl }
                compose.waitForIdle()

                val rows = JSONArray(file.readText())
                val primary = rows.getJSONObject(0)
                val backup = JSONArray(File(directory, "downloads.json.bak").readText()).getJSONObject(0)
                assertEquals(fixture.size, rows.length())
                assertEquals(target.id, primary.getString("id"))
                assertEquals(artworkUrl, primary.getJSONObject("song").getString("img"))
                assertFalse(backup.getJSONObject("song").has("img"))
                assertEquals("补图必须在后台写盘", emptyList<DiskWriteViolation>(), violations.toList())
            }
        } finally {
            instrumentation.runOnMainSync {
                previousThreadPolicy?.let(StrictMode::setThreadPolicy)
                visible.value = false
            }
            try {
                if (contentSet) compose.waitForIdle()
            } finally {
                SingletonImageLoader.setUnsafe(previousLoader)
                loader.shutdown()
                storageField.set(center, previousStorage)
                readableField.setBoolean(center, previousReadable)
                records.value = previousRecords
                directory.deleteRecursively()
            }
        }
    }
}
