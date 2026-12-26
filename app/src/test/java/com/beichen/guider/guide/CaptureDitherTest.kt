package com.beichen.guider.guide

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CaptureDitherTest {
    private val on = DitherOptions(enabled = true, every = 2)

    @Test fun onlyDitherBetweenCompletedGroupsAndNeverAfterTheFinalPhoto() = runBlocking {
        for ((total, expected) in listOf(1 to emptyList(), 2 to emptyList(), 4 to listOf(2),
                5 to listOf(2, 4), 0 to listOf(2, 4, 6))) {
            val moved = mutableListOf<Int>()
            var saved = 0
            val plan = CaptureDither(on, total, { check(total == 0 || total > 2) }, { moved.add(saved) })
            for (done in 0..(if (total == 0) 6 else total)) {
                saved = done
                plan.beforeNext(done)
                plan.beforeNext(done)
            }
            assertEquals(expected, moved)
        }
        CaptureDither(DitherOptions(), 10, { error("disabled") }, { error("disabled") }).beforeNext(2)
    }

    @Test fun noNextShutterUntilSettleSucceedsAndGuideIsStillReady() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var guiding = true
        var shots = 0
        val plan = CaptureDither(on, 5, { check(guiding) { "lost" } }, { gate.await() })
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { repeat(5) { plan.beforeNext(shots); shots++ } }
        }
        assertEquals(2, shots)
        guiding = false
        gate.complete(Unit)
        assertEquals("lost", result.await().exceptionOrNull()?.message)
        assertEquals(2, shots)
    }

    @Test fun failureAndCancellationNeverAdvanceTheSequence() = runBlocking {
        val failed = CaptureDither(on, 3, {}, { error("timeout") })
        assertEquals("timeout", runCatching { failed.beforeNext(2) }.exceptionOrNull()?.message)
        val wait = CaptureDither(on, 3, {}, { awaitCancellation() })
        var shots = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            repeat(3) { wait.beforeNext(shots); shots++ }
        }
        job.cancelAndJoin()
        assertEquals(2, shots)
    }

    @Test fun badInputCannotQueueAnUnsafeMove() {
        assertThrows(IllegalArgumentException::class.java) { on.copy(every = 0) }
        assertThrows(IllegalArgumentException::class.java) { on.copy(amount = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { on.copy(pixels = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { on.copy(seconds = 60, timeout = 60) }
    }
}
