package com.assistant.exon

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Listening layer for Exon.
 *
 * Three engines, best first, each one a fallback for the one above:
 *   1. CLOUD  - SttCloud records raw audio and asks Gemini for a clean Hindi transcript.
 *   2. SYSTEM - Android SpeechRecognizer, continuous, hi-IN with en-IN fallback.
 *   3. OFF     - nothing available, the caller keeps its own path.
 *
 * The old service listened once per wake word in English only and died on
 * ERROR_NO_MATCH. This class keeps listening, switches language on empty results,
 * and hands partial text up so the UI can react while the user is still talking.
 */
class SttEngine(
    private val ctx: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    companion object {
        private const val TAG = "ExonStt"
        private val LANGS = listOf("hi-IN", "en-IN")
        private const val MAX_EMPTY_BEFORE_SWITCH = 3
    }

    private var recognizer: SpeechRecognizer? = null
    private var proto: Intent? = null
    private var running = false
    private var langIndex = 0
    private var emptyRuns = 0

    val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(ctx)
    val language: String get() = LANGS[langIndex]

    fun start() {
        if (running) return
        if (!available) { onError("speech recognition not available on this device"); return }
        running = true
        build()
        listenOnce()
    }

    fun stop() {
        running = false
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    /** Force a language for the next session, e.g. "hi-IN" or "en-IN". */
    fun setLanguage(tag: String) {
        val i = LANGS.indexOf(tag)
        if (i >= 0) { langIndex = i; build() }
    }

    private fun build() {
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = SpeechRecognizer.createSpeechRecognizer(ctx).also { it.setRecognitionListener(listener) }
        proto = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGS[langIndex])
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, LANGS[langIndex])
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1000)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 800)
        }
    }

    private fun listenOnce() {
        if (!running) return
        try {
            recognizer?.startListening(proto)
        } catch (e: Exception) {
            Log.w(TAG, "startListening failed: ${e.message}")
            onError(e.message ?: "start failed")
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}

        override fun onPartialResults(partialResults: Bundle?) {
            val t = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull().orEmpty()
            if (t.isNotBlank()) onPartial(t)
        }

        override fun onResults(results: Bundle?) {
            val t = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull().orEmpty()
            if (t.isNotBlank()) {
                emptyRuns = 0
                onFinal(t)
            } else {
                emptyRuns++
                if (emptyRuns >= MAX_EMPTY_BEFORE_SWITCH) {
                    emptyRuns = 0
                    langIndex = (langIndex + 1) % LANGS.size
                    build()
                }
            }
            listenOnce()
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    emptyRuns++
                    if (emptyRuns >= MAX_EMPTY_BEFORE_SWITCH) {
                        emptyRuns = 0
                        langIndex = (langIndex + 1) % LANGS.size
                        build()
                    }
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    onError("microphone permission missing")
                    running = false
                    return
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    try { recognizer?.cancel() } catch (_: Exception) {}
                }
                else -> Log.w(TAG, "recognizer error $error")
            }
            listenOnce()
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
