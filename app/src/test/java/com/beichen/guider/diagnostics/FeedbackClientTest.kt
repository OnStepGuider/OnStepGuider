package com.beichen.guider.diagnostics

import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FeedbackClientTest {
    private val origin = "https://feedback.example:8443"
    private val usage = FeedbackPacket("0.2.2", 35, mapOf(EquipmentKey("TCP", "MOUNT") to setOf(Stage.OPEN)))
    private val receipt = JSONObject().put("id", usage.id).toString()

    private class Connection(url: URL, val status: Int, val reply: String) : HttpsURLConnection(url) {
        val body = ByteArrayOutputStream()
        var disconnected = false
        var outputOpened = false
        override fun getOutputStream() = body.also { outputOpened = true }
        override fun getInputStream() = reply.byteInputStream()
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = if (name == "Location") "https://other.example/" else null
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getCipherSuite() = "unused"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates() = emptyArray<Certificate>()
    }

    @Test fun requiresBareHttpsOriginWithoutCredentialsRedirectsOrQuery() {
        FeedbackClient("https://feedback.example")
        FeedbackClient(origin)
        for (bad in listOf(
            "", "http://feedback.example", "file:///private", "//feedback.example",
            "https://feedback.example@other.example", "https://feedback.example:0",
            "https://feedback.example:65536", "$origin/", "$origin/v1/usage", "$origin#other",
            "$origin?redirect=https://other.example", "$origin/%2F%2Fother.example",
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { FeedbackClient(bad) }
        }
    }

    @Test fun postsOnlyTheSelectedPacketWithGenericUserAgent() {
        val report = FeedbackPacket(usage.version, usage.api, usage.devices, BugCategory.MOUNT, "连接异常")
        for ((packet, route) in listOf(usage to "/v1/usage", report to "/v1/bugs")) {
            lateinit var connection: Connection
            val client = FeedbackClient(origin) { url ->
                Connection(url, 200, JSONObject().put("id", packet.id).toString()).also { connection = it }
            }
            assertTrue(client.send(packet))
            assertEquals(origin + route, connection.getURL().toExternalForm())
            assertEquals("POST", connection.requestMethod)
            assertEquals("OnStepGuider-Feedback/1", connection.getRequestProperty("User-Agent"))
            assertEquals("application/json; charset=utf-8", connection.getRequestProperty("Content-Type"))
            assertArrayEquals(packet.json().toString().toByteArray(), connection.body.toByteArray())
            assertFalse(connection.useCaches)
            assertFalse(connection.instanceFollowRedirects)
            assertTrue(connection.disconnected)
        }
    }

    @Test fun retrySendsOnlyTheFrozenPreviewIncludingItsLogAndReceiptId() {
        val log = BugReportLog()
        log.record("ptp_link", "state=CAPTURE_FAILED")
        val report = FeedbackPacket.report(usage.version, usage.api, emptyMap(), BugCategory.CAPTURE, "拍摄失败", log)
        val requests = mutableListOf<Connection>()
        val client = FeedbackClient(origin) { url ->
            Connection(url, if (requests.isEmpty()) 503 else 200,
                JSONObject().put("id", report.id).toString()).also(requests::add)
        }
        assertFalse(client.send(report))
        log.record("ptp_link", "state=SESSION_LOST")
        assertTrue(client.send(report))
        assertEquals(2, requests.size)
        assertArrayEquals(requests.first().body.toByteArray(), requests.last().body.toByteArray())
        val sent = JSONObject(requests.last().body.toString("UTF-8"))
        assertEquals("/v1/bugs", requests.last().url.path)
        assertEquals(report.id, sent.getString("id"))
        assertEquals(report.description, sent.getString("description"))
        assertEquals(report.log, sent.getString("diagnostics"))
        assertEquals(0, sent.getJSONArray("devices").length())
        assertTrue(report.log.contains("CAPTURE_FAILED"))
        assertFalse(report.log.contains("SESSION_LOST"))
    }

    @Test fun refusesRedirectsErrorsAndMissingWrongOrOversizedReceipts() {
        for ((status, reply) in listOf(
            302 to receipt, 307 to receipt, 308 to receipt, 409 to receipt, 503 to receipt,
            200 to "", 200 to "{", 200 to "{}", 200 to """{"id":"other"}""", 200 to (" ".repeat(256) + receipt),
        )) {
            val requests = mutableListOf<Connection>()
            val client = FeedbackClient(origin) { Connection(it, status, reply).also(requests::add) }
            assertFalse("status=$status, reply=$reply", client.send(usage))
            assertFalse(requests.single().instanceFollowRedirects)
            assertTrue(requests.single().disconnected)
        }
        val offline = FeedbackClient(origin) { throw IOException("offline") }
        assertFalse(offline.send(usage))
    }

    @Test fun permanentErrorsDoNotBlockLaterBatchesAndTransientErrorsRetry() {
        for (code in listOf(400, 409, 413, 415, 422, 429, 500, 503, 307)) {
            val client = FeedbackClient(origin) { Connection(it, code, "") }
            val expected = when (code) {
                400, 409, 413, 415, 422 -> FeedbackClient.Delivery.REJECTED
                429 -> FeedbackClient.Delivery.LIMITED
                else -> FeedbackClient.Delivery.RETRY
            }
            assertEquals(expected, client.deliver(usage) { true })
        }
    }

    @Test fun revokingConsentBeforeOpeningOrWritingStopsThePayload() {
        for (initiallyAllowed in listOf(false, true)) {
            lateinit var connection: Connection
            val client = FeedbackClient(origin) { Connection(it, 200, receipt).also { conn -> connection = conn } }
            var checks = 0
            assertFalse(client.send(usage) { initiallyAllowed && ++checks == 1 })
            assertEquals(initiallyAllowed, connection.outputOpened)
            assertEquals(0, connection.body.size())
            assertTrue(connection.disconnected)
        }
    }
}
