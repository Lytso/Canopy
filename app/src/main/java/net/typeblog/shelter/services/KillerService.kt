package net.typeblog.shelter.services

import android.app.Service
import android.content.Intent
import android.os.IBinder
import net.typeblog.shelter.util.Utility

class KillerService : Service() {
    private var serviceMain: IShelterService? = null
    private var serviceWork: IShelterService? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val extras = intent?.getBundleExtra("extra")
        if (extras != null) {
            serviceMain = IShelterService.Stub.asInterface(extras.getBinder("main"))
            serviceWork = IShelterService.Stub.asInterface(extras.getBinder("work"))
        }
        return START_REDELIVER_INTENT
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            killEverything()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        killEverything()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        killEverything()
    }

    private fun killEverything() {
        Utility.killShelterServices(serviceMain, serviceWork)
        stopSelf()
    }
}
