package com.hamraheteyf.app.ui.support

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Persian speech-to-text with Google's recogniser that keeps listening through pauses (user 1405/09/06):
 * Android ends a recognition session after a short silence, so every result is appended and listening is
 * restarted at once; only tapping the (now red) button again stops it. Without an on-device recognition
 * service it falls back to the system speech dialog.
 */
@Composable
fun SpeechButton(onText: (String) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val latestOnText by rememberUpdatedState(onText)
    var listening by remember { mutableStateOf(false) }
    val session = remember { SpeechSession(ctx) { latestOnText(it) } }
    DisposableEffect(Unit) { onDispose { session.stop(); session.destroy() } }
    LaunchedEffect(session) { session.onStopped = { listening = false } }

    val fallback = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let(onText)
    }
    fun start() {
        if (SpeechRecognizer.isRecognitionAvailable(ctx)) { listening = session.start() }
        else try { fallback.launch(recognizeIntent()) } catch (e: ActivityNotFoundException) {
            Toast.makeText(ctx, "برای تبدیلِ گفتار به متن، برنامهٔ «Google» را نصب یا به‌روز کنید.", Toast.LENGTH_LONG).show()
        }
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) start() else Toast.makeText(ctx, "برای تبدیلِ گفتار به متن، اجازهٔ میکروفون لازم است.", Toast.LENGTH_LONG).show()
    }
    IconButton(modifier = modifier, onClick = {
        if (listening) { session.stop(); listening = false; return@IconButton }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else mic.launch(Manifest.permission.RECORD_AUDIO)
    }) {
        if (listening) Icon(Icons.Filled.Stop, contentDescription = "توقفِ ضبط", tint = MaterialTheme.colorScheme.error)
        else Icon(Icons.Outlined.Mic, contentDescription = "تبدیلِ گفتار به متن", tint = MaterialTheme.colorScheme.primary)
    }
}

private fun recognizeIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fa-IR")
    .putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L)
    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L)
    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 60_000L)

/** One continuous dictation: restarts the recogniser after every result/silence until [stop]. */
private class SpeechSession(private val ctx: Context, private val emit: (String) -> Unit) {
    private var rec: SpeechRecognizer? = null
    private var active = false
    private var errorsInRow = 0
    var onStopped: () -> Unit = {}

    fun start(): Boolean {
        if (active) return true
        if (rec == null) rec = SpeechRecognizer.createSpeechRecognizer(ctx).also { it.setRecognitionListener(listener) }
        active = true; errorsInRow = 0
        return runCatching { rec!!.startListening(recognizeIntent()); true }.getOrElse { active = false; false }
    }

    /** Stops listening; whatever was said up to now still arrives in onResults and is emitted. */
    fun stop() { if (!active) return; active = false; runCatching { rec?.stopListening() } }

    fun destroy() { runCatching { rec?.destroy() }; rec = null }

    private fun again() {
        if (!active) return
        runCatching { rec?.cancel(); rec?.startListening(recognizeIntent()) }.onFailure { active = false; onStopped() }
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let(emit)
            errorsInRow = 0
            if (active) again() else onStopped()
        }
        override fun onError(error: Int) {
            val silence = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT
            if (active && silence && ++errorsInRow < 40) { again(); return }
            if (active && (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT || error == SpeechRecognizer.ERROR_SERVER))
                Toast.makeText(ctx, "اتصال به سرویسِ گفتارِ گوگل برقرار نشد.", Toast.LENGTH_SHORT).show()
            if (active && error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
                Toast.makeText(ctx, "اجازهٔ میکروفون داده نشده است.", Toast.LENGTH_SHORT).show()
            active = false; onStopped()
        }
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}

/** Appends recognised speech to existing text with a separating space. */
fun appendSpeech(current: String, heard: String): String =
    if (current.isBlank()) heard else current.trimEnd() + " " + heard
