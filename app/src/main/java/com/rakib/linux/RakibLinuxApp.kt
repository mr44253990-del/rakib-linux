package com.rakib.linux

import android.app.Application
import androidx.room.Room
import com.rakib.linux.data.AppDatabase
import com.rakib.linux.data.PreferencesManager
import com.rakib.linux.engine.ProotManager
import com.rakib.linux.engine.VncManager
import kotlin.concurrent.thread

class RakibLinuxApp : Application() {

    val db: AppDatabase by lazy {
        Room.databaseBuilder(this, AppDatabase::class.java, "rakib_linux.db").build()
    }
    val prefs: PreferencesManager by lazy { PreferencesManager(this) }
    val prootManager: ProotManager by lazy { ProotManager(this) }
    val vncManager: VncManager by lazy { VncManager(prootManager) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Extract the bundled proot binary + libs off the main thread.
        thread(name = "proot-setup", isDaemon = true) {
            prootManager.ensureProotInstalled()
        }
    }

    companion object {
        lateinit var instance: RakibLinuxApp
            private set
    }
}
