package com.leyu.melora.playback.sdk

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.util.Log
import com.leyu.melora.playback.lx.LxInspector
import com.leyu.melora.playback.lx.LxScriptEngine
import com.leyu.melora.playback.lx.LxScriptRequestException
import com.leyu.melora.playback.lx.LxScriptStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 只执行无网络的通用脚本，验证真实QuickJS桥接；不加载用户源/设置/播放队列。 */
@RunWith(AndroidJUnit4::class)
class ScriptRuntimeContractTest {
    @Test fun standardLxUtilitiesUseTheQuickJsHostBridge() {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            engine.load("""
                const { buffer, crypto, md5 } = lx.utils;
                lx.on('request', ({info}) => {
                  const bytes = buffer.from(info.text, 'utf8');
                  return {
                    hash: crypto.md5(info.text), legacyHash: md5(info.text),
                    text: buffer.bufToString(bytes), hex: buffer.bufToString(bytes, 'hex'),
                    base64: buffer.bufToString(bytes, 'base64')
                  };
                });
            """.trimIndent(), "standard-utils.js")
            val result = engine.request("kw", "musicUrl", JSONObject().put("text", "乐屿🎵"), 2_000) as JSONObject
            assertEquals("9b1911b2b940e48b6129c6ff0d5a049c", result.getString("hash"))
            assertEquals(result.getString("hash"), result.getString("legacyHash"))
            assertEquals("乐屿🎵", result.getString("text"))
            assertEquals("e4b990e5b1bff09f8eb5", result.getString("hex"))
            assertEquals("5LmQ5bG/8J+OtQ==", result.getString("base64"))
        }
    }

    @Test(timeout = 5_000)
    fun httpTextAndRawBytesSurviveTheQuickJsHostBridge() {
        val value = "乐屿🎵\u0000歌词"
        val bytes = value.encodeToByteArray()
        DelayedHttpServer(0, responseBody = bytes).use { server ->
            LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                engine.load("""
                    lx.on('request', async ({info}) => {
                      const response = await lx.request(info.url, {responseType:'text'});
                      return { body: response.body, raw: response.raw.toString('base64'),
                        type: response.headers['content-type'] };
                    });
                """.trimIndent(), "text-http.js")
                val result = engine.request("kw", "musicUrl", JSONObject().put("url", server.url), 2_000) as JSONObject
                assertEquals(value, result.getString("body"))
                assertEquals(java.util.Base64.getEncoder().encodeToString(bytes), result.getString("raw"))
                assertEquals("text/plain", result.getString("type"))
            }
        }
    }

    @Test fun requestErrorCodesSurviveSyncAndAsyncQuickJsFailures() {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            engine.load("""
                lx.on('request', ({info}) => {
                  const error = new Error('single song unavailable');
                  if (info.code) error.code = info.code;
                  if (info.async) return Promise.reject(error);
                  throw error;
                });
            """.trimIndent(), "error-code.js")
            for (async in listOf(false, true)) {
                for (code in listOf("MUSIC_UNAVAILABLE", "UNKNOWN", "")) {
                    val error = runCatching {
                        engine.request("kw", "musicUrl", JSONObject().put("async", async).put("code", code), 2_000)
                    }.exceptionOrNull()
                    assertTrue("error must keep its structured script failure", error is LxScriptRequestException)
                    val failure = error as LxScriptRequestException
                    assertEquals("single song unavailable", failure.message)
                    assertEquals(code.takeIf(String::isNotBlank), failure.code)
                    assertEquals(code == "MUSIC_UNAVAILABLE", failure.isMediaUnavailable)
                }
            }
        }
    }

    @Test fun structuredResultKeepsActualQualityAndMatchedMetadataThroughQuickJs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LxScriptEngine(context).use { engine ->
            engine.load("""
                lx.send(lx.EVENT_NAMES.inited, {status: true, sources: {
                  wy: {name: 'fixture', type: 'music', actions: ['musicUrl'], qualitys: ['flac24bit']}
                }});
                lx.on(lx.EVENT_NAMES.request, ({info}) => Promise.resolve({
                  url: 'https://example.test/audio.flac', type: 'flac', source: 'kw', resourceId: 'file-one',
                  musicInfo: {...info.musicInfo, source: 'kw', songmid: 'matched'}
                }));
            """.trimIndent(), "fixture.js")
            assertNotNull(engine.inited()?.optJSONObject("sources")?.optJSONObject("wy"))
            val song = OnlineSong(JSONObject().put("source", "wy").put("songmid", "original")
                .put("name", "Test Song").put("singer", "Test Artist").put("albumName", "Test Album").put("interval", "03:00"))
            val result = engine.request("wy", "musicUrl", JSONObject().put("type", "flac24bit").put("musicInfo", song.raw), 2000)
            val resolved = requireNotNull(SourceResolver.scriptResolution(song, LxScriptPool.ScriptResult("flac24bit", "fixture.js", requireNotNull(result))))
            assertEquals("flac", resolved.quality)
            assertEquals("kw_matched", resolved.song.uid)
            assertTrue(resolved.switched)
            assertTrue(resolved.resourceId.startsWith("lx:fixture.js:"))
        }
    }

    @Test fun ordinaryUrlOnlySourcesRemainCompatible() {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            engine.load("""
                lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{}});
                lx.on(lx.EVENT_NAMES.request, () => Promise.resolve('https://example.test/audio.mp3'));
            """.trimIndent(), "plain.js")
            assertEquals("https://example.test/audio.mp3", engine.request("kw", "musicUrl", JSONObject(), 2000))
        }
    }

    @Test(timeout = 5_000)
    fun successfulRequestsRetireTimersButKeepInitializationTimers() = assertRequestTimersRetired("success")

    @Test(timeout = 5_000)
    fun failedRequestsRetireTimersButKeepInitializationTimers() = assertRequestTimersRetired("failure")

    @Test(timeout = 5_000)
    fun timedOutRequestsRetireTimersButKeepInitializationTimers() = assertRequestTimersRetired("timeout")

    @Test(timeout = 6_000)
    fun cancelledRequestsRetireTimersBeforeTheSameRuntimeIsReused() = runBlocking {
        DelayedHttpServer(0, holdResponseUntilReleased = true).use { server ->
            LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                engine.load(timerScopeScript(), "timer-scope-cancel.js")
                val call = launch(Dispatchers.IO) {
                    engine.withCancellation { token ->
                        engine.request(token, "kw", "musicUrl", JSONObject().put("mode", "blocked").put("url", server.url), 5_000)
                    }
                }
                // 服务器握手在 JS 已创建全部定时器之后，避免靠固定 sleep 猜测进入状态。
                assertTrue("request did not enter host HTTP", server.awaitRequest())
                call.cancel()
                withTimeout(3_000) { call.join() }
                assertTrue(call.isCancelled)
                assertRetiredTimersAndLiveInitialization(engine)
            }
        }
    }

    @Test(timeout = 6_000)
    fun sdkSuccessAndTimeoutRetireTheSameRequestScopedTimers() = runBlocking {
        for (mode in listOf("success", "timeout")) {
            LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                engine.load(timerScopeScript(), "timer-scope-sdk.js")
                val result = runCatching { engine.sdkCall(mode, "kw", JSONObject(), 150) }
                if (mode == "success") assertEquals("success", result.getOrThrow().getString("mode"))
                else assertEquals("目录请求超时", result.exceptionOrNull()?.message)
                val next = engine.sdkCall("advance", "kw", JSONObject().put("now", 300), 1_000)
                assertEquals(0, next.getInt("leaked"))
                assertEquals(1, next.getInt("initializationTicks"))
            }
        }
    }

    @Test(timeout = 6_000)
    fun cancelledSdkCallsRetireTimersBeforeRuntimeReuse() = runBlocking {
        DelayedHttpServer(0, holdResponseUntilReleased = true).use { server ->
            LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                engine.load(timerScopeScript(), "timer-scope-sdk-cancel.js")
                val call = launch(Dispatchers.IO) {
                    engine.sdkCall("blocked", "kw", JSONObject().put("url", server.url), 5_000)
                }
                assertTrue("SDK did not enter host HTTP", server.awaitRequest())
                call.cancel()
                withTimeout(3_000) { call.join() }
                val next = engine.sdkCall("advance", "kw", JSONObject().put("now", 300), 1_000)
                assertEquals(0, next.getInt("leaked"))
                assertEquals(1, next.getInt("initializationTicks"))
            }
        }
    }

    private fun assertRequestTimersRetired(mode: String) {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            engine.load(timerScopeScript(), "timer-scope-$mode.js")
            val result = runCatching { engine.request("kw", "musicUrl", JSONObject().put("mode", mode), 150) }
            when (mode) {
                "success" -> assertEquals("done", result.getOrThrow())
                "failure" -> assertTrue(result.exceptionOrNull()?.message?.contains("fixture failure") == true)
                "timeout" -> assertEquals("脚本解析超时", result.exceptionOrNull()?.message)
            }
            assertRetiredTimersAndLiveInitialization(engine)
        }
    }

    private fun assertRetiredTimersAndLiveInitialization(engine: LxScriptEngine) {
        fun advance(now: Int) = JSONObject(engine.request(
            "kw", "musicUrl", JSONObject().put("mode", "advance").put("now", now), 1_000,
        ).toString())
        val next = advance(300)
        assertEquals(0, next.getInt("leaked"))
        assertEquals(1, next.getInt("initializationTicks"))
        val later = advance(600)
        assertEquals(0, later.getInt("leaked"))
        assertEquals(2, later.getInt("initializationTicks"))
        assertEquals(1, later.getInt("initializationNested"))
    }

    private fun timerScopeScript() = """
        let clock = 0;
        Date.now = () => clock;
        let leaked = 0;
        let initializationTicks = 0;
        let initializationNested = 0;
        setInterval(() => {
          initializationTicks++;
          Promise.resolve().then(() => setTimeout(() => initializationNested++, 20));
        }, 50);
        function summary() { return {leaked, initializationTicks, initializationNested}; }
        function scheduleRequestTimers() {
          setTimeout(() => leaked++, 200);
          setInterval(() => leaked++, 200);
          setTimeout(() => setTimeout(() => leaked++, 200), 0);
        }
        lx.on('request', ({info}) => {
          if (info.mode === 'advance') {
            clock = info.now;
            return new Promise(resolve => setTimeout(() => resolve(JSON.stringify(summary())), 0));
          }
          scheduleRequestTimers();
          if (info.mode === 'failure') throw new Error('fixture failure');
          if (info.mode === 'timeout') return new Promise(() => {});
          if (info.mode === 'blocked') return lx.request(info.url, {timeout:5000});
          return 'done';
        });
        let sdkResult = '';
        globalThis.__meloraInvoke = (payloadJson) => {
          const {action, params} = JSON.parse(payloadJson);
          sdkResult = '';
          if (action === 'advance') {
            clock = params.now;
            setTimeout(() => { sdkResult = JSON.stringify({ok:true, data:summary()}); }, 0);
            return;
          }
          scheduleRequestTimers();
          if (action === 'timeout') return;
          if (action === 'blocked') {
            lx.request(params.url, {timeout:5000}).then(() => {
              sdkResult = JSON.stringify({ok:true, data:{mode:action}});
            });
            return;
          }
          sdkResult = JSON.stringify({ok:true, data:{mode:action}});
        };
        globalThis.__meloraTake = () => sdkResult;
    """.trimIndent()

    @Test(timeout = 10_000)
    fun cancellingSynchronousRequestKeepsQuickJsRuntimeUsable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LxScriptEngine(context).use { engine ->
            engine.load("""
                lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{
                  kw: {name:'fixture', type:'music', actions:['musicUrl'], qualitys:['320k']}
                }});
                lx.on(lx.EVENT_NAMES.request, ({info}) => {
                  if (info.busy) {
                    globalThis.__lxInited.busyStarted = true;
                    const deadline = Date.now() + 2000;
                    while (Date.now() < deadline) {}
                  }
                  return Promise.resolve(info.busy
                    ? 'https://example.test/after-busy-loop.mp3'
                    : 'https://example.test/follow-up.mp3');
                });
            """.trimIndent(), "cancel-runtime.js")

            val requestEntered = CompletableDeferred<Unit>()
            val busyRequest = launch(Dispatchers.IO) {
                engine.withCancellation { token ->
                    requestEntered.complete(Unit)
                    engine.request(
                        token,
                        "kw",
                        "musicUrl",
                        JSONObject().put("busy", true),
                        timeoutMs = 5_000,
                    )
                }
            }

            requestEntered.await()
            delay(100)
            val cancelStartedAt = System.nanoTime()
            busyRequest.cancel()
            withTimeout(5_000) { busyRequest.join() }
            val cancelWaitMs = (System.nanoTime() - cancelStartedAt) / 1_000_000L
            Log.i(TAG, "native cancellation elapsed=${cancelWaitMs}ms; red baseline=1897ms; JS loop=2000ms")

            // 即使后续断言失败，也先验证同一个 runtime 能否继续处理请求。
            val followUpResult = engine.request(
                "kw",
                "musicUrl",
                JSONObject().put("busy", false),
                timeoutMs = 2_000,
            )
            assertEquals(
                "https://example.test/follow-up.mp3",
                followUpResult,
            )
            // 读回脚本状态，确认取消确实发生在同步忙循环执行期间，而非仅取消了排队请求。
            assertTrue(engine.inited()?.optBoolean("busyStarted") == true)
            assertTrue(
                "cancel waited ${cancelWaitMs}ms for the finite 2s JS loop",
                cancelWaitMs < 1_500,
            )
        }
    }

    @Test(timeout = 5_000)
    fun initializationTimeoutInterruptsTopLevelJavaScriptAndRuntimeRecovers() = runBlocking {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            val startedAt = System.nanoTime()
            val initialized = engine.initialize(
                """
                const stopAt = Date.now() + 1200;
                while (Date.now() < stopAt) {}
                lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{}});
                """.trimIndent(),
                "init-timeout.js",
                timeoutMs = 200,
            )
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            Log.i(TAG, "native initialize timeout elapsed=${elapsedMs}ms; budget=200ms; finite JS loop=1200ms")
            assertNull(initialized)
            assertTrue("initialization timeout took ${elapsedMs}ms", elapsedMs < 900)

            engine.load("lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{}});", "after-init-timeout.js")
            assertNotNull(engine.inited())
        }
    }

    @Test(timeout = 5_000)
    fun validityTestPreservesProtocolPassForScriptsWithoutOnlinePlayback() = runBlocking {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(targetContext.cacheDir.toPath(), "lx-validity-").toFile()
        val context = object : ContextWrapper(targetContext) {
            override fun getFilesDir() = root
        }
        val scriptDirectory = File(root, LxScriptStore.DIRECTORY)
        try {
            val store = LxScriptStore(context)
            check(scriptDirectory.mkdirs())
            scriptDirectory.resolve("fixture.js").writeText("""
                lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{
                  kw:{actions:['lyric']}, local:{actions:['musicUrl']}
                }});
                lx.on(lx.EVENT_NAMES.request, () => Promise.resolve('fixture'));
            """.trimIndent())
            val report = LxInspector.testValidity(context, store, store.list().single()).single()

            assertEquals(setOf("kw", "local"), report.declaredPlatforms.toSet())
            assertTrue(report.platforms.isEmpty())
        } finally {
            LxScriptStore.invalidateDirectoryRevisions(scriptDirectory)
            root.deleteRecursively()
        }
    }

    @Test(timeout = 5_000)
    fun inspectSourceHandlerCheckSharesBudgetAndRuntimeRecovers() = runBlocking {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            val busySource = """
                lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{
                  kw:{name:'fixture', type:'music', actions:['musicUrl']}
                }});
                lx.on(lx.EVENT_NAMES.request, () => Promise.resolve('https://example.test/audio.mp3'));
                globalThis.__lxHasRequestHandler = () => {
                  const stopAt = Date.now() + 1200;
                  while (Date.now() < stopAt) {}
                  return true;
                };
            """.trimIndent()

            val startedAt = System.nanoTime()
            val failure = runCatching {
                engine.inspectSource(busySource, "inspect-handler-timeout.js", timeoutMs = 200)
            }.exceptionOrNull()
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            Log.i(TAG, "native inspect timeout elapsed=${elapsedMs}ms; budget=200ms; finite JS loop=1200ms")
            assertTrue("expected inspect timeout, got $failure", failure is IllegalStateException)
            assertEquals("脚本检查超时", failure?.message)
            assertTrue("inspect timeout took ${elapsedMs}ms", elapsedMs < 900)

            val sources = engine.inspectSource(
                """
                    lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{
                      kw:{name:'fixture', type:'music', actions:['musicUrl']}
                    }});
                    lx.on(lx.EVENT_NAMES.request, () => Promise.resolve('https://example.test/audio.mp3'));
                    globalThis.__lxHasRequestHandler = () => true;
                """.trimIndent(),
                "inspect-after-timeout.js",
                timeoutMs = 1_000,
            )
            assertTrue(sources.has("kw"))
        }
    }

    @Test(timeout = 5_000)
    fun initedSerializationTimeoutInterruptsCustomToJsonAndRuntimeRecovers() {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            engine.load("""
                globalThis.__lxInited = {
                  status: true,
                  sources: {},
                  toJSON() {
                    const stopAt = Date.now() + 1200;
                    while (Date.now() < stopAt) {}
                    return {status:true, sources:{}};
                  }
                };
            """.trimIndent(), "inited-to-json-timeout.js")

            val startedAt = System.nanoTime()
            val failure = runCatching { engine.inited(timeoutMs = 200) }.exceptionOrNull()
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            Log.i(TAG, "native inited serialization timeout elapsed=${elapsedMs}ms; budget=200ms; finite JS loop=1200ms")
            assertTrue("expected inited serialization timeout, got $failure", failure is IllegalStateException)
            assertEquals("脚本状态读取超时", failure?.message)
            assertTrue("inited serialization timeout took ${elapsedMs}ms", elapsedMs < 900)

            engine.load(
                "globalThis.__lxInited.toJSON = () => ({status:true, sources:{}});",
                "inited-after-timeout.js",
            )
            assertTrue(engine.inited(timeoutMs = 1_000)?.optBoolean("status") == true)
        }
    }

    @Test(timeout = 5_000)
    fun synchronousRequestTimeoutInterruptsAndKeepsRuntimeUsable() {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            engine.load("""
                lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{}});
                lx.on(lx.EVENT_NAMES.request, ({info}) => {
                  if (info.busy) {
                    globalThis.__lxInited.timeoutStarted = true;
                    const stopAt = Date.now() + 1200;
                    while (Date.now() < stopAt) {}
                  }
                  return Promise.resolve('https://example.test/after-timeout.mp3');
                });
            """.trimIndent(), "request-timeout.js")

            val startedAt = System.nanoTime()
            val failure = runCatching {
                engine.request("kw", "musicUrl", JSONObject().put("busy", true), timeoutMs = 200)
            }.exceptionOrNull()
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            Log.i(TAG, "native request timeout elapsed=${elapsedMs}ms; budget=200ms; finite JS loop=1200ms")
            assertTrue("expected request timeout, got $failure", failure is IllegalStateException)
            assertEquals("脚本解析超时", failure?.message)
            assertTrue("request timeout took ${elapsedMs}ms", elapsedMs < 900)

            assertEquals(
                "https://example.test/after-timeout.mp3",
                engine.request("kw", "musicUrl", JSONObject().put("busy", false), timeoutMs = 1_000),
            )
            assertTrue(engine.inited()?.optBoolean("timeoutStarted") == true)
        }
    }

    @Test(timeout = 5_000)
    fun pendingPromiseTimeoutInterruptsFiniteBusyJobAndKeepsRuntimeUsable() {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            engine.load("""
                lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{}});
                lx.on(lx.EVENT_NAMES.request, ({info}) => Promise.resolve().then(() => {
                  if (info.busy) {
                    globalThis.__lxInited.pendingStarted = true;
                    const stopAt = Date.now() + 1200;
                    while (Date.now() < stopAt) {}
                  }
                  return 'https://example.test/after-pending-timeout.mp3';
                }));
            """.trimIndent(), "pending-timeout.js")

            val startedAt = System.nanoTime()
            val failure = runCatching {
                engine.request("kw", "musicUrl", JSONObject().put("busy", true), timeoutMs = 200)
            }.exceptionOrNull()
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            Log.i(TAG, "native Promise.then timeout elapsed=${elapsedMs}ms; budget=200ms; finite JS loop=1200ms")
            assertTrue("expected Promise.then timeout, got $failure", failure is IllegalStateException)
            assertEquals("脚本解析超时", failure?.message)
            assertTrue("Promise.then timeout took ${elapsedMs}ms", elapsedMs < 900)

            assertEquals(
                "https://example.test/after-pending-timeout.mp3",
                engine.request("kw", "musicUrl", JSONObject().put("busy", false), timeoutMs = 1_000),
            )
            assertTrue(engine.inited()?.optBoolean("pendingStarted") == true)
        }
    }

    @Test(timeout = 5_000)
    fun sdkTimeoutInterruptsSynchronousJavaScriptAndKeepsRuntimeUsable() = runBlocking {
        LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
            engine.load("""
                globalThis.__meloraInvoke = (payloadJson) => {
                  const payload = JSON.parse(payloadJson);
                  if (payload.action === 'busy') {
                    globalThis.sdkBusyStarted = true;
                    const stopAt = Date.now() + 1200;
                    while (Date.now() < stopAt) {}
                  }
                  globalThis.sdkResult = JSON.stringify({ok:true, data:{action:payload.action}});
                };
                globalThis.__meloraTake = () => globalThis.sdkResult || '';
            """.trimIndent(), "sdk-timeout.js")

            val startedAt = System.nanoTime()
            val failure = runCatching {
                engine.sdkCall("busy", "kw", JSONObject(), timeoutMs = 200)
            }.exceptionOrNull()
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            Log.i(TAG, "native SDK timeout elapsed=${elapsedMs}ms; budget=200ms; finite JS loop=1200ms")
            assertTrue("expected SDK timeout, got $failure", failure is IllegalStateException)
            assertEquals("目录请求超时", failure?.message)
            assertTrue("SDK timeout took ${elapsedMs}ms", elapsedMs < 900)

            assertEquals("ok", engine.sdkCall("ok", "kw", JSONObject(), timeoutMs = 1_000).getString("action"))
        }
    }


    @Test(timeout = 6_000)
    fun hostHttpDeadlineCrossesQuickJsEventThread() {
        DelayedHttpServer(responseDelayMs = 1_500).use { server ->
            LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                loadLoopbackRequestScript(engine)
                val startedAt = System.nanoTime()
                val failure = runCatching {
                    engine.request(
                        "kw",
                        "musicUrl",
                        JSONObject().put("loopback", true).put("url", server.url),
                        timeoutMs = 300,
                    )
                }.exceptionOrNull()
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                assertTrue("loopback request did not reach server", server.awaitRequest())
                Log.i(TAG, "loopback host HTTP deadline elapsed=${elapsedMs}ms; budget=300ms; response delay=1500ms")
                assertTrue("expected bounded host HTTP failure, got $failure", failure is IllegalStateException)
                assertTrue("host HTTP ignored runtime deadline (${elapsedMs}ms)", elapsedMs < 1_000)
                assertEquals(
                    "https://example.test/follow-up.mp3",
                    engine.request("kw", "musicUrl", JSONObject(), timeoutMs = 1_000),
                )
            }
        }
    }

    @Test(timeout = 6_000)
    fun startupRequestSettlesEvenIfCapabilityIsAnnouncedBeforeItsResult() = runBlocking {
        for (initialize in listOf(false, true)) {
            DelayedHttpServer(responseDelayMs = 100).use { server ->
                LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                    val code = startupRequestScript(server.url)
                    val state = if (initialize) {
                        engine.initialize(code, "startup-http.js", timeoutMs = 1_500)
                    } else {
                        engine.load(code, "startup-http.js", timeoutMs = 1_500)
                        engine.inited()
                    }
                    assertTrue(state?.optBoolean("status") == true)
                    assertTrue(server.awaitRequest())
                    assertEquals("delayed", engine.request("kw", "musicUrl", JSONObject(), timeoutMs = 500))
                }
            }
        }
    }

    @Test(timeout = 5_000)
    fun startupHttpTimeoutRejectsThePromiseAndKeepsTheAnnouncedCapability() = runBlocking {
        DelayedHttpServer(0, holdResponseUntilReleased = true).use { server ->
            LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                val state = engine.initialize(startupRequestScript(server.url), "startup-http-timeout.js", timeoutMs = 800)
                assertTrue(state?.optBoolean("status") == true)
                assertTrue(server.awaitRequest())
                assertFalse(server.responseWasWritten())
                assertEquals("fallback", engine.request("kw", "musicUrl", JSONObject(), timeoutMs = 500))
            }
        }
    }

    @Test(timeout = 6_000)
    fun callbackHttpCanWinWhileAnEarlierPromiseRequestIsStillWaiting() {
        DelayedHttpServer(0, holdResponseUntilReleased = true).use { slow ->
            DelayedHttpServer(0, beforeResponse = { check(slow.awaitRequest()) }).use { fast ->
                LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                    engine.load("""
                        let slowCallbacks = 0;
                        lx.on(lx.EVENT_NAMES.request, ({info}) => {
                          if (!info.slow) return slowCallbacks;
                          const slow = lx.request(info.slow).then(
                            reply => { slowCallbacks++; return 'slow:' + reply.body; },
                            error => { slowCallbacks++; throw error; }
                          );
                          const fast = new Promise((resolve, reject) => {
                            lx.request(info.fast, {responseType:'text'}, (error, reply, body) => {
                              if (error) reject(error);
                              else resolve(reply.statusCode + ':' + body);
                            });
                          });
                          return Promise.race([slow, fast]);
                        });
                    """.trimIndent(), "concurrent-http.js")
                    val params = JSONObject().put("slow", slow.url).put("fast", fast.url)
                    assertEquals("200:delayed", engine.request("kw", "musicUrl", params, timeoutMs = 2_500))
                    assertTrue(slow.awaitRequest())
                    assertFalse(slow.responseWasWritten())
                    assertEquals(0, engine.request("kw", "musicUrl", JSONObject(), timeoutMs = 1_000))
                }
            }
        }
    }

    @Test(timeout = 6_000)
    fun cancellationCancelsHostHttpAcrossQuickJsEventThread() = runBlocking {
        DelayedHttpServer(responseDelayMs = 1_500).use { server ->
            LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                loadLoopbackRequestScript(engine)
                val requestEntered = CompletableDeferred<Unit>()
                val requestJob = launch(Dispatchers.IO) {
                    engine.withCancellation { token ->
                        requestEntered.complete(Unit)
                        engine.request(
                            token,
                            "kw",
                            "musicUrl",
                            JSONObject().put("loopback", true).put("url", server.url),
                            timeoutMs = 5_000,
                        )
                    }
                }
                requestEntered.await()
                assertTrue("loopback request did not reach server", server.awaitRequest())

                val cancelStartedAt = System.nanoTime()
                requestJob.cancel()
                withTimeout(3_000) { requestJob.join() }
                val cancelElapsedMs = (System.nanoTime() - cancelStartedAt) / 1_000_000L
                Log.i(TAG, "loopback host HTTP cancellation elapsed=${cancelElapsedMs}ms; response delay=1500ms")
                assertTrue("host HTTP call was not cancelled promptly (${cancelElapsedMs}ms)", cancelElapsedMs < 1_000)
                assertEquals(
                    "https://example.test/follow-up.mp3",
                    engine.request("kw", "musicUrl", JSONObject(), timeoutMs = 1_000),
                )
            }
        }
    }

    @Test(timeout = 6_000)
    fun cancellingSdkCallClosesPendingHostHttpAndKeepsQuickJsReusable() = runBlocking {
        DelayedHttpServer(responseDelayMs = 0, holdResponseUntilReleased = true).use { server ->
            LxScriptEngine(InstrumentationRegistry.getInstrumentation().targetContext).use { engine ->
                engine.load(loopbackSdkCode(server.url), "sdk-loopback.js")
                val call = launch(Dispatchers.IO) {
                    engine.sdkCall("blocked", "kw", JSONObject(), timeoutMs = 5_000)
                }
                assertTrue("SDK HTTP request did not reach server", server.awaitRequest())
                assertFalse("server response was released before cancellation", server.responseWasWritten())

                val cancelStartedAt = System.nanoTime()
                call.cancel()
                withTimeout(3_000) { call.join() }
                val cancelElapsedMs = (System.nanoTime() - cancelStartedAt) / 1_000_000L
                assertTrue("SDK HTTP cancellation waited ${cancelElapsedMs}ms", cancelElapsedMs < 1_000)
                assertFalse("server sent its held response", server.responseWasWritten())
                assertEquals("next", engine.sdkCall("next", "kw", JSONObject(), 1_000).getString("action"))
            }
        }
    }

    @Test(timeout = 10_000)
    fun cancellingMusicSdkTaskKeepsSameWorkerSlotAvailableBeforeHttpResponse() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        DelayedHttpServer(responseDelayMs = 0, holdResponseUntilReleased = true).use { server ->
            val singleton = MusicSdkEngine
            val slotsField = field(singleton, "slots")
            val loadBalancerField = field(singleton, "loadBalancer")
            val sdkCodeField = field(singleton, "sdkCode")
            val appContextField = field(singleton, "appContext")
            // API 37 禁止反射替换 static final；保持池与调度器身份，只替换可变列表中的测试 slot。
            @Suppress("UNCHECKED_CAST")
            val slots = slotsField.get(singleton) as MutableList<Any>
            val originalSlots = slots.toList()
            val loadBalancer = loadBalancerField.get(singleton) as SlotLoadBalancer
            val originalSdkCode = sdkCodeField.get(singleton)
            val originalAppContext = appContextField.get(singleton)
            assertTrue("fixture requires an idle SDK pool", loadBalancer.snapshot().all { it == 0 })
            val constructor = originalSlots.first().javaClass
                .getDeclaredConstructor(Int::class.javaPrimitiveType!!).apply { isAccessible = true }
            val injectedSlots = slots.indices.map { constructor.newInstance(it) }
            val heldSlots = mutableListOf<Int>()
            var cancelledCall: Job? = null
            try {
                slots.indices.forEach { slots[it] = injectedSlots[it] }
                // 占住其余槽位，使取消前后都经同一个真实 worker，不能由换槽位掩盖取消失效。
                repeat(slots.size) { heldSlots += loadBalancer.reserve() }
                loadBalancer.release(0)
                heldSlots.remove(0)
                sdkCodeField.set(singleton, loopbackSdkCode(server.url))
                appContextField.set(singleton, context.applicationContext)

                cancelledCall = launch(Dispatchers.IO) {
                    MusicSdkEngine.call(context, "blocked", "kw", timeoutMs = 5_000)
                }
                assertTrue("SDK worker HTTP request did not reach server", server.awaitRequest())
                assertFalse("server response was released before worker cancellation", server.responseWasWritten())
                cancelledCall.cancel()
                withTimeout(3_000) { cancelledCall.join() }

                assertFalse("server sent its held response", server.responseWasWritten())
                assertEquals(
                    "next",
                    withTimeout(3_000) { MusicSdkEngine.call(context, "next", "kw", timeoutMs = 1_000) }
                        .getString("action"),
                )
            } finally {
                withContext(NonCancellable) {
                    try {
                        cancelledCall?.cancelAndJoin()
                    } finally {
                        try {
                            closeInjectedSlots(injectedSlots)
                        } finally {
                            heldSlots.forEach(loadBalancer::release)
                            slots.indices.forEach { slots[it] = originalSlots[it] }
                            sdkCodeField.set(singleton, originalSdkCode)
                            appContextField.set(singleton, originalAppContext)
                        }
                    }
                }
            }
        }
    }

    private fun loopbackSdkCode(url: String) = """
        globalThis.sdkResult = '';
        let generation = 0;
        globalThis.__meloraInvoke = (payloadJson) => {
          const callGeneration = ++generation;
          const {action} = JSON.parse(payloadJson);
          globalThis.sdkResult = '';
          if (action === 'blocked') {
            lx.request(${JSONObject.quote(url)}, {timeout:5000, responseType:'text'}).then(
              ({body}) => { if (callGeneration === generation) globalThis.sdkResult = JSON.stringify({ok:true, data:{body}}); },
              error => { if (callGeneration === generation) globalThis.sdkResult = JSON.stringify({ok:false, error:String(error)}); }
            );
          } else {
            globalThis.sdkResult = JSON.stringify({ok:true, data:{action}});
          }
        };
        globalThis.__meloraTake = () => globalThis.sdkResult;
    """.trimIndent()

    private fun field(target: Any, name: String) =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }

    private suspend fun closeInjectedSlots(slots: List<Any>) {
        slots.forEach { slot ->
            (field(slot, "worker").get(slot) as? Job)?.cancelAndJoin()
            (field(slot, "high").get(slot) as Channel<*>).cancel()
            (field(slot, "low").get(slot) as Channel<*>).cancel()
            (field(slot, "engine").get(slot) as? LxScriptEngine)?.close()
            (field(slot, "dispatcher").get(slot) as Closeable).close()
        }
    }

    private fun loadLoopbackRequestScript(engine: LxScriptEngine) {
        // HTTP callback executes on QuickJS's event thread while its call context is established on IO.
        val script = """
            lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{}});
            lx.on(lx.EVENT_NAMES.request, ({info}) => info.loopback
              ? lx.request(info.url, {timeout:5000, responseType:'text'}).then((response) => response.body)
              : Promise.resolve('https://example.test/follow-up.mp3'));
        """.trimIndent()
        engine.load(script, "loopback-http.js")
    }

    private fun startupRequestScript(url: String) = """
        const startup = lx.request(${JSONObject.quote(url)}, {timeout:5000, responseType:'text'});
        lx.send(lx.EVENT_NAMES.inited, {status:true, sources:{kw:{actions:['musicUrl']}}});
        lx.on(lx.EVENT_NAMES.request, () => startup.then(response => response.body, () => 'fallback'));
    """.trimIndent()

    private class DelayedHttpServer(
        private val responseDelayMs: Long,
        private val holdResponseUntilReleased: Boolean = false,
        private val responseBody: ByteArray = "delayed".encodeToByteArray(),
        private val beforeResponse: () -> Unit = {},
    ) : Closeable {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        private val requestReceived = CountDownLatch(1)
        private val responseGate = CountDownLatch(1)
        @Volatile private var responseWritten = false
        @Volatile private var client: Socket? = null
        val url = "http://127.0.0.1:${server.localPort}/delayed"
        private val worker = thread(name = "lx-loopback-http", isDaemon = true) {
            try {
                server.accept().use { socket ->
                    client = socket
                    socket.soTimeout = 3_000
                    val reader = socket.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                    while (!reader.readLine().isNullOrEmpty()) { /* Drain request headers. */ }
                    requestReceived.countDown()
                    if (holdResponseUntilReleased) responseGate.await()
                    else Thread.sleep(responseDelayMs)
                    beforeResponse()
                    val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n" +
                        "Content-Length: ${responseBody.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply {
                        write(headers.toByteArray(StandardCharsets.US_ASCII))
                        write(responseBody)
                        flush()
                    }
                    responseWritten = true
                }
            } catch (_: Exception) {
                // Client-side timeout/cancel closes the socket before this finite delayed write.
            } finally {
                client = null
            }
        }

        fun awaitRequest(): Boolean = requestReceived.await(2, TimeUnit.SECONDS)
        fun responseWasWritten(): Boolean = responseWritten

        override fun close() {
            val _ = runCatching { server.close() }
            val _ = runCatching { client?.close() }
            responseGate.countDown()
            worker.interrupt()
            worker.join(1_000)
        }
    }

    private companion object {
        const val TAG = "ScriptRuntimeContractTest"
    }
}
