package com.paab.app.playback

import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicBoolean

class PlaybackResumptionHelperTest {

    @Test
    fun emptyQueue_failsWithNoSuchElementExceptionWithoutPreparing() = runBlocking {
        val mutex = Mutex()
        val future = SettableFuture.create<String>()
        var prepared = false

        completeResumptionFuture(
            mutex = mutex,
            future = future,
            resolve = { null },
            prepareAndBuild = {
                prepared = true
                it
            }
        )

        assertFalse(prepared)
        assertTrue(future.isDone)
        val failure = runCatching { future.get() }.exceptionOrNull()
        assertTrue(failure is ExecutionException)
        assertTrue(failure?.cause is NoSuchElementException)
    }

    @Test
    fun cancelledBeforeResolve_skipsResolveAndPrepare() = runBlocking {
        val mutex = Mutex()
        val future = SettableFuture.create<String>()
        var resolved = false
        var prepared = false
        future.cancel(false)

        completeResumptionFuture(
            mutex = mutex,
            future = future,
            resolve = {
                resolved = true
                "item"
            },
            prepareAndBuild = {
                prepared = true
                it
            }
        )

        assertFalse(resolved)
        assertFalse(prepared)
        assertTrue(future.isCancelled)
    }

    @Test
    fun cancelledDuringResolve_skipsPrepareAndStateMutation() = runBlocking {
        val mutex = Mutex()
        val future = SettableFuture.create<String>()
        val enteredResolve = CompletableDeferred<Unit>()
        val releaseResolve = CompletableDeferred<Unit>()
        var prepared = false

        val job = launch {
            completeResumptionFuture(
                mutex = mutex,
                future = future,
                resolve = {
                    enteredResolve.complete(Unit)
                    releaseResolve.await()
                    "item"
                },
                prepareAndBuild = {
                    prepared = true
                    it
                }
            )
        }

        enteredResolve.await()
        future.cancel(false)
        releaseResolve.complete(Unit)
        job.join()

        assertFalse(prepared)
        assertTrue(future.isCancelled)
    }

    @Test
    fun coroutineCancelledDuringResolve_cancelsFutureAndRethrows() = runBlocking {
        val mutex = Mutex()
        val future = SettableFuture.create<String>()
        val enteredResolve = CompletableDeferred<Unit>()
        var prepared = false
        var caughtCancellation: Throwable? = null

        val job = launch {
            try {
                completeResumptionFuture(
                    mutex = mutex,
                    future = future,
                    resolve = {
                        enteredResolve.complete(Unit)
                        CompletableDeferred<Unit>().await()
                        "item"
                    },
                    prepareAndBuild = {
                        prepared = true
                        it
                    }
                )
            } catch (e: CancellationException) {
                caughtCancellation = e
                throw e
            }
        }

        enteredResolve.await()
        job.cancel()
        job.join()

        assertFalse(prepared)
        assertTrue(future.isCancelled)
        assertTrue(caughtCancellation is CancellationException)
    }

    @Test
    fun resolverThrows_completesFutureWithSameException() = runBlocking {
        val mutex = Mutex()
        val future = SettableFuture.create<String>()
        val expected = IllegalStateException("db failed")

        completeResumptionFuture(
            mutex = mutex,
            future = future,
            resolve = { throw expected },
            prepareAndBuild = { it }
        )

        val failure = runCatching { future.get() }.exceptionOrNull()
        assertTrue(failure is ExecutionException)
        assertEquals(expected, failure?.cause)
    }

    @Test
    fun success_completesFutureOutsideMutex() = runBlocking {
        val mutex = Mutex()
        val future = SettableFuture.create<String>()
        val lockHeldDuringListener = AtomicBoolean(true)
        var listenerRan = false

        future.addListener({
            listenerRan = true
            lockHeldDuringListener.set(mutex.isLocked)
        }, MoreExecutors.directExecutor())

        completeResumptionFuture(
            mutex = mutex,
            future = future,
            resolve = { "episode:1" },
            prepareAndBuild = {
                assertTrue("prepareAndBuild must run under mutex", mutex.isLocked)
                "built:$it"
            }
        )

        assertTrue(listenerRan)
        assertFalse("future.set must run outside mutex", lockHeldDuringListener.get())
        assertEquals("built:episode:1", future.get())
    }
}
