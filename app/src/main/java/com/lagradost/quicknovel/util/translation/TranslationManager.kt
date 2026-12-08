package com.lagradost.quicknovel.util.translation

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.util.translation.models.TranslatorAgents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun Translator?.closeQuietly() {
    try {
        this?.close()
    } catch (e: Exception) {
        logError(e)
    }
}

// runs the listener on whatever thread completes the task, like Tasks.await does
private val directExecutor = Executor { it.run() }

/**
 * Like Tasks.await, but suspends instead of blocking the thread,
 * so a translation can be stopped while waiting on ML Kit.
 */
suspend fun <T> Task<T>.awaitCancellable(): T = suspendCancellableCoroutine { cont ->
    // not on the main thread, the main thread may be blocked waiting on something this unblocks
    addOnCompleteListener(directExecutor) { task ->
        val exception = task.exception
        when {
            exception != null -> cont.resumeWithException(exception)
            // an error, not a cancellation, as only stopTranslation should give back the original text
            task.isCanceled -> cont.resumeWithException(ErrorLoadingException("Translation was cancelled"))
            else -> cont.resume(task.result)
        }
    }
}

class TranslationManager {
    private var translator: Translator? = null // MLKit Offline
    private var currentFrom: String? = null
    private var currentTo: String? = null

    suspend fun isModelDownloaded(source: String, target: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val modelManager = RemoteModelManager.getInstance()
            val sDownloaded = if (source == "en") true
            else modelManager.isModelDownloaded(
                TranslateRemoteModel.Builder(source).build()
            ).awaitCancellable()
            val tDownloaded = if (target == "en") true
            else modelManager.isModelDownloaded(
                TranslateRemoteModel.Builder(target).build()
            ).awaitCancellable()
            return@withContext sDownloaded && tDownloaded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError(e)
            return@withContext false
        }
    }

    // chapters can translate at the same time, only one of them may create the client
    private val prepareMutex = Mutex()

    suspend fun prepareModel(from: String, to: String, downloadIfNeeded: Boolean = true): Translator? = prepareMutex.withLock {
        try {
            if (translator != null && currentFrom == from && currentTo == to) {
                return@withLock translator
            }

            releaseOffline()

            val sourceTag = TranslateLanguage.fromLanguageTag(from) ?: throw ErrorLoadingException("Language $from doesn't exist")
            val targetTag = TranslateLanguage.fromLanguageTag(to) ?: throw ErrorLoadingException("Language $to doesn't exist")

            val options = TranslatorOptions.Builder()
                .setSourceLanguage(sourceTag)
                .setTargetLanguage(targetTag)
                .build()

            val client = Translation.getClient(options)

            try {
                if (downloadIfNeeded && !isModelDownloaded(from, to)) {
                    client.downloadModelIfNeeded(DownloadConditions.Builder().build())
                        .awaitCancellable()
                }
            } catch (t: Throwable) {
                client.closeQuietly()
                throw t
            }

            translator = client
            currentFrom = from
            currentTo = to
            client
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError(e)
            null
        }
    }

    suspend fun translate(
        textList: List<String>,
        from: String,
        to: String,
        agent: TranslatorAgents,
        progress: suspend (Int, Int) -> Unit = { _, _ -> },
    ): List<String> {
        if (textList.isEmpty()) return emptyList()

        return when (agent) {
            TranslatorAgents.ONLINE -> {
                GoogleTranslateOnline.onlineTranslate(textList, from, to, progress)
            }

            TranslatorAgents.OFFLINE -> {
                offlineTranslate(textList, from, to, progress)
            }
        }
    }

    private suspend fun offlineTranslate(
        textList: List<String>,
        from: String,
        to: String,
        progress: suspend (Int, Int) -> Unit
    ): List<String> {
        val client = prepareModel(from, to) ?: throw Exception("Offline model not available")
        return textList.mapIndexed { index, text ->
            currentCoroutineContext().ensureActive()
            if (!TranslationsUtils.isTranslatable(text, false)) return@mapIndexed text

            progress(index + 1, textList.size)
            client.translate(TranslationsUtils.sanitize(text)).awaitCancellable()
        }
    }

    fun releaseOffline() {
        translator?.closeQuietly()
        translator = null
        currentFrom = null
        currentTo = null
    }

    fun release() {
        releaseOffline()
    }
}
