package app.rommsync

import android.app.Application
import app.rommsync.data.App
import app.rommsync.work.PlayWatcher
import app.rommsync.ui.Pictures
import app.rommsync.work.SaveWatcher
import app.rommsync.work.SyncWorker
import app.rommsync.work.WorkService

class RommSyncApp : Application() {
    override fun onCreate() {
        super.onCreate()
        App.init(this)
        WorkService.follow(this, App.jobs, App.watching, App.tracking)
        SaveWatcher.follow(this, App.watching)
        PlayWatcher.follow(this, App.tracking)
        SyncWorker.follow(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) { Pictures.hidden(level); app.rommsync.ui.forgetIcons() }
    }
}
