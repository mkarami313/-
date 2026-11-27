package com.hamraheteyf.app

import android.app.Application
import com.hamraheteyf.app.di.AppContainer
import com.hamraheteyf.app.di.createAppContainer

/** Holds the process-wide [AppContainer] so repositories (and the demo store) survive config changes. */
class HamrahApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = createAppContainer(this)
        // Push fallback (15-min poll) + retry the FCM token registration on every start: from Iran the first
        // token request often fails, which used to leave a user without push until the next sign-in.
        runCatching { com.hamraheteyf.app.push.NotificationPoller.schedule(this) }
        container.serverApi?.let { api -> if (api.token != null) com.hamraheteyf.app.push.PushRegistration.register(api) }
    }
}
