package com.jarves.mh.multiagent.engine

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SIVE Phase 3.3 — controlled parallel verification.
 *
 * Parallelism is only acceptable if it stays *safe*: two builds over the same outputs must never
 * overlap, and the global budget must actually be enforced rather than advisory.
 */
class SiveParallelCoordinatorTest {

    @Test
    fun exclusiveOperationsOverTheSameBuildDirectoryNeverOverlap() {
        val coordinator = VerificationParallelCoordinator(maxConcurrent = 4)
        val slot = VerificationParallelCoordinator.buildSlot(File("/tmp/ws-a"))
        val inside = AtomicBoolean(false)
        val overlapped = AtomicBoolean(false)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        val first = Thread {
            coordinator.run(exclusiveKey = slot) {
                inside.set(true)
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                inside.set(false)
            }
        }
        first.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))

        // Second claim on the same slot must be refused while the first is inside.
        val second = coordinator.tryRun(exclusiveKey = slot) {
            if (inside.get()) overlapped.set(true)
        }
        assertNull("a second build on the same workspace must not start", second)
        assertFalse(overlapped.get())

        release.countDown()
        first.join(5_000)
        assertEquals(0, coordinator.activeCount())
    }

    @Test
    fun differentWorkspacesMayRunTogether() {
        val coordinator = VerificationParallelCoordinator(maxConcurrent = 4)
        val slotA = VerificationParallelCoordinator.buildSlot(File("/tmp/ws-a"))
        val slotB = VerificationParallelCoordinator.buildSlot(File("/tmp/ws-b"))
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val observed = AtomicBoolean(false)

        val holder = Thread {
            coordinator.run(exclusiveKey = slotA) {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        holder.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))

        coordinator.run(exclusiveKey = slotB) {
            observed.set(true)
        }
        assertTrue("a different workspace is an independent resource", observed.get())

        release.countDown()
        holder.join(5_000)
    }

    @Test
    fun globalCapacityIsEnforcedNotAdvisory() {
        val coordinator = VerificationParallelCoordinator(maxConcurrent = 1)
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)

        val holder = Thread {
            coordinator.run {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        holder.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))

        // Budget is exhausted -> an independent operation must not be admitted.
        assertNull(coordinator.tryRun { "ran" })
        assertEquals(1, coordinator.activeCount())

        release.countDown()
        holder.join(5_000)
        assertEquals(0, coordinator.activeCount())
        assertNotNull(coordinator.tryRun { "ran" })
    }

    @Test
    fun waitingCallersResumeWhenCapacityFreesUp() {
        val coordinator = VerificationParallelCoordinator(maxConcurrent = 1)
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val waited = AtomicBoolean(false)
        val secondRan = AtomicBoolean(false)

        val holder = Thread {
            coordinator.run {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        holder.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))

        val second = Thread {
            coordinator.run(onWaited = { waited.set(true) }) {
                secondRan.set(true)
            }
        }
        second.start()

        // It must genuinely block, not silently run in parallel.
        Thread.sleep(150)
        assertFalse("second operation must not start while capacity is full", secondRan.get())

        release.countDown()
        holder.join(5_000)
        second.join(5_000)

        assertTrue(secondRan.get())
        assertTrue("contention must be reported, not hidden", waited.get())
    }

    @Test
    fun aFailingOperationAlwaysReleasesItsSlot() {
        val coordinator = VerificationParallelCoordinator(maxConcurrent = 1)
        val slot = VerificationParallelCoordinator.buildSlot(File("/tmp/ws-fail"))
        runCatching {
            coordinator.run(exclusiveKey = slot) { throw IllegalStateException("build crashed") }
        }
        assertEquals("capacity must not leak when a build throws", 0, coordinator.activeCount())
        assertFalse(coordinator.isRunning(slot))
        // The slot is usable again.
        assertNotNull(coordinator.tryRun(exclusiveKey = slot) { "ok" })
    }

    @Test
    fun capacityOfZeroIsRejectedInsteadOfDeadlocking() {
        assertTrue(
            runCatching { VerificationParallelCoordinator(maxConcurrent = 0) }.isFailure,
        )
    }

    @Test
    fun concurrentExecutionsNeverExceedTheBudget() {
        val coordinator = VerificationParallelCoordinator(maxConcurrent = 2)
        val peak = AtomicInteger(0)
        val concurrent = AtomicInteger(0)
        val threads = (1..8).map {
            Thread {
                coordinator.run {
                    val now = concurrent.incrementAndGet()
                    peak.updateAndGet { current -> maxOf(current, now) }
                    Thread.sleep(20)
                    concurrent.decrementAndGet()
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(10_000) }
        assertTrue("peak concurrency $peak exceeded budget 2", peak.get() <= 2)
    }

    @Test
    fun aClaimOutlivesTheClaimingLambdaAndIsReleasedExplicitly() {
        val coordinator = VerificationParallelCoordinator(maxConcurrent = 2)
        val slot = VerificationParallelCoordinator.buildSlot(File("/tmp/ws-claim"))

        val claim = coordinator.tryClaim(slot)
        assertNotNull(claim)
        requireNotNull(claim)
        // While the claim is held (the build coroutine owns it), the slot must stay busy even
        // though the claiming call stack has already returned.
        assertNull(coordinator.tryClaim(slot))
        assertTrue(coordinator.isRunning(slot))
        assertEquals(1, coordinator.activeCount())

        coordinator.release(claim)
        assertEquals(0, coordinator.activeCount())
        assertFalse(coordinator.isRunning(slot))

        val again = coordinator.tryClaim(slot)!!
        coordinator.release(again)
    }

    @Test
    fun releasingTheSameClaimTwiceDoesNotFreeCapacityItNoLongerHolds() {
        val coordinator = VerificationParallelCoordinator(maxConcurrent = 1)
        val slot = VerificationParallelCoordinator.buildSlot(File("/tmp/ws-double"))

        val claim = coordinator.tryClaim(slot)!!
        val other = coordinator.tryClaim(VerificationParallelCoordinator.buildSlot(File("/tmp/ws-other")))
        assertNull("budget of 1 is already spent", other)

        coordinator.release(claim)
        coordinator.release(claim)
        assertEquals("a double release must not drive the counter negative", 0, coordinator.activeCount())

        val next = coordinator.tryClaim(slot)!!
        coordinator.release(next)
    }

    @Test
    fun aClaimForTheBuildSlotBlocksOnlyThatWorkspace() {
        val coordinator = VerificationParallelCoordinator(maxConcurrent = 3)
        val slotA = VerificationParallelCoordinator.buildSlot(File("/tmp/ws-x"))
        val slotB = VerificationParallelCoordinator.buildSlot(File("/tmp/ws-y"))

        val claimA = coordinator.tryClaim(slotA)!!
        assertNull(coordinator.tryClaim(slotA))
        val claimB = coordinator.tryClaim(slotB)
        assertNotNull("a different workspace build may proceed", claimB)

        coordinator.release(claimA)
        coordinator.release(claimB!!)  // asserted non-null above
    }
}
