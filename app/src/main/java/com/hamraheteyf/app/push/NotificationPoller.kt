package com.hamraheteyf.app.push

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.hamraheteyf.app.BuildConfig
import com.hamraheteyf.app.net.HamrahApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Fallback for phones where FCM doesn't deliver (no Google services, or the token never registered from Iran):
 * every 15 minutes pull the newest notifications and show the unread ones (same as the Amlak app).
 * PushNotifier dedupes on the notification id, so an FCM push and this poll never show the same one twice.
 */
class NotificationPoller(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext
        val tok = HamrahApi(c).token ?: return@withContext Result.success()
        val prefs = c.getSharedPreferences("hamrah_poll", Context.MODE_PRIVATE)
        val since = prefs.getLong("since", 0L).let { if (it == 0L) System.currentTimeMillis() - 3600_000L else it }
        runCatching {
            val conn = (URL(BuildConfig.API_BASE_URL + "notifications").openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 20000; setRequestProperty("Authorization", "Bearer $tok")
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val arr = JSONObject(text).optJSONArray("notifications") ?: return@runCatching
            var newest = since
            for (i in arr.length() - 1 downTo 0) {
                val n = arr.getJSONObject(i)
                val at = n.optLong("createdAt")
                if (at <= since || n.optBoolean("read")) continue
                PushNotifier.show(c, n.optString("id"), n.optString("title"), n.optString("body"), n.optString("type"), n.optString("relatedId").ifBlank { null })
                if (at > newest) newest = at
            }
            prefs.edit().putLong("since", maxOf(newest, since)).apply()
        }
        Result.success()
    }

    companion object {
        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<NotificationPoller>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("hamrah-notif-poll", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
