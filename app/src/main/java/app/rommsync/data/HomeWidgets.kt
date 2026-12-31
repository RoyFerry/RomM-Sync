package app.rommsync.data

/** The widgets Home can open with, in the order they have until the user makes another. */
enum class HomeWidget(val label: String, val about: String) {
    RANDOM("Random pick", "A different game each day"),
    ANNIVERSARIES("Anniversaries", "Games released on this day. Hidden when there are none."),
    LIBRARY("Library", "Your games on RomM and here"),
    SAVES("Saves", "Save sync status"),
    SERVER("Server", "RomM's size and status"),
}

/** Home's widgets: all of them in [order], and which are [hidden]. [own] once the user has moved one: until then Saves goes first when it needs them. */
data class HomeWidgets(val order: List<HomeWidget> = HomeWidget.entries, val hidden: Set<HomeWidget> = emptySet(), val own: Boolean = false) {
    /** Those to show, with Saves first if [savesFirst] and the order isn't the user's own. */
    fun shown(savesFirst: Boolean): List<HomeWidget> =
        order.filter { it !in hidden }.let { l -> if (savesFirst && !own) l.sortedBy { it != HomeWidget.SAVES } else l }

    fun moved(w: HomeWidget, by: Int): HomeWidgets {
        val from = order.indexOf(w)
        val to = from + by
        return if (to !in order.indices) this else copy(order = order.toMutableList().apply { add(to, removeAt(from)) }, own = true)
    }

    fun shows(w: HomeWidget, on: Boolean): HomeWidgets = copy(hidden = if (on) hidden - w else hidden + w)

    companion object {
        /** As kept in the settings. A widget not named there, being newer, goes at the end; one no longer known is dropped. */
        fun of(order: String?, hidden: Set<String>): HomeWidgets {
            val known = HomeWidget.entries.associateBy { it.name }
            val named = order?.split(',')?.mapNotNull { known[it] }?.distinct()
            return HomeWidgets(if (named == null) HomeWidget.entries else named + (HomeWidget.entries - named.toSet()), hidden.mapNotNull { known[it] }.toSet(), own = named != null)
        }
    }
}
