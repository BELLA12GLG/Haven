package com.arcturus.haven.provisioning

internal object WorkBackgroundPolicy {
    const val STOP = 1
    const val WATCH = 2
    const val CACHE = 4
    const val PROFILE_UNAVAILABLE = -1
    const val INVENTORY_UNAVAILABLE = -2
    const val COMMANDS_UNAVAILABLE = -3
    const val USER_CHECK_FAILED = -4
    const val USER_LIST_UNAVAILABLE = -5
    const val OWNER_LIST_UNAVAILABLE = -6
    const val OWNER_NOT_HAVES = -7
    const val ACTIVITY_HELP_UNAVAILABLE = -8
    const val UID_QUERY_FAILED = -9
    const val UID_OUTPUT_INVALID = -10

    private val uidStateOutput = Regex("""-?\d+\s+\(([A-Z_]+)\)""")

    private const val UID_RANGE = 100_000
    private val packageName = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")
    private val packageUid = Regex("""package:(\S+)\s+uid:(\d+)""")
    private val uidEvent = Regex("""(\d+) (?:procstate\s+(\S+)\s+seq\s+\d+(?:\s+.*)?|gone(?: disabled)?)""")

    val cacheStates = setOf("CACHED_ACTIVITY", "CACHED_ACTIVITY_CLIENT", "CACHED_RECENT", "CACHED_EMPTY")
    val backgroundStates = cacheStates + setOf("FOREGROUND_SERVICE", "SERVICE", "RECEIVER", "LAST_ACTIVITY")
    val lockStates = backgroundStates + setOf("TOP", "BOUND_TOP", "TOP_SLEEPING",
        "BOUND_FOREGROUND_SERVICE", "IMPORTANT_FOREGROUND", "IMPORTANT_BACKGROUND",
        "TRANSIENT_BACKGROUND")

    @JvmStatic
    fun isAutomationPackage(name: String, uid: Int): Boolean =
        packageName.matches(name) && uid % UID_RANGE in 10_000..19_999

    fun uidState(output: String): String? = uidStateOutput.matchEntire(output.trim())?.groupValues?.get(1)

    fun listsCommand(help: String, name: String): Boolean =
        help.lineSequence().any { it.trimStart().takeWhile { char -> !char.isWhitespace() } == name }

    // Some Android builds print the full activity help and exit with 255.
    fun acceptsActivityHelpExit(exitCode: Int) = exitCode == 0 || exitCode == 255

    fun capabilities(help: String?, stateProbe: () -> String?, freezerSupported: () -> Boolean): Int {
        if (help.isNullOrBlank()) return ACTIVITY_HELP_UNAVAILABLE
        if (!listsCommand(help, "force-stop")) return COMMANDS_UNAVAILABLE
        val state = stateProbe() ?: return UID_QUERY_FAILED
        if (uidState(state) == null) return UID_OUTPUT_INVALID
        if (!listsCommand(help, "watch-uids")) return STOP
        val cache = listsCommand(help, "freeze") && freezerSupported()
        return STOP or WATCH or (if (cache) CACHE else 0)
    }

    fun backgroundTargets(selected: Set<String>, allow: Set<String>): Set<String> = selected - allow

    fun targets(installed: Set<String>, allow: Set<String>, deny: Set<String>, all: Boolean): Set<String> =
        (if (all) installed else installed.intersect(deny)) - allow

    fun inventory(user: Int, haven: String, all: String, thirdParty: String): Map<String, Int> {
        require(user > 0)
        fun parse(output: String) = output.lineSequence().filter(String::isNotBlank).map { line ->
            val match = requireNotNull(packageUid.matchEntire(line.trim()))
            val (name, rawUid) = match.destructured
            val uid = rawUid.toInt()
            require(uid / UID_RANGE == user)
            name to uid
        }.toList()
        val installed = parse(all)
        val byName = installed.toMap()
        check(haven in byName && byName.size == installed.size)
        val uidCounts = installed.groupingBy { it.second }.eachCount()
        return parse(thirdParty).filter { (name, uid) ->
            name != haven && isAutomationPackage(name, uid) &&
                uid == byName[name] && uidCounts[uid] == 1
        }.toMap()
    }

    enum class Visibility { VISIBLE, BACKGROUND, UNKNOWN }

    fun visibilityEvent(line: String): Pair<Int, Visibility>? {
        val match = uidEvent.matchEntire(line.trim()) ?: return null
        val uid = match.groupValues[1].toIntOrNull() ?: return null
        val state = when (match.groupValues[2]) {
            "TOP", "BTOP", "IMPF", "2", "3", "6" -> Visibility.VISIBLE
            "FGS", "SVC", "RCVR", "LAST", "CAC", "CACC", "CRE", "CEM", "4", "10", "11", "15", "16", "17", "18", "19" ->
                Visibility.BACKGROUND
            else -> Visibility.UNKNOWN
        }
        return uid to state
    }

    class Transition {
        private var visible = false
        var ticket = 0L
            private set

        fun observe(state: Visibility, next: () -> Long): Boolean = when (state) {
            Visibility.VISIBLE -> {
                visible = true
                ticket = 0
                true
            }
            Visibility.BACKGROUND -> {
                if (visible) ticket = next()
                val changed = visible
                visible = false
                changed
            }
            Visibility.UNKNOWN -> {
                val changed = visible || ticket != 0L
                visible = false
                ticket = 0
                changed
            }
        }
    }
}
