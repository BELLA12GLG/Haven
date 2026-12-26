package com.arcturus.haven.provisioning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileInventoryTest {
    @Test
    fun detectsManagedProfileWithoutConfusingCloneProfile() {
        val users = ProfileInventory.parseUsers(
            """
            3 users:

            0: id=0, name=Owner, type=full.SYSTEM, flags=ADMIN|SYSTEM (running) (current)
            1: id=10, name=Work, type=profile.MANAGED, flags=PROFILE (parentId=0) (running)
            2: id=11, name=Cloned apps, type=profile.CLONE, flags=PROFILE (parentId=0)
            """.trimIndent(),
        )
        assertEquals(10, users.single { it.isManagedProfile && it.parentId == 0 }.id)
        assertFalse(users.last().isManagedProfile)
    }

    @Test
    fun recognizesAndroid12ManagedUserFlags() {
        val users = ProfileInventory.parseUsers(
            """
            2 users:
            0: id=0, name=Owner, flags=ADMIN|SYSTEM (current)
            1: id=10, name=Work, flags=MANAGED_PROFILE (parentId=0) (running)
            """.trimIndent(),
        )
        assertFalse(users.first().isManagedProfile)
        assertEquals(10, users.single { it.isManagedProfile && it.parentId == 0 }.id)
    }

    @Test
    fun keepsPartialProfilesVisibleForFailSafeHandling() {
        val users = ProfileInventory.parseUsers(
            """
            2 users:
            0: id=0, name=Owner, type=full.SYSTEM, flags=SYSTEM
            1: id=10, name=Work, type=profile.MANAGED, flags=PROFILE (parentId=0) (partial)
            """.trimIndent(),
        )
        assertTrue(users.last().isUnavailable)
    }

    @Test
    fun rejectsUnrecognizedOrTruncatedUserListing() {
        assertThrows(IllegalArgumentException::class.java) {
            ProfileInventory.parseUsers("Users:\n\tUserInfo{0:Owner:13} running")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProfileInventory.parseUsers("2 users:\n0: id=0, name=Owner, type=full.SYSTEM, flags=SYSTEM")
        }
    }

    @Test
    fun crossChecksBasicListingWithAndroidUserDiagnostics() {
        val basic = """
            Users:
              UserInfo{0:Owner:4c13} running
              UserInfo{10:Work:1030} running
              UserInfo{11:Clone:1030}
        """.trimIndent()
        val dump = """
            Current user: 0
            Users:
              UserInfo{0:Owner:4c13} serialNo=0 isPrimary=true
                Type: android.os.usertype.full.SYSTEM
              UserInfo{10:Work:1030} serialNo=10 isPrimary=false parentId=0
                Type: android.os.usertype.profile.MANAGED
              UserInfo{11:Clone:1030} serialNo=11 isPrimary=false parentId=0
                Type: android.os.usertype.profile.CLONE
            Device owner id: -10000
        """.trimIndent()
        val users = ProfileInventory.parseUserDump(basic, dump)
        assertEquals(10, users.single { it.isManagedProfile && it.parentId == 0 }.id)
        assertFalse(users.last().isManagedProfile)
        assertThrows(IllegalArgumentException::class.java) {
            ProfileInventory.parseUserDump(basic, dump.replace("UserInfo{11:Clone", "UserInfo{12:Clone"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProfileInventory.parseUserDump(basic, dump.replace("Type: android.os.usertype.profile.MANAGED", "State: running"))
        }
    }

    @Test
    fun detectsWhenVerboseInventoryNeedsMoreProfileMetadata() {
        val users = ProfileInventory.parseUsers(
            """
            4 users:
            0: id=0, name=Owner, type=full.SYSTEM, flags=SYSTEM
            1: id=10, name=Work, type=profile.MANAGED, flags=PROFILE
            2: id=11, name=Clone, type=profile.CLONE, flags=PROFILE
            3: id=12, name=Vendor profile, flags=PROFILE (parentId=0)
            """.trimIndent(),
        )
        assertEquals(listOf(10, 12), users.filter(ProfileInventory.User::needsDiagnostics).map { it.id })
    }

    @Test
    fun retainsUnavailableProfilesWhetherTheBasicListingIncludesThemOrNot() {
        val basic = "Users:\n  UserInfo{0:Owner:4c13} running"
        val dump = """
            Users:
              UserInfo{0:Owner:4c13} running
                Type: android.os.usertype.full.SYSTEM
              UserInfo{10:Work:1030} <removing>
                Type: android.os.usertype.profile.MANAGED
                profileGroupId: 0
            """.trimIndent()
        val hidden = ProfileInventory.parseUserDump(basic, dump)
        val listed = ProfileInventory.parseUserDump(basic + "\n  UserInfo{10:Work:1030}", dump)
        assertEquals(hidden, listed)
        assertTrue(listed.last().isUnavailable)
        assertEquals(0, listed.last().parentId)
    }

    @Test
    fun identifiesHaveSOwnerFromReportedDeviceOutput() {
        val users = ProfileInventory.parseUsers(
            """
            2 users:

            0: id=0, name=机主, type=full.SYSTEM, flags=ADMIN|FULL|INITIALIZED|MAIN|PRIMARY|SYSTEM (running) (current) (visible)
            1: id=25, name=HaveS, type=profile.MANAGED, flags=INITIALIZED|MANAGED_PROFILE|PROFILE (parentId=0) (running) (profile-owner) (visible)
            """.trimIndent(),
        )
        val profile = users.single { it.isManagedProfile && it.parentId == 0 }
        assertEquals(25, profile.id)
        assertFalse(profile.isUnavailable)
        assertFalse(profile.needsDiagnostics)

        val owners = ProfileInventory.parseOwners(
            """
            2 owners:
            User 25: admin=com.arcturus.haven/.receivers.HavenDeviceAdminReceiver,ProfileOwner
            User 25: admin=com.arcturus.haven/.receivers.HavenDeviceAdminReceiver,ManagedProfileOwner(parentUserId=0)
            """.trimIndent(),
        )
        assertEquals(
            mapOf(profile.id to ProfileInventory.Owner("com.arcturus.haven/.receivers.HavenDeviceAdminReceiver", true)),
            owners,
        )
    }

    @Test
    fun recognizesProfileOwnerAlongsideManagedProfileAdminRows() {
        val report = """
            4 owners:
            User  0: admin=com.example.device/.Admin,DeviceOwner,Affiliated
            User 10: admin=com.arcturus.haven/.receivers.HavenDeviceAdminReceiver,ProfileOwner
            User 10: admin=com.arcturus.haven/.receivers.HavenDeviceAdminReceiver,ManagedProfileOwner(parentUserId=0)
            User 10: admin=com.example.other/.Admin,ManagedProfileOwner(parentUserId=0)
        """.trimIndent()
        assertEquals(
            mapOf(
                0 to ProfileInventory.Owner("com.example.device/.Admin", false),
                10 to ProfileInventory.Owner("com.arcturus.haven/.receivers.HavenDeviceAdminReceiver", true),
            ),
            ProfileInventory.parseOwners(report),
        )
    }

    @Test
    fun keepsForeignProfileOwnerWhenHaveSIsOnlyAnActiveAdmin() {
        val report = """
            2 owners:
            User 10: admin=com.arcturus.haven/.receivers.HavenDeviceAdminReceiver,ManagedProfileOwner(parentUserId=0)
            User 10: admin=com.example.other/.Admin,ProfileOwner
        """.trimIndent()
        assertEquals(mapOf(10 to ProfileInventory.Owner("com.example.other/.Admin", true)), ProfileInventory.parseOwners(report))
    }

    @Test
    fun rejectsAuxiliaryAdminsWithoutAConfirmedOwnerAndConflictingOwners() {
        assertThrows(IllegalArgumentException::class.java) {
            ProfileInventory.parseOwners("1 owner:\nUser 10: admin=com.example/.Admin,ManagedProfileOwner(parentUserId=0)")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProfileInventory.parseOwners(
                """
                2 owners:
                User 10: admin=com.example.first/.Admin,ProfileOwner
                User 10: admin=com.example.second/.Admin,ProfileOwner
                """.trimIndent(),
            )
        }
    }

    @Test
    fun identifiesOwnerAndRejectsMalformedList() {
        assertEquals(emptyMap<Int, ProfileInventory.Owner>(), ProfileInventory.parseOwners("no owners"))
        assertEquals(
            mapOf(12 to ProfileInventory.Owner("com.example/.Admin", true)),
            ProfileInventory.parseOwners("1 owner:\nUser 12: admin=com.example/.Admin,ProfileOwner"),
        )
        assertThrows(IllegalArgumentException::class.java) { ProfileInventory.parseOwners("about: no owners") }
    }
}
