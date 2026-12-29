package com.beichen.guider.diagnostics

import com.beichen.guider.camera.UvcConfig
import com.beichen.guider.camera.UvcFormats
import com.beichen.guider.camera.UvcStream
import com.beichen.guider.camera.astro.AstroFormat
import com.beichen.guider.camera.astro.FrameBrightness
import com.beichen.guider.camera.astro.AstroVendor
import com.beichen.guider.camera.astro.WordAlignment
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraState
import com.beichen.guider.diagnostics.ConnectionDiagnostics.IoResult
import com.beichen.guider.link.OnStepLink
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.onstep.OnStepCmd
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ConnectionDiagnosticsTest {
    @Test fun toupFirstFrameIncludesFullGuideRange() {
        ConnectionDiagnostics.toupBrightness(1, FrameBrightness.measure(byteArrayOf(6, 6)), false, 1536..1760)
        assertTrue(rows.any { "min16=1536" in it && "max16=1760" in it })
    }

    private val rows = mutableListOf<String>()
    private val link = object : OnStepLink {
        override val displayName = "private host 192.168.1.10"
        override var callback: OnStepLink.Callback? = null
        var failure: IOException? = null
        var disconnectOnWrite = false
        var written = ""
        override fun open() { callback?.onState(true, displayName) }
        override fun write(data: ByteArray) {
            failure?.let { throw it }
            if (disconnectOnWrite) {
                callback?.onState(false, "写入失败")
                return
            }
            written = String(data)
        }
        override fun close() = Unit
    }

    @Before fun begin() {
        ConnectionDiagnostics.sink = { event, data -> rows.add("$event\t$data") }
    }

    @After fun end() { ConnectionDiagnostics.sink = null }

    @Test fun recordsCategoriesWithoutPayloadAddressesOrErrors() = runBlocking {
        val client = OnStepClient()
        client.attach(link)
        link.open()
        assertEquals("OTHER", client.diagnosticTransport)
        assertTrue(client.fire(":Sr22:03:04"))
        assertEquals(":Sr22:03:04#", link.written)
        link.failure = IOException("private /storage/secret")
        assertFalse(client.fire(":MGw0123"))
        client.detach()
        assertFalse(client.fire("private"))
        val text = rows.joinToString("\n")
        assertTrue(text.contains("state=CONNECTED"))
        assertTrue(text.contains("group=goto\tresult=WRITTEN"))
        assertTrue(text.contains("group=pulse\tresult=FAILED"))
        assertTrue(text.contains("error=IOException"))
        assertTrue(text.contains("group=other\tresult=OFFLINE"))
        for (s in listOf("private", "192.168", ":Sr", "22:03", ":MG", "secret")) assertFalse(text.contains(s))
    }

    @Test fun stopAfterDisconnectIsNotWrittenEvenWhenStillAttached() = runBlocking {
        val client = OnStepClient()
        client.attach(link)
        link.open()
        link.callback!!.onState(false, "TCP EOF")
        assertFalse(client.fire(":Q"))
        assertEquals("", link.written)
        assertEquals(0L, client.txCount)
        assertTrue(rows.any { "result=OFFLINE" in it })
        assertFalse(rows.any { "result=WRITTEN" in it })
    }

    @Test fun disconnectDuringWriteCannotReportSuccess() = runBlocking {
        val client = OnStepClient()
        client.attach(link)
        link.open()
        link.disconnectOnWrite = true
        assertFalse(client.fire(":Q"))
        assertFalse(client.isReady())
        assertTrue(rows.any { "result=FAILED" in it })
        assertFalse(rows.any { "result=WRITTEN" in it })
    }

    @Test fun samplingKeepsErrorsSeparateAndResetsBetweenRecordings() {
        val client = OnStepClient()
        repeat(20) { ConnectionDiagnostics.mountIo(client, link, ":GU", IoResult.REPLY, 40, 1500) }
        ConnectionDiagnostics.mountIo(client, link, ":GU", IoResult.TIMEOUT, 1502, 1500)
        assertEquals(2, rows.size)
        assertTrue(rows.last().contains("result=TIMEOUT\tms=1502\ttimeout_ms=1500"))
        end()
        ConnectionDiagnostics.mountIo(client, link, ":GU", IoResult.FAILED)
        begin()
        ConnectionDiagnostics.mountIo(client, link, ":GU", IoResult.REPLY)
        assertEquals(3, rows.size)
    }

    @Test fun statusOnlyRecordsParsedFlagsAndNeverRawText() {
        var calls = 0
        repeat(10) {
            ConnectionDiagnostics.mountStatus(false) {
                calls++
                OnStepCmd.parseStatus("privateNG213")
            }
        }
        assertEquals(1, calls)
        assertTrue(rows.single().contains("pulse=true"))
        assertTrue(rows.single().contains("error_code=3"))
        assertFalse(rows.single().contains("private"))
        end()
        ConnectionDiagnostics.mountStatus(false) { calls++; OnStepCmd.parseStatus("N") }
        assertEquals(1, calls)
    }

    @Test fun keepsSensorAndGuideBitsDistinctAndDoesNotTrustDriverStrings() {
        val fmt = AstroFormat("RAW16", true, 12, WordAlignment.RIGHT, 2)
        repeat(30) { ConnectionDiagnostics.astroFrame(AstroVendor.ZWO, false, 800, 600, fmt, 16) }
        val bad = fmt.copy(output = "secret\tserial=42", bits = null, estimate = 12, warning = "secret")
        ConnectionDiagnostics.astroFrame(AstroVendor.ZWO, true, 800, 600, bad)
        ConnectionDiagnostics.ptp(CameraState.OPEN_FAILED, 1200, 52, IOException("secret"))
        ConnectionDiagnostics.uvc(CameraState.TIMEOUT, UvcStream(640, 480, UvcFormats.FRAME_MJPEG, UvcConfig.AUTO))
        assertEquals(4, rows.size)
        assertTrue(rows[0].contains("output=RAW16\tbits=12"))
        assertTrue(rows[0].contains("guide_bits=16"))
        assertTrue(rows[1].contains("output=UNKNOWN\tbits=0\testimate=12"))
        assertTrue(rows[1].contains("warning=true"))
        assertTrue(rows[2].contains("vid=1200\tpid=52\terror=IOException"))
        assertTrue(rows[3].contains("width=640\theight=480\tformat=MJPEG"))
        assertFalse(rows.any { it.contains("secret") || it.contains("serial") })
    }

    @Test fun recorderFailureCannotSuppressIoOrReplaceConnectionException() = runBlocking {
        val client = OnStepClient()
        ConnectionDiagnostics.sink = { _, _ -> error("recorder failed") }
        client.attach(link)
        link.open()
        assertTrue(client.fire(":Q"))
        assertEquals(":Q#", link.written)
        val failure = IOException("private")
        val result = runCatching { ConnectionDiagnostics.opening(link) { throw failure } }
        assertSame(failure, result.exceptionOrNull())
    }
}
