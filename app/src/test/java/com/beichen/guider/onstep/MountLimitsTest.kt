package com.beichen.guider.onstep

import com.beichen.guider.onstep.MountLimits.Field
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MountLimitsTest {
    private val target = mapOf(Field.OVERHEAD to 90, Field.HORIZON to 5, Field.EAST to 15, Field.WEST to -17)
    private val writes = listOf(":So90", ":Sh+05", ":SXE9,15", ":SXEA,-17")
    private val reads = listOf(":Go", ":Gh", ":GXE9", ":GXEA")
    private val replies = writes.associateWith { "1" } + reads.zip(listOf("90*", "+5*", "15", "-17"))
    private val success = "限位上传成功，4 项均已回读确认"
    private val sent = mutableListOf<String>()
    private val updates = mutableListOf<String>()

    private suspend fun execute(
        settings: Map<Field, Int>? = target,
        ready: () -> Boolean = { true },
        reply: (String) -> String = { replies.getValue(it) },
    ) = MountLimits.run(settings, ready, { updates.add(it) }) { command ->
        sent.add(command)
        reply(command)
    }

    @Test fun uploadWritesAllFourBeforeReadbackAndReportsProgress() = runBlocking {
        val result = execute()
        assertEquals(writes + reads, sent)
        assertTrue(updates.distinct().size >= 2)
        assertEquals(4, result.confirmed)
        assertEquals(target, result.values)
        assertEquals(success, result.summary)
    }

    @Test fun matchingValuesDoNotHideRejectionTimeoutOrMissingAck() = runBlocking {
        val result = execute {
            when (it) {
                ":So90" -> "0"
                ":Sh+05" -> throw IOException("timeout")
                ":SXE9,15" -> ""
                else -> replies.getValue(it)
            }
        }
        assertEquals(writes + reads, sent)
        assertEquals(target, result.values)
        assertEquals(1, result.confirmed)
        assertEquals(setOf(Field.WEST), result.verified)
        assertFalse(result.summary == success)
        assertTrue(result.details.isNotBlank())
    }

    @Test fun acceptedButClampedValuesAreShownAndExcludedFromSuccess() = runBlocking {
        // 旧款经纬仪可接受 90°，随后将实际天顶限位限制为 87°。
        val result = execute {
            when (it) {
                ":Go" -> "87*"
                ":GXEA" -> "-16"
                else -> replies.getValue(it)
            }
        }
        assertEquals(2, result.confirmed)
        assertEquals(setOf(Field.HORIZON, Field.EAST), result.verified)
        assertEquals(target + mapOf(Field.OVERHEAD to 87, Field.WEST to -16), result.values)
        assertTrue(result.details.isNotBlank())
        assertFalse(result.summary == success)
    }

    @Test fun unreadableValuesNeverFallBackToRequestedOnes() = runBlocking {
        val result = execute {
            when (it) {
                ":Go" -> throw IOException("timeout")
                ":Gh" -> " "
                ":GXE9" -> "15bad"
                ":GXEA" -> "-17.25"
                else -> replies.getValue(it)
            }
        }
        assertEquals(0, result.confirmed)
        assertTrue(result.values.isEmpty())
        assertTrue(result.summary.isNotBlank() && result.summary != success)
    }

    @Test fun manualReadDoesNotWriteAndKeepsOtherFieldsOnPartialFailure() = runBlocking {
        val result = execute(settings = null) { if (it == ":Gh") "invalid" else replies.getValue(it) }
        assertEquals(reads, sent)
        assertEquals(target - Field.HORIZON, result.values)
        assertEquals(result.values.keys, result.verified)
        assertFalse(result.summary == success)
    }

    @Test fun unknownAckIsNotAcceptedEvenIfReadbackMatches() = runBlocking {
        val result = execute { if (it == ":Sh+05") "10" else " ${replies.getValue(it)}# " }
        assertEquals(3, result.confirmed)
        assertEquals(target, result.values)
        assertFalse(Field.HORIZON in result.verified)
    }

    @Test fun disconnectStopsFurtherWritesAndReadback() = runBlocking {
        val result = execute(ready = { sent.size < 2 })
        assertEquals(writes.take(2), sent)
        assertEquals(0, result.confirmed)
        assertTrue(result.values.isEmpty())
        assertFalse(result.summary == success)
    }

    @Test fun offlineDoesNotSendAnyCommand() = runBlocking {
        val result = execute(ready = { false })
        assertTrue(sent.isEmpty())
        assertEquals(0, result.confirmed)
        assertTrue(result.summary.isNotBlank() && result.summary != success)
    }

    @Test fun twoTimeoutsDoNotSuppressAnExplicitRetry() = runBlocking {
        repeat(2) {
            val result = execute { throw IOException("timeout") }
            assertEquals(0, result.confirmed)
        }
        sent.clear()
        val retried = execute()
        assertEquals(writes + reads, sent)
        assertEquals(success, retried.summary)
    }

    @Test fun cancellationIsPropagatedDuringWriteAndVerification() {
        for (at in listOf(1, 5)) {
            sent.clear()
            assertThrows(CancellationException::class.java) {
                runBlocking {
                    execute {
                        if (sent.size == at) throw CancellationException("stop")
                        replies.getValue(it)
                    }
                }
            }
            assertEquals((writes + reads).take(at), sent)
        }
    }

    @Test fun signedDegreesAndQuarterDegreeMeridianValuesRemainExact() {
        assertEquals(80, Field.OVERHEAD.parse("80*"))
        assertEquals(-5, Field.HORIZON.parse("-05*"))
        assertEquals(5, Field.HORIZON.parse("+5*"))
        assertEquals(0, Field.HORIZON.parse("+00*"))
        assertEquals(-17, Field.WEST.parse("-17"))
        assertEquals(15, Field.EAST.parse("15"))
        assertEquals("3.75", Field.EAST.display(15))
        assertEquals("-4.25", Field.WEST.display(-17))
        assertEquals("-0.25", Field.WEST.display(-1))
        for (i in -1440..1440) {
            assertEquals(i, Field.EAST.encode(Field.EAST.display(i)))
        }
    }

    @Test fun degreeInputIsValidatedBeforeConversionToFirmwareMinutes() {
        assertEquals(15, Field.EAST.encode("3.8"))
        assertEquals(-15, Field.WEST.encode("-3.8"))
        assertEquals(-1440, Field.EAST.encode("-360"))
        assertEquals(1440, Field.WEST.encode("360"))
        for (bad in listOf("NaN", "Infinity", "", "360.01", "-360.01")) {
            assertNull(Field.EAST.encode(bad))
        }
        assertNull(Field.HORIZON.encode("-30.1"))
        assertNull(Field.OVERHEAD.encode("59"))
    }

    @Test fun malformedOrOutOfRangeReadsAreNotSettings() {
        for (field in Field.values()) {
            for (raw in listOf("", "  ", "*", "--5", "NaN", "1.2", "7x", "999999999999")) {
                assertNull("$field accepted '$raw'", field.parse(raw))
            }
        }
        assertNull(Field.OVERHEAD.parse("59*"))
        assertNull(Field.OVERHEAD.parse("91*"))
        assertNull(Field.HORIZON.parse("-31*"))
        assertNull(Field.HORIZON.parse("+31*"))
        assertNull(Field.EAST.parse("1441"))
        assertNull(Field.WEST.parse("-1441"))
    }
}
