package com.leyu.melora.playback

import com.leyu.melora.playback.lx.LxHost
import com.leyu.melora.playback.lx.LxSourceDownloader
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OutboundUserAgentTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun downloadsAndLxRequestsUseNonBrandedUserAgents() = runBlocking<Unit> {
        val agents = ConcurrentHashMap<String, String>()
        val body = "const fixture = true;".toByteArray()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            agents[exchange.requestURI.path] = exchange.requestHeaders.getFirst("User-Agent").orEmpty()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            LxSourceDownloader().download("$base/source.js")
            downloadUpdateApk("$base/update.apk", temporary.newFile("update.apk")) { _, _ -> }

            val host = LxHost()
            val scriptAgents = mapOf(
                "/branded" to "Mozilla/5.0 (compatible; mELoRa/0.3)",
                "/custom" to "SourceFixture/1",
            )
            for ((path, agent) in scriptAgents) {
                val request = JSONObject().put("url", base + path)
                    .put("headers", JSONObject().put("uSeR-aGeNt", agent))
                assertEquals(200, JSONObject(host.http(request.toString())).getInt("statusCode"))
            }

            for (path in listOf("/source.js", "/update.apk", "/branded")) {
                assertTrue(
                    "$path should use OkHttp's UA, got ${agents[path]}",
                    agents[path].orEmpty().startsWith("okhttp/"),
                )
            }
            assertEquals("SourceFixture/1", agents["/custom"])
        } finally {
            server.stop(0)
        }
    }
}
