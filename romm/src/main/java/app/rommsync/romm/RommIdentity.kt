package app.rommsync.romm

/**
 * Which app is talking to RomM: its name goes into RomM's device sign-in, the devices it
 * registers and the messages users see. Set once when the app starts.
 */
object RommIdentity {
    @Volatile var name: String = "RomM Sync"
    @Volatile var version: String = "0.1"
    /** Permissions this app asks RomM for beyond those every app here needs ([RommClient.SCOPES]). */
    @Volatile var extraScopes: List<String> = emptyList()
    /** Permissions of [RommClient.SCOPES] this app does without until it asks for them. */
    @Volatile var leftOut: Set<String> = emptySet()
    /** What a device sign-in started now asks for. */
    val scopes: List<String> get() = (RommClient.SCOPES + extraScopes).distinct() - leftOut
    val userAgent: String get() = "$name/$version (RomM client)"
}
