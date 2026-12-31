package app.rommsync.romm

/**
 * The labels of the romm module's Jobs. They name the kind of work, always the same way, so a UI can
 * pick Jobs out by them; which game or platform a Job is about is its [app.rommsync.jobs.JobInfo.subject].
 */
object RommJobs {
    const val COMPARE = "Comparing with RomM"
    /** Reading games to see whether they're the same as RomM's. */
    const val CHECK = "Checking files against RomM"
    const val PULL = "Pulling from RomM"
    const val PUSH = "Pushing to RomM"
    const val PATCH = "Patching with RomM"
    const val ADD_PLATFORM = "Adding a platform to RomM"
    const val SYNC_SAVES = SaveSync.LABEL
    const val SYNC_STATES = StateSync.LABEL
    const val PREVIEW_SYNC = "Previewing a save sync"
    const val SETTLE_SAVE = "Settling a save conflict"
    const val SETTLE_STATE = "Settling a save state conflict"

    /** Why work begun with one RomM stopped once the app was connected to another. */
    const val CONNECTION_CHANGED = "The RomM connection changed"
}
