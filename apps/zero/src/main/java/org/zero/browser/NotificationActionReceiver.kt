package org.zero.browser

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.wpewebkit.wpeview.WPENotification
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_DISMISS) {
            dismiss(intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0))
        }
    }

    companion object {
        const val ACTION_DISMISS = "org.zero.browser.NOTIFICATION_DISMISS"
        const val EXTRA_NOTIFICATION_ID = "zero_notification_id"
        const val EXTRA_NOTIFICATION_URL = "zero_notification_url"

        private val nextId = AtomicInteger(2000)
        private val activeNotifications =
            ConcurrentHashMap<Int, WPENotification>()

        fun register(notification: WPENotification): Int {
            val replaced = notification.replaced
            val id = if (replaced != null) {
                remove(replaced) ?: nextId.getAndIncrement()
            } else {
                nextId.getAndIncrement()
            }

            activeNotifications[id] = notification
            return id
        }

        fun click(id: Int) {
            activeNotifications.remove(id)?.click()
        }

        fun dismiss(id: Int) {
            activeNotifications.remove(id)?.close()
        }

        fun remove(notification: WPENotification): Int? {
            val entry = activeNotifications.entries.firstOrNull {
                it.value === notification
            } ?: return null

            activeNotifications.remove(entry.key, notification)
            return entry.key
        }
    }
}
