package dev.blazskufca.railyard

import android.app.Application
import dev.blazskufca.railyard.bridge.FolderAccess
import dev.blazskufca.railyard.bridge.SafBridge
import dev.blazskufca.railyard.service.RailyardEngine

class RailyardApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FolderAccess.init(this)
        SafBridge.init(this)
        RailyardEngine.init(this)
    }
}
