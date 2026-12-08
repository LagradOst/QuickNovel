package com.lagradost.quicknovel.util.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class StoppableTranslationsTest {
    private val runningChanges = mutableListOf<Boolean>()
    private val translations = StoppableTranslations { running -> runningChanges += running }

    @Test
    fun returnsTheResultWhenNotStopped() = runBlocking<Unit> {
        val result = translations.runUnlessStopped(chapterIndex = 1) { "translated" }

        assertEquals("translated", result)
    }

    @Test
    fun stopAllReturnsNullWithoutCancellingTheCaller() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val result = async {
            translations.runUnlessStopped<String>(chapterIndex = 1) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()

        translations.stopAll()

        assertNull(result.await())
        // the caller goes on after a stop, to show the original text
        assertFalse(result.isCancelled)
    }

    @Test
    fun stopAllStopsEveryTranslation() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val results = (1..3).map { chapter ->
            async {
                translations.runUnlessStopped<String>(chapterIndex = chapter) {
                    if (chapter == 3) started.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        started.await()

        translations.stopAll()

        assertEquals(listOf(null, null, null), results.map { it.await() })
    }

    @Test
    fun errorsFromTheWorkArePassedOn() = runBlocking<Unit> {
        try {
            translations.runUnlessStopped<String>(chapterIndex = 1) {
                throw IllegalStateException("no network")
            }
            fail("the error should have been passed on")
        } catch (e: IllegalStateException) {
            assertEquals("no network", e.message)
        }
    }

    @Test
    fun aStoppedTranslationThatStillFailsCountsAsStopped() = runBlocking<Unit> {
        // the user stops it while it is busy, then it fails, like a translator that was closed under it
        val result = translations.runUnlessStopped<String>(chapterIndex = 1) {
            translations.stopAll()
            throw IllegalStateException("translator closed")
        }

        assertNull(result)
    }

    @Test
    fun aCancellationNobodyAskedForIsAnError() = runBlocking<Unit> {
        val error = try {
            translations.runUnlessStopped<String>(chapterIndex = 1) {
                throw CancellationException("timed out")
            }
            null
        } catch (t: Throwable) {
            t
        }

        // reported as an error, not passed on as a cancellation. On the JVM a cancellation is itself
        // an IllegalStateException, so both checks are needed
        assertTrue(error is IllegalStateException)
        assertFalse(error is CancellationException)
        // with assertions on, as Gradle runs tests, kotlinx.coroutines may hand over a copy of the error
        // with a better stack trace whose cause is the original, so the cancellation can be further down
        assertTrue(generateSequence(error?.cause) { it.cause }.any { it is CancellationException })
    }

    @Test
    fun closeRefusesNewWork() = runBlocking<Unit> {
        var ran = false

        translations.close()
        val result = translations.runUnlessStopped(chapterIndex = 1) {
            ran = true
            "translated"
        }

        assertNull(result)
        assertFalse(ran)
    }

    @Test
    fun cancellingTheCallerIsNotSwallowed() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        var wentOn = false
        val caller = launch {
            translations.runUnlessStopped<String>(chapterIndex = 1) {
                started.complete(Unit)
                awaitCancellation()
            }
            wentOn = true
        }
        started.await()

        caller.cancelAndJoin()

        assertTrue(caller.isCancelled)
        assertFalse(wentOn)
    }

    @Test
    fun tellsWhichChapterIsBeingTranslated() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val result = async {
            translations.runUnlessStopped(chapterIndex = 7) {
                started.complete(Unit)
                finish.await()
                "translated"
            }
        }
        started.await()

        assertTrue(translations.isTranslating(7))
        assertFalse(translations.isTranslating(8))

        finish.complete(Unit)
        result.await()

        assertFalse(translations.isTranslating(7))
        // one change when the first translation started, one when the last one ended
        assertEquals(listOf(true, false), runningChanges)
    }
}
