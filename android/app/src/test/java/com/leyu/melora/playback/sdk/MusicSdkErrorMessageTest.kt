package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.MeloraSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicSdkErrorMessageTest {
    @Test fun catalogMessagesRecognizeNetworkFailuresInSdkAndNativeErrors() {
        val offline = "网络连接失败，请检查网络后重试"
        assertEquals(offline, IllegalStateException("目录异常", java.net.UnknownHostException("fixture.invalid")).catalogMessage("失败"))
        assertEquals(offline, IllegalStateException("Error: Unable to resolve host fixture.invalid").catalogMessage("失败"))
        assertEquals("请求超时，请稍后重试", java.net.SocketTimeoutException().catalogMessage("失败"))
        assertEquals("暂时无法连接平台，请稍后重试", java.net.ConnectException().catalogMessage("失败"))
    }

    @Test fun catalogMessagesKeepBusinessReasonsAndSuppressTechnicalDetails() {
        val fallback = "歌单同步失败"
        assertEquals(fallback, IllegalStateException("HTTP 503 https://fixture.invalid/?q=test").catalogMessage(fallback))
        assertEquals(fallback, IllegalStateException("服务异常 https://fixture.invalid/").catalogMessage(fallback))
        assertEquals(fallback, IllegalStateException("读取失败 /data/user/0/app/files").catalogMessage(fallback))
        assertEquals(fallback, IllegalStateException().catalogMessage(fallback))
        for (failure in listOf(KwBookUnavailableException(true), KwBookUnavailableException(false), IllegalStateException("目录请求超时"))) {
            assertEquals(failure.message, failure.catalogMessage(fallback))
        }
    }

    @Test
    fun `retry exhaustion is converted to a platform-specific message`() {
        val original = MeloraSettings.sourceAliasEnabled.value
        try {
            for (aliases in listOf(false, true)) {
                MeloraSettings.sourceAliasEnabled.value = aliases
                assertEquals(
                    "${if (aliases) "小狗音乐" else "酷狗"}歌单暂时无法加载，请稍后重试",
                    userFacingMusicSdkError("playlistSongs", "kg", IllegalStateException("try max num")),
                )
                assertEquals(
                    "${if (aliases) "咕咕音乐" else "咪咕"}封面暂时无法加载，请稍后重试",
                    userFacingMusicSdkError("pic", "mg", IllegalStateException("link get failed")),
                )
            }
        } finally {
            MeloraSettings.sourceAliasEnabled.value = original
        }
    }

    @Test
    fun `existing business messages remain unchanged`() {
        assertEquals(
            "目录请求超时",
            userFacingMusicSdkError("playlistSongs", "kg", IllegalStateException("目录请求超时")),
        )
    }

    @Test
    fun `missing exception messages use a stable fallback`() {
        assertEquals(
            "在线内容请求失败，请稍后重试",
            userFacingMusicSdkError("search", "kw", IllegalStateException()),
        )
    }
}
