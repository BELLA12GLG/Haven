package com.arcturus.haven.provisioning

internal object ProfileInventory {
    private val usersHeader = Regex("""(\d+) users?:""")
    private val userRow = Regex("""(\d+): id=(\d+), name=.*?(?:, type=([^,\s]+))?, flags=(.*)""")
    private val parent = Regex("""\(parentId=(\d+)\)""")
    private val summaryRow = Regex("""UserInfo\{(\d+):.*:[\da-fA-F]+\}(.*)""")
    private val dumpParent = Regex("""(?:\bparentId=|\bprofileGroupId:\s*)(\d+)""")
    private val ownerRow = Regex(
        """User\s+(\d+):\s+admin=([^,\s/]+/[^,\s/]+),(DeviceOwner|ProfileOwner|ManagedProfileOwner\(parentUserId=\d+\))(?:,Affiliated)?""",
    )

    data class User(val id: Int, val type: String, val parentId: Int?, val flags: String) {
        val isManagedProfile get() = if (type.isBlank()) {
            // Android 12 prints the managed-profile flag without a user type field.
            "MANAGED_PROFILE" in flags.substringBefore(' ').split('|')
        } else {
            type.removePrefix("android.os.usertype.") == "profile.MANAGED"
        }
        val isUnavailable get() = listOf("partial", "pre-created", "removing")
            .any { "($it)" in flags || "<$it>" in flags }

        val needsDiagnostics get() =
            (isManagedProfile && parentId == null) ||
                (type.isBlank() && !isManagedProfile && "PROFILE" in flags.substringBefore(' ').split('|'))
    }

    fun parseUsers(output: String): List<User> {
        val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val count = usersHeader.matchEntire(lines.firstOrNull().orEmpty())?.groupValues?.get(1)?.toIntOrNull()
        require(count != null && count > 0 && lines.size == count + 1) { "Unexpected verbose user list" }
        val users = lines.drop(1).mapIndexed { position, line ->
            val match = requireNotNull(userRow.matchEntire(line)) { "An Android user entry has an unknown format" }
            val (index, id, type, flags) = match.destructured
            require(index.toInt() == position) { "The Android user list is out of sequence" }
            User(id.toInt(), type, parent.find(flags)?.groupValues?.get(1)?.toInt(), flags)
        }
        return verifyUsers(users)
    }

    fun parseUserDump(summary: String, dump: String): List<User> {
        val summaryLines = summary.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        require(summaryLines.firstOrNull() == "Users:") { "Unexpected basic Android user list" }
        val expectedIds = summaryLines.drop(1).map { line ->
            requireNotNull(summaryRow.matchEntire(line)) { "A basic Android user entry has an unknown format" }
                .groupValues[1].toInt()
        }

        val rows = dump.lineSequence().map(String::trimEnd).toList()
        val header = rows.indexOfFirst { it.trim() == "Users:" }
        require(header >= 0) { "Android user diagnostics have no Users section" }
        val indentation = rows[header].indexOfFirst { !it.isWhitespace() }
        val section = rows.drop(header + 1).takeWhile { line ->
            line.isBlank() || line.indexOfFirst { !it.isWhitespace() } > indentation
        }
        val starts = section.indices.filter { summaryRow.matches(section[it].trim()) }
        val users = starts.mapIndexed { index, start ->
            val end = starts.getOrNull(index + 1) ?: section.size
            val (id, attributes) = summaryRow.matchEntire(section[start].trim())!!.destructured
            val details = section.subList(start + 1, end).map(String::trim)
            val type = requireNotNull(details.firstOrNull { it.startsWith("Type:") }
                ?.substringAfter(':')?.trim()?.takeIf(String::isNotEmpty)) {
                "Android user diagnostics omit a user type"
            }
            val parentId = dumpParent.find(attributes)?.groupValues?.get(1)?.toIntOrNull()
                ?: details.firstNotNullOfOrNull { dumpParent.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            User(id.toInt(), type, parentId, attributes)
        }
        val checked = verifyUsers(users)
        val listedIds = expectedIds.toSet()
        require(listedIds.size == expectedIds.size &&
            checked.map(User::id).containsAll(listedIds) &&
            checked.all { it.isUnavailable || it.id in listedIds }) {
            "Android user diagnostics disagree with the current user list"
        }
        return checked
    }

    private fun verifyUsers(users: List<User>): List<User> {
        require(users.map(User::id).distinct().size == users.size && users.any { it.id == 0 }) {
            "Android user listing omits the primary user or contains duplicate IDs"
        }
        return users
    }

    data class Owner(val component: String, val isProfileOwner: Boolean)

    fun parseOwners(output: String): Map<Int, Owner> {
        val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        if (lines.size == 1 && lines[0] in setOf("no owners", "0 owners:")) return emptyMap()
        val count = Regex("""(\d+) owners?:""").matchEntire(lines.firstOrNull().orEmpty())
            ?.groupValues?.get(1)?.toIntOrNull()
        require(count != null && lines.size == count + 1) { "Unexpected Android administrator list" }
        val owners = mutableMapOf<Int, Owner>()
        val managedAdminUsers = mutableSetOf<Int>()
        for (line in lines.drop(1)) {
            val match = requireNotNull(ownerRow.matchEntire(line)) { "An administrator entry has an unknown format" }
            val (rawUser, component, role) = match.destructured
            val user = rawUser.toInt()
            // Android lists each active admin in a managed profile separately from its policy owner.
            if (role.startsWith("ManagedProfileOwner(")) {
                managedAdminUsers.add(user)
            } else {
                require(owners.put(user, Owner(component, role == "ProfileOwner")) == null) { "Android reported conflicting policy owners" }
            }
        }
        require(owners.keys.containsAll(managedAdminUsers)) {
            "Android reports managed-profile administrators without confirming their policy owner"
        }
        return owners
    }
}
