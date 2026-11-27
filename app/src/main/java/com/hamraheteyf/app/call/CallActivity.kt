package com.hamraheteyf.app.call

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hamraheteyf.app.BuildConfig
import com.hamraheteyf.app.R
import com.hamraheteyf.app.net.HamrahApi
import com.hamraheteyf.app.ui.theme.HamrahTheme
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app voice call screen. The screen is native; audio is WebRTC inside a 1×1 WebView running the
 * shared engine served by our server (`api/phone/call.html` + `phone.js`, same as the Amlak app).
 * Specialists/educators may call each other and parents; parents cannot place calls (server-enforced).
 */
class CallActivity : ComponentActivity() {
    companion object {
        @Volatile var active = false
        const val CH_CALL = "hamrah_calls"

        fun dialIntent(c: Context, target: String, name: String): Intent =
            Intent(c, CallActivity::class.java).putExtra("mode", "dial").putExtra("target", target).putExtra("name", name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun incomingIntent(c: Context, callId: String, name: String): Intent =
            Intent(c, CallActivity::class.java).putExtra("mode", "incoming").putExtra("target", callId).putExtra("name", name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun notifId(callId: String) = ("call:" + callId).hashCode()

        /** Ring: a full-screen call notification (works with the app closed); tapping or the screen-on path opens the call UI. */
        fun ring(c: Context, callId: String, name: String) {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH_CALL) == null) {
                val ch = NotificationChannel(CH_CALL, "تماس‌های ورودی", NotificationManager.IMPORTANCE_HIGH)
                ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                ch.enableVibration(true)
                nm.createNotificationChannel(ch)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val open = PendingIntent.getActivity(c, notifId(callId), incomingIntent(c, callId, name), flags)
            val n = NotificationCompat.Builder(c, CH_CALL)
                .setSmallIcon(R.drawable.ic_stat_notify)
                .setContentTitle("تماسِ ورودی")
                .setContentText(name)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setFullScreenIntent(open, true)
                .setContentIntent(open)
                .setOngoing(true)
                .setAutoCancel(true)
                .setTimeoutAfter(45_000)
                .build()
            runCatching { nm.notify(notifId(callId), n) }
        }

        fun base(): String = BuildConfig.API_BASE_URL.removeSuffix("/").removeSuffix("/api")
    }

    private var web: WebView? = null
    private val state = mutableStateOf("idle")
    private val info = mutableStateOf("")
    private val connectedAt = mutableLongStateOf(0L)
    private var mode = ""
    private var target = ""
    private var name = ""
    private var pendingStart = false
    private var ringtone: Ringtone? = null
    private lateinit var api: HamrahApi

    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { if (pendingStart) launchEngine() } else { info.value = "برای تماس، اجازهٔ میکروفون لازم است."; finishSoon() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        active = true
        api = HamrahApi(applicationContext)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        mode = intent.getStringExtra("mode").orEmpty(); target = intent.getStringExtra("target").orEmpty()
        name = intent.getStringExtra("name").orEmpty()
        if (mode == "incoming") {
            getSystemService(NotificationManager::class.java).cancel(notifId(target))
            state.value = "incoming"
            ringtone = runCatching { RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)) }.getOrNull()
            runCatching { ringtone?.play() }
            window.decorView.postDelayed({ if (state.value == "incoming") { info.value = "پاسخ داده نشد"; finishSoon() } }, 45_000)
        } else state.value = "starting"
        setContent { HamrahTheme { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { CallUi() } } }
        if (mode != "incoming") begin()
    }

    private fun stopRing() { runCatching { ringtone?.stop() }; ringtone = null }

    private fun begin() {
        stopRing()
        if (web != null || pendingStart) return
        pendingStart = true
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) launchEngine()
        else micPerm.launch(Manifest.permission.RECORD_AUDIO)
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun launchEngine() {
        pendingStart = false
        getSystemService(AudioManager::class.java).mode = AudioManager.MODE_IN_COMMUNICATION
        state.value = if (mode == "dial") "ringing" else "connecting"
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.addJavascriptInterface(Bridge(), "AndroidCall")
        w.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread { request.grant(request.resources.filter { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }.toTypedArray()) }
            }
        }
        val m = if (mode == "dial") "dial" else "answer"
        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val args = listOf(m, base(), api.token.orEmpty(), target, name).joinToString(",") { JSONObject.quote(it) }
                view?.evaluateJavascript("callGo($args)", null)
            }
        }
        w.loadUrl(base() + "/api/phone/call.html")
        (window.decorView as android.view.ViewGroup).addView(w, android.view.ViewGroup.LayoutParams(1, 1))
        web = w
    }

    inner class Bridge {
        @android.webkit.JavascriptInterface
        fun onState(json: String) {
            val j = runCatching { JSONObject(json) }.getOrNull() ?: return
            runOnUiThread {
                j.optJSONObject("call")?.optString("name")?.takeIf { it.isNotBlank() }?.let { name = it }
                when (j.optString("state")) {
                    "connected" -> { state.value = "connected"; if (connectedAt.longValue == 0L) connectedAt.longValue = System.currentTimeMillis() }
                    "ringing", "connecting" -> state.value = j.optString("state")
                    "busy" -> { info.value = "مخاطب مشغولِ مکالمه است."; finishSoon() }
                    "error", "failed" -> { info.value = j.optString("message").ifBlank { "تماس برقرار نشد." }; finishSoon() }
                    "ended" -> {
                        info.value = when (j.optString("reason")) { "missed" -> "پاسخ داده نشد"; "reject" -> "تماس رد شد"; else -> "تماس تمام شد" }
                        finishSoon()
                    }
                }
            }
        }
    }

    /** Reject without starting the audio engine. */
    private fun reject() {
        stopRing()
        val id = target
        val tok = api.token
        Thread {
            runCatching {
                val c = URL(base() + "/api/phone/calls/$id/signal").openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10000; c.readTimeout = 10000
                c.setRequestProperty("Content-Type", "application/json")
                tok?.let { c.setRequestProperty("Authorization", "Bearer $it") }
                c.outputStream.use { it.write("""{"type":"reject"}""".toByteArray()) }
                c.responseCode; c.disconnect()
            }
        }.start()
        info.value = "تماس رد شد"; finishSoon()
    }

    private fun finishSoon() {
        stopRing()
        state.value = "ended"
        window.decorView.postDelayed({ finish() }, 1500)
    }

    private fun hangup() {
        val w = web
        if (w != null) w.evaluateJavascript("callHangup()", null) else finish()
    }

    override fun onDestroy() {
        stopRing()
        active = false
        runCatching { web?.evaluateJavascript("callHangup()", null) }
        web?.destroy(); web = null
        runCatching { getSystemService(AudioManager::class.java).apply { mode = AudioManager.MODE_NORMAL; @Suppress("DEPRECATION") isSpeakerphoneOn = false } }
        super.onDestroy()
    }

    @Composable
    private fun CallUi() {
        val st by state
        var muted by remember { mutableStateOf(false) }
        var speaker by remember { mutableStateOf(false) }
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(st) { while (st == "connected") { now = System.currentTimeMillis(); delay(1000) } }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF0B5D55), Color(0xFF0E6E62), Color(0xFF15897A))))) {
            Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(90.dp))
                Box(Modifier.size(112.dp).background(Color.White.copy(alpha = .14f), CircleShape), contentAlignment = Alignment.Center) {
                    Text(name.take(1).ifBlank { "☎" }, color = Color.White, fontSize = 44.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(18.dp))
                Text(name.ifBlank { "کاربر" }, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                val label = when (st) {
                    "incoming" -> "تماسِ ورودی…"; "starting", "ringing" -> "در حالِ زنگ خوردن…"; "connecting" -> "در حالِ وصل شدن…"
                    "connected" -> { val sec = ((now - connectedAt.longValue) / 1000).coerceAtLeast(0); "%02d:%02d".format(sec / 60, sec % 60).map { if (it in '0'..'9') '۰' + (it - '0') else it }.joinToString("") }
                    "ended" -> info.value
                    else -> ""
                }
                Text(label, color = Color.White.copy(alpha = .88f), fontSize = 18.sp)
                Spacer(Modifier.weight(1f))
                if (st == "incoming") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        RoundBtn(Icons.Filled.CallEnd, "رد", Color(0xFFD64545)) { reject() }
                        RoundBtn(Icons.Filled.Call, "پاسخ", Color(0xFF2EAD5B)) { begin() }
                    }
                } else if (st != "ended") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        RoundBtn(if (muted) Icons.Filled.MicOff else Icons.Filled.Mic, if (muted) "وصلِ میکروفون" else "بی‌صدا", Color.White.copy(alpha = if (muted) .35f else .18f)) {
                            muted = !muted; web?.evaluateJavascript("callMute(${muted})", null)
                        }
                        RoundBtn(Icons.Filled.CallEnd, "قطع", Color(0xFFD64545)) { hangup() }
                        RoundBtn(Icons.Filled.VolumeUp, "بلندگو", Color.White.copy(alpha = if (speaker) .35f else .18f)) {
                            speaker = !speaker
                            @Suppress("DEPRECATION")
                            getSystemService(AudioManager::class.java).isSpeakerphoneOn = speaker
                        }
                    }
                }
                Spacer(Modifier.height(48.dp))
            }
        }
    }

    @Composable
    private fun RoundBtn(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, bg: Color, onClick: () -> Unit) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            FilledIconButton(onClick = onClick, modifier = Modifier.size(68.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = bg, contentColor = Color.White)) { Icon(icon, label, Modifier.size(30.dp)) }
            Spacer(Modifier.height(6.dp))
            Text(label, color = Color.White, fontSize = 13.sp)
        }
    }
}
