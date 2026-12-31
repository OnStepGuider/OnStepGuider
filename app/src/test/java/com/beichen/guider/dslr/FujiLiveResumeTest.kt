package com.beichen.guider.dslr

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FujiLiveResumeTest {
    private data class Session(val model: String)
    private val original = Session("X-T3")

    @Test fun singleShotRestoresOnlyAnExistingPreviewOnce() = runBlocking {
        val idle = FujiLiveResume<Session>(null)
        assertTrue(idle.showPhoto)
        idle.shot { DslrShot.SUCCESS }
        assertNull(idle.take(original, false))

        val active = FujiLiveResume(original)
        assertFalse(active.showPhoto)
        active.shot { DslrShot.SUCCESS }
        assertSame(original, active.take(original, false))
        assertNull(active.take(original, false))
    }

    @Test fun unplugAndReconnectionToSameModelCannotRestoreOldPreview() = runBlocking {
        for (current in listOf(null, original.copy())) {
            val active = FujiLiveResume(original)
            active.shot { DslrShot.SUCCESS }
            assertNull(active.take(current, false))
        }
    }

    @Test fun failedShotOrUnreleasedFramePreventsRestart() = runBlocking {
        for (result in DslrShot.entries) {
            val active = FujiLiveResume(original)
            active.shot { DslrShot.SUCCESS }
            active.shot { result }
            assertNull(active.take(original, framePending = result == DslrShot.SUCCESS))
        }
    }

    @Test fun burstResumesOnceAfterLastFrameOrWhenStoppedBetweenFrames() = runBlocking {
        for (stopAtGap in listOf(false, true)) {
            val active = FujiLiveResume(original)
            val burst = DslrBurst(3)
            val events = mutableListOf<String>()
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    burst.run(
                        connected = { true }, beforeNext = {},
                        shoot = { n -> active.shot { events += "shot$n"; DslrShot.SUCCESS } },
                        interval = { if (stopAtGap) awaitCancellation() },
                    )
                } finally {
                    if (active.take(original, false) != null) events += "preview"
                }
            }
            if (stopAtGap) job.cancelAndJoin() else job.join()
            val shots = if (stopAtGap) listOf("shot1") else listOf("shot1", "shot2", "shot3")
            assertEquals(shots + "preview", events)
        }
    }

    @Test fun cancellationDuringNextExposureInvalidatesPreviousSuccess() = runBlocking {
        val active = FujiLiveResume(original)
        active.shot { DslrShot.SUCCESS }
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            active.shot { awaitCancellation() }
        }
        job.cancelAndJoin()
        assertNull(active.take(original, false))
    }

    @Test fun cancelledExposureCannotResumeEvenIfCameraReportsSuccessDuringCleanup() = runBlocking {
        val active = FujiLiveResume(original)
        launch {
            active.shot {
                cancel()
                DslrShot.SUCCESS
            }
        }.join()
        assertNull(active.take(original, false))
    }
}
