package com.lagradost.quicknovel.util.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope

/**
 * Keeps track of the chapter translations that are running, so the user can stop all of them at once.
 *
 * Stopping a translation is not an error: [runUnlessStopped] then returns null,
 * and the caller shows the original text instead.
 *
 * @param onRunningChanged called with true when the first translation starts
 * and with false when the last one ends. Called while holding a lock, so it must be quick.
 */
class StoppableTranslations(private val onRunningChanged: (Boolean) -> Unit) {
    /** running translation -> the chapter it translates. Guarded by `this`. */
    private val running = HashMap<Job, Int>()

    /** Translations cancelled by [stopAll], however they end. Guarded by `this`. */
    private val stopped = HashSet<Job>()

    /** Once closed, nothing is translated anymore. Guarded by `this`. */
    private var closed = false

    fun isTranslating(chapterIndex: Int): Boolean = synchronized(this) {
        running.containsValue(chapterIndex)
    }

    /**
     * Runs [work] as its own job, so [stopAll] can cancel it without cancelling the caller.
     *
     * @return the result of [work], or null if it was stopped or this is closed.
     * Errors thrown by [work] are rethrown as they are.
     */
    suspend fun <T> runUnlessStopped(chapterIndex: Int, work: suspend () -> T): T? = supervisorScope {
        // lazy, so the job is registered before it runs and stopAll can not miss it.
        // supervisorScope, so a stopped job that still ends with an error does not cancel the caller
        val job = async(start = CoroutineStart.LAZY) { work() }
        if (!register(job, chapterIndex)) {
            job.cancel()
            return@supervisorScope null
        }
        try {
            job.await()
        } catch (t: Throwable) {
            // the caller itself was cancelled: pass that on
            ensureActive()
            when {
                // stopped by the user, so whatever it ended with, the original text is shown
                wasStopped(job) -> null
                // a cancellation nobody here asked for is an error, not a stop
                t is CancellationException -> throw IllegalStateException("Translation was cancelled", t)
                else -> throw t
            }
        } finally {
            unregister(job)
        }
    }

    /** Stops every running translation, new ones can still be started afterwards */
    fun stopAll() {
        // cancel outside of the lock, a cancelled job unregisters itself, which needs the lock
        val jobs = synchronized(this) {
            stopped += running.keys
            running.keys.toList()
        }
        for (job in jobs) job.cancel()
    }

    /** Stops every running translation and refuses new ones, for when the reader is closed */
    fun close() {
        synchronized(this) { closed = true }
        stopAll()
    }

    private fun register(job: Job, chapterIndex: Int): Boolean {
        synchronized(this) {
            if (closed) return false
            running[job] = chapterIndex
            if (running.size == 1) onRunningChanged(true)
            return true
        }
    }

    private fun wasStopped(job: Job): Boolean = synchronized(this) { job in stopped }

    private fun unregister(job: Job) {
        synchronized(this) {
            stopped -= job
            if (running.remove(job) != null && running.isEmpty()) onRunningChanged(false)
        }
    }
}
