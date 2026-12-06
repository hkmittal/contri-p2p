package app.contri

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class ContriApp : Application() {
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(Store.CHANNEL, "Entries to review", NotificationManager.IMPORTANCE_HIGH),
        )
        Store.init(this)
    }
}
