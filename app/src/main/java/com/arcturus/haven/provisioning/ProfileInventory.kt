package com.arcturus.haven.provisioning

internal object ProfileInventory {
    private val usersHeader = Regex("""(\d+) users?:""")
    private val userRow = Regex("""(\d+): id=(\d+), name=.*?(?:, type=([^,\s]+))?, flags=(.*)""")
    private val parent = Regex("""\(parentId=(\d+)\)""")
    private val ownerRow = Regex("""User\s+(\d+): admin=([^,\s]+)(.*)""")

    data class User(val id: Int, val type: String, val parentId: Int?, val flags: String) {
        val isManagedProfile get() = if (type.isBlank()) {
            // Android 12 prints the managed-profile flag without a user type field.
            "MANAGED_PROFILE" in flags.substringBefore(' ').split('|')
        } else {
            type.removePrefix("android.os.usertype.") == "profile.MANAGED"
        }
        val isUnavailable get() = "(partial)" in flags || "(pre-created)" in flags || "(removing)" in flags
    }

    fun parseUsers(output: String): List<User> {
        val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val count = usersHeader.matchEntire(lines.firstOrNull().orEmpty())?.groupValues?.get(1)?.toIntOrNull()
        require(count != null && count > 0 && lines.size == count + 1)
        val users = lines.drop(1).mapIndexed { position, line ->
            val match = requireNotNull(userRow.matchEntire(line))
            val (index, id, type, flags) = match.destructured
            require(index.toInt() == position)
            User(id.toInt(), type, parent.find(flags)?.groupValues?.get(1)?.toInt(), flags)
        }
        require(users.map(User::id).distinct().size == users.size && users.any { it.id == 0 })
        return users
    }

    fun parseOwners(output: String): Map<Int, String> {
        val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        if (lines.size == 1 && lines[0] in setOf("no owners", "0 owners:")) return emptyMap()
        val count = Regex("""(\d+) owners?:""").matchEntire(lines.firstOrNull().orEmpty())
            ?.groupValues?.get(1)?.toIntOrNull()
        require(count != null && lines.size == count + 1)
        val entries = lines.drop(1).associate { line ->
            val match = requireNotNull(ownerRow.matchEntire(line))
            match.groupValues[1].toInt() to match.groupValues[2]
        }
        require(entries.size == count)
        return entries
    }
}
