package com.hamraheteyf.app.ui.messages

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.hamraheteyf.app.net.FileUrls
import com.hamraheteyf.app.ui.common.RemoteImage
import com.hamraheteyf.app.ui.kit.muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/** A file picked for sending: bytes + mime + display name (+ seconds for a voice note). */
class Picked(val bytes: ByteArray, val mime: String, val name: String, val seconds: Int = 0)

const val CHAT_MAX_BYTES = 8 * 1024 * 1024
val DOC_MIMES = arrayOf(
    "application/pdf", "text/plain", "application/msword",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
)

fun pickImage(ctx: Context, uri: Uri): Picked? = runCatching {
    val src = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
    val s = minOf(1f, 1920f / maxOf(src.width, src.height))
    val bm = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt(), (src.height * s).toInt(), true) else src
    val out = ByteArrayOutputStream(); bm.compress(Bitmap.CompressFormat.JPEG, 80, out)
    Picked(out.toByteArray(), "image/jpeg", "image.jpg")
}.getOrNull()

/** Returns null with a toast when the document is too big or of a type the server won't take. */
fun pickDocument(ctx: Context, uri: Uri): Picked? {
    val cr = ctx.contentResolver
    val mime = cr.getType(uri) ?: ""
    if (mime !in DOC_MIMES) { Toast.makeText(ctx, "فقط PDF، Word، Excel، PowerPoint و متن فرستاده می‌شود.", Toast.LENGTH_LONG).show(); return null }
    var name = "file"
    cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            name = c.getString(0) ?: name
            if (!c.isNull(1) && c.getLong(1) > CHAT_MAX_BYTES) { Toast.makeText(ctx, "حجمِ فایل باید کمتر از ۸ مگابایت باشد.", Toast.LENGTH_LONG).show(); return null }
        }
    }
    val bytes = runCatching { cr.openInputStream(uri)!!.use { it.readBytes() } }.getOrNull() ?: return null
    if (bytes.size > CHAT_MAX_BYTES) { Toast.makeText(ctx, "حجمِ فایل باید کمتر از ۸ مگابایت باشد.", Toast.LENGTH_LONG).show(); return null }
    return Picked(bytes, mime, name)
}

/** Voice note recorder (AAC in MP4 → audio/mp4, which the server accepts). */
class VoiceRecorder(private val ctx: Context) {
    private var rec: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    val recording get() = rec != null
    fun elapsedSec() = if (rec == null) 0 else ((System.currentTimeMillis() - startedAt) / 1000).toInt()

    fun start(): Boolean = runCatching {
        val f = File(ctx.cacheDir, "chat").apply { mkdirs() }.let { File(it, "voice-${System.currentTimeMillis()}.m4a") }
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioEncodingBitRate(48000); r.setAudioSamplingRate(32000); r.setAudioChannels(1)
        r.setOutputFile(f.absolutePath)
        r.prepare(); r.start()
        rec = r; file = f; startedAt = System.currentTimeMillis()
        true
    }.getOrElse { cancel(); false }

    /** Stops and returns the note, or null when it was too short / failed. */
    fun stop(): Picked? {
        val secs = elapsedSec()
        val r = rec ?: return null
        rec = null
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        val f = file ?: return null
        file = null
        if (!ok || secs < 1) { f.delete(); return null }
        val bytes = f.readBytes(); f.delete()
        return Picked(bytes, "audio/mp4", "voice.m4a", secs)
    }

    fun cancel() {
        runCatching { rec?.stop() }; runCatching { rec?.release() }
        rec = null; file?.delete(); file = null
    }
}

fun durationFa(sec: Int): String = "%d:%02d".format(java.util.Locale.US, sec / 60, sec % 60)
    .map { if (it in '0'..'9') '۰' + (it - '0') else it }.joinToString("")

fun sizeFa(bytes: Long): String {
    val s = if (bytes >= 1024 * 1024) "%.1f مگابایت".format(java.util.Locale.US, bytes / 1048576.0) else "${(bytes / 1024).coerceAtLeast(1)} کیلوبایت"
    return s.map { if (it in '0'..'9') '۰' + (it - '0') else if (it == '.') '٫' else it }.joinToString("")
}

/** One voice player at a time across the chat. */
private object Player {
    var mp: MediaPlayer? = null
    var owner: String? = null
    fun stop() { runCatching { mp?.stop() }; runCatching { mp?.release() }; mp = null; owner = null }
}

@Composable
fun VoiceBubble(fileId: String, seconds: Int, tint: androidx.compose.ui.graphics.Color) {
    val scope = rememberCoroutineScope()
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableIntStateOf(0) }
    DisposableEffect(fileId) { onDispose { if (Player.owner == fileId) Player.stop() } }
    LaunchedEffect(playing) {
        while (playing) {
            val mp = Player.mp
            if (Player.owner != fileId || mp == null) { playing = false; pos = 0; break }
            pos = runCatching { mp.currentPosition / 1000 }.getOrDefault(pos)
            delay(250)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(min = 180.dp)) {
        IconButton(onClick = {
            if (playing) { Player.stop(); playing = false; return@IconButton }
            scope.launch {
                Player.stop()
                val url = runCatching { FileUrls.resolve(fileId) }.getOrNull() ?: return@launch
                val mp = MediaPlayer()
                runCatching {
                    mp.setDataSource(url)
                    mp.setOnPreparedListener { it.start(); playing = true }
                    mp.setOnCompletionListener { Player.stop(); playing = false; pos = 0 }
                    mp.prepareAsync()
                    Player.mp = mp; Player.owner = fileId
                }.onFailure { mp.release() }
            }
        }) { Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, if (playing) "توقف" else "پخش", tint = tint) }
        val total = seconds.coerceAtLeast(1)
        LinearProgressIndicator(progress = { (pos.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.weight(1f).height(4.dp).clip(CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(durationFa(if (playing) pos else seconds), style = MaterialTheme.typography.labelSmall, color = muted())
    }
}

@Composable
fun ImageBubble(fileId: String) {
    var full by remember { mutableStateOf(false) }
    RemoteImage(FileUrls.url(fileId), Modifier.widthIn(max = 260.dp).heightIn(max = 300.dp).clip(RoundedCornerShape(12.dp)).clickable { full = true },
        contentScale = ContentScale.Crop)
    if (full) Dialog(onDismissRequest = { full = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).clickable { full = false }, contentAlignment = Alignment.Center) {
            RemoteImage(FileUrls.url(fileId), Modifier.fillMaxWidth(), contentScale = ContentScale.Fit)
        }
    }
}

@Composable
fun FileBubble(fileId: String, name: String, size: Long, mime: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Row(Modifier.widthIn(min = 200.dp, max = 260.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
        .clickable(enabled = !busy) {
            busy = true
            scope.launch {
                val bytes = FileUrls.download(fileId)
                busy = false
                if (bytes == null) { Toast.makeText(ctx, "دریافتِ فایل انجام نشد.", Toast.LENGTH_SHORT).show(); return@launch }
                val f = withContext(Dispatchers.IO) {
                    File(ctx.cacheDir, "chat").apply { mkdirs() }.let { File(it, name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "file" }) }.also { it.writeBytes(bytes) }
                }
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { ctx.startActivity(Intent.createChooser(i, name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { Toast.makeText(ctx, "برنامه‌ای برای باز کردنِ این فایل نیست.", Toast.LENGTH_LONG).show() }
            }
        }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = .12f)), contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Icon(Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(name.ifBlank { "فایل" }, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            if (size > 0) Text(sizeFa(size), style = MaterialTheme.typography.labelSmall, color = muted())
        }
    }
}
