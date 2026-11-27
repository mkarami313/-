package com.hamraheteyf.app.ui.support

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hamraheteyf.app.BuildConfig
import com.hamraheteyf.app.ui.common.BigPrimaryButton
import com.hamraheteyf.app.ui.common.Jalali
import com.hamraheteyf.app.ui.kit.AppCard
import com.hamraheteyf.app.ui.kit.AppTopBar
import com.hamraheteyf.app.ui.kit.EmptyView
import com.hamraheteyf.app.ui.kit.LoadingView
import com.hamraheteyf.app.ui.kit.Pill
import com.hamraheteyf.app.ui.kit.muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** Raha Support desk (same server as our other apps): a ticket is a request with answers, not a chat. */
object SupportApi {
    private const val BASE = "https://proj.tizbin.org/support"
    const val APP = "hamrah"

    /** Tickets follow the account when signed in (uid), otherwise this phone. */
    fun device(ctx: Context): String {
        val uid = ctx.getSharedPreferences("hamrah_auth", Context.MODE_PRIVATE).getString("uid", null)
        if (!uid.isNullOrBlank() && Regex("[\\w\\-]{4,70}").matches(uid)) return "hm-$uid"
        val aid = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: "x"
        return "hd-" + MessageDigest.getInstance("SHA-256").digest(("hamrah:" + aid).toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }

    class Err(msg: String) : Exception(msg)

    suspend fun call(ctx: Context, method: String, path: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        val url = URL("$BASE$path?app=$APP&device=" + URLEncoder.encode(device(ctx), "UTF-8"))
        val c = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 15000; readTimeout = 30000
            setRequestProperty("User-Agent", "hamrah-Android/${BuildConfig.VERSION_NAME}")
            if (body != null) { doOutput = true; setRequestProperty("Content-Type", "application/json; charset=utf-8") }
        }
        try {
            if (body != null) c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            val o = runCatching { JSONObject(text) }.getOrNull()
            if (code != 200 || o == null) throw Err(o?.optString("error")?.ifBlank { null } ?: "ارتباط با پشتیبانی برقرار نشد. اینترنت را بررسی کنید.")
            o
        } catch (e: java.io.IOException) {
            throw Err("ارتباط با پشتیبانی برقرار نشد. اینترنت را بررسی کنید.")
        } finally { c.disconnect() }
    }

    fun deviceInfo(): JSONObject = JSONObject()
        .put("version", BuildConfig.VERSION_NAME)
        .put("os", "Android " + Build.VERSION.RELEASE)
        .put("model", (Build.MANUFACTURER + " " + Build.MODEL).take(40))

    /** Lets support's «answered» push reach this phone (best effort). */
    suspend fun registerPush(ctx: Context) {
        runCatching {
            val t = com.google.firebase.messaging.FirebaseMessaging.getInstance().token
            val token = kotlinx.coroutines.suspendCancellableCoroutine<String?> { k -> t.addOnCompleteListener { k.resumeWith(Result.success(if (it.isSuccessful) it.result else null)) } }
            if (token != null) call(ctx, "POST", "/v1/push", JSONObject().put("token", token).put("platform", "android"))
        }
    }
}

private val CATS = listOf("bug" to "مشکل یا خطا", "question" to "سؤال", "idea" to "پیشنهاد")
private fun statusColor(s: String) = when (s) { "answered" -> Color(0xFF2E7D32); "closed" -> Color(0xFF8A8A8A); "review" -> Color(0xFFEF6C00); else -> Color(0xFF1E88E5) }
private fun JSONArray.objs(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
private fun faDigits(s: String) = s.map { if (it in '0'..'9') '۰' + (it - '0') else it }.joinToString("")
private fun dateFa(sec: Long): String = runCatching {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = sec * 1000 }
    Jalali.format(Jalali.toJalali(c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH)))
}.getOrElse { "" }

internal fun jpegBase64(ctx: Context, uri: Uri): String? = runCatching {
    val src = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
    val s = minOf(1f, 1600f / maxOf(src.width, src.height))
    val bm = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt(), (src.height * s).toInt(), true) else src
    val out = ByteArrayOutputStream(); bm.compress(Bitmap.CompressFormat.JPEG, 72, out)
    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}.getOrNull()

/** Entry: ticket list → new ticket / ticket thread. [openTicket] opens a specific ticket (from a push). */
@Composable
fun SupportScreen(onBack: () -> Unit, openTicket: String? = null) {
    var screen by remember { mutableStateOf(openTicket) }   // null = list, "new", or a ticket id
    BackHandler(screen != null) { screen = null }
    when (val s = screen) {
        null -> SupportList(onBack, open = { screen = it }, new = { screen = "new" })
        "new" -> NewTicket(back = { screen = null })
        else -> TicketThread(s, back = { screen = null })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SupportList(onBack: () -> Unit, open: (String) -> Unit, new: () -> Unit) {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf<List<JSONObject>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try { items = SupportApi.call(ctx, "GET", "/v1/tickets").getJSONArray("items").objs() } catch (e: Exception) { err = e.message }
    }
    Scaffold(topBar = { AppTopBar("پشتیبانی", onBack = onBack) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BigPrimaryButton("ثبتِ درخواستِ تازه", onClick = new)
            Text("مشکل، سؤال یا پیشنهادتان را بنویسید؛ پاسخ همین‌جا می‌آید و با اعلان خبرتان می‌کنیم.", style = MaterialTheme.typography.bodySmall, color = muted())
            err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val l = items
            if (l == null && err == null) LoadingView()
            if (l != null && l.isEmpty()) EmptyView(Icons.Outlined.SupportAgent, "هنوز درخواستی ثبت نکرده‌اید.")
            l?.forEach { t ->
                AppCard(Modifier.fillMaxWidth().clickable { open(t.getString("id")) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(t.optString("subject"), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Pill(t.optString("statusFa"), statusColor(t.optString("status")))
                                Text("#" + faDigits(t.optLong("no").toString()), style = MaterialTheme.typography.labelSmall, color = muted())
                                Spacer(Modifier.weight(1f))
                                Text(dateFa(t.optLong("updated")), style = MaterialTheme.typography.labelSmall, color = muted())
                            }
                        }
                        if (t.optBoolean("unread")) { Spacer(Modifier.width(8.dp)); Box(Modifier.size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewTicket(back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cat by remember { mutableStateOf("bug") }
    var subject by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var image by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) image = jpegBase64(ctx, u) }
    Scaffold(topBar = { AppTopBar("درخواستِ تازه", onBack = back) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CATS.forEach { (k, v) -> FilterChip(selected = cat == k, onClick = { cat = k }, label = { Text(v) }) }
            }
            OutlinedTextField(subject, { subject = it.take(120) }, label = { Text("عنوانِ کوتاه") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(text, { text = it }, label = { Text("توضیح") }, minLines = 5, maxLines = 14, modifier = Modifier.fillMaxWidth(),
                trailingIcon = { SpeechButton({ text = appendSpeech(text, it) }) })
            if (cat == "bug") Text("بگویید چه کاری می‌کردید، چه انتظاری داشتید و چه شد. اگر پیامِ خطا دیدید، عینِ آن را بنویسید یا عکسِ صفحه بفرستید.",
                style = MaterialTheme.typography.bodySmall, color = muted())
            TextButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                Icon(Icons.Outlined.AddPhotoAlternate, null); Spacer(Modifier.width(6.dp))
                Text(if (image == null) "افزودنِ عکسِ صفحه" else "عکس پیوست شد ✓ (تغییر)")
            }
            if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
            else BigPrimaryButton("ارسال", enabled = text.trim().length >= 5, onClick = {
                sending = true
                scope.launch {
                    try {
                        val b = SupportApi.deviceInfo().put("category", cat).put("subject", subject).put("body", text)
                        image?.let { b.put("image", it) }
                        SupportApi.call(ctx, "POST", "/v1/tickets", b)
                        SupportApi.registerPush(ctx)
                        Toast.makeText(ctx, "درخواستتان ثبت شد؛ پاسخ همین‌جا می‌آید.", Toast.LENGTH_LONG).show(); back()
                    } catch (e: Exception) { Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show() } finally { sending = false }
                }
            })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TicketThread(id: String, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var t by remember { mutableStateOf<JSONObject?>(null) }
    var reply by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    LaunchedEffect(id) {
        try {
            t = SupportApi.call(ctx, "GET", "/v1/tickets/$id")
            if (t?.optBoolean("unread") == true) runCatching { SupportApi.call(ctx, "POST", "/v1/tickets/$id/seen") }
        } catch (e: Exception) { Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show() }
    }
    val tk = t
    Scaffold(topBar = { AppTopBar(if (tk == null) "درخواست" else "#" + faDigits(tk.optLong("no").toString()), onBack = back) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (tk == null) { LoadingView(); return@Column }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tk.optString("subject"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Pill(tk.optString("statusFa"), statusColor(tk.optString("status")))
            }
            tk.getJSONArray("messages").objs().forEach { m ->
                val me = m.optString("who") == "user"
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (me) Alignment.Start else Alignment.End) {
                    Column(Modifier.fillMaxWidth(0.88f).clip(RoundedCornerShape(16.dp))
                        .background(if (me) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.primaryContainer)
                        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (me) "شما" else "پشتیبانی", style = MaterialTheme.typography.labelMedium, color = if (me) muted() else MaterialTheme.colorScheme.primary)
                        Text(m.optString("body"), style = MaterialTheme.typography.bodyMedium)
                        if (m.optBoolean("hasImage")) Text("📎 تصویرِ پیوست", style = MaterialTheme.typography.labelSmall, color = muted())
                        Text(dateFa(m.optLong("created")), style = MaterialTheme.typography.labelSmall, color = muted())
                    }
                }
            }
            if (tk.optString("status") != "closed") {
                OutlinedTextField(reply, { reply = it }, label = { Text("توضیحِ بیشتر…") }, minLines = 2, maxLines = 8, modifier = Modifier.fillMaxWidth(),
                    trailingIcon = { SpeechButton({ reply = appendSpeech(reply, it) }) })
                if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(enabled = reply.trim().length >= 2, modifier = Modifier.weight(1f), onClick = {
                        sending = true
                        scope.launch {
                            try { t = SupportApi.call(ctx, "POST", "/v1/tickets/$id/reply", JSONObject().put("body", reply)); reply = "" }
                            catch (e: Exception) { Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show() } finally { sending = false }
                        }
                    }) { Text("ارسال") }
                    OutlinedButton(modifier = Modifier.weight(1f), onClick = {
                        scope.launch { runCatching { t = SupportApi.call(ctx, "POST", "/v1/tickets/$id/close") }.onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show() } }
                    }) { Text("بستنِ درخواست") }
                }
            }
        }
    }
}
