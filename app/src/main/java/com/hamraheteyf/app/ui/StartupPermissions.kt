package com.hamraheteyf.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * At every app start, ask for every permission the app needs that is still missing (user 1405/09/06):
 * notifications, microphone (voice notes, calls, speech-to-text); then the two special settings that ringing
 * calls and reliable notifications depend on — full-screen call screen (Android 14+) and «no battery limits».
 * Each special setting is asked at most once a day, so a refusal doesn't turn into a nag on every launch.
 */
@SuppressLint("BatteryLife")
@Composable
fun StartupPermissions() {
    val ctx = LocalContext.current
    var step by remember { mutableIntStateOf(0) }       // 0 runtime → 1 full-screen → 2 battery → 3 done
    val runtime = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.RECORD_AUDIO)
        }.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { step = 1 }
    LaunchedEffect(Unit) { if (runtime.isNotEmpty()) launcher.launch(runtime.toTypedArray()) else step = 1 }

    val prefs = remember { ctx.getSharedPreferences("hamrah_perms", Context.MODE_PRIVATE) }
    fun dueToday(key: String): Boolean = System.currentTimeMillis() - prefs.getLong(key, 0L) > 20 * 3600_000L
    fun asked(key: String) = prefs.edit().putLong(key, System.currentTimeMillis()).apply()

    val nm = ctx.getSystemService(NotificationManager::class.java)
    val needFsi = Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent()
    val pm = ctx.getSystemService(PowerManager::class.java)
    val needBattery = !pm.isIgnoringBatteryOptimizations(ctx.packageName)

    LaunchedEffect(step) {
        if (step == 1 && !(needFsi && dueToday("fsi"))) step = 2
        if (step == 2 && !(needBattery && dueToday("battery"))) step = 3
    }
    when (step) {
        1 -> AlertDialog(
            onDismissRequest = { asked("fsi"); step = 2 },
            title = { Text("نمایشِ تماسِ ورودی") },
            text = { Text("برای اینکه تماسِ متخصص یا مربی حتی وقتی گوشی قفل است روی صفحه بیاید، در صفحهٔ بعد اجازهٔ «اعلان‌های تمام‌صفحه» را روشن کنید.") },
            confirmButton = { TextButton(onClick = {
                asked("fsi"); step = 2
                if (Build.VERSION.SDK_INT >= 34) runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }) { Text("باشه") } },
            dismissButton = { TextButton(onClick = { asked("fsi"); step = 2 }) { Text("بعداً") } },
        )
        2 -> AlertDialog(
            onDismissRequest = { asked("battery"); step = 3 },
            title = { Text("اعلان‌ها بی‌وقفه برسند") },
            text = { Text("تا پیام‌ها، تماس‌ها و یادآورها با تأخیر نرسند، اجازه دهید «همراهِ طیف» در پس‌زمینه محدود نشود.") },
            confirmButton = { TextButton(onClick = {
                asked("battery"); step = 3
                runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) { Text("باشه") } },
            dismissButton = { TextButton(onClick = { asked("battery"); step = 3 }) { Text("بعداً") } },
        )
    }
}
