package com.hamraheteyf.app.ui.support

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

/**
 * Persian speech-to-text through Google's recogniser (the system speech intent).
 * The recognised text is handed to [onText]; callers append it to what is already typed.
 */
@Composable
fun SpeechButton(onText: (String) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
        if (!text.isNullOrEmpty()) onText(text)
    }
    IconButton(modifier = modifier, onClick = {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fa-IR")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "صحبت کنید…")
        try { launcher.launch(i) } catch (e: ActivityNotFoundException) {
            Toast.makeText(ctx, "برای تبدیلِ گفتار به متن، برنامهٔ «Google» را نصب یا به‌روز کنید.", Toast.LENGTH_LONG).show()
        }
    }) { Icon(Icons.Outlined.Mic, contentDescription = "تبدیلِ گفتار به متن", tint = MaterialTheme.colorScheme.primary) }
}

/** Appends recognised speech to existing text with a separating space. */
fun appendSpeech(current: String, heard: String): String =
    if (current.isBlank()) heard else current.trimEnd() + " " + heard
