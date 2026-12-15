package dev.awake

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Notification buttons open this invisible activity instead of reaching the service directly: opening an activity is
 * what makes Android close the notification shade after a tap. It hands the button on to the service and is gone at once.
 */
class NotifActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.action?.let { a ->
            runCatching { startService(Intent(this, AwakeService::class.java).setAction(a)) }
        }
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }
}
