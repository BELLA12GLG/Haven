package com.arcturus.haven.provisioning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkBackgroundPolicyTest {
    @Test
    fun acceptsDeviceHelpExit255OnlyWithRecognizedCommandsAndAValidStateProbe() {
        val help = """
            freeze [--sticky] <processname> [--user <USER_ID>]
            force-stop [--user <USER_ID> | all | current] <PACKAGE>
            watch-uids [--oom <uid>] [--mask <capabilities integer>]
            get-uid-state <UID>
        """.trimIndent()
        assertTrue(WorkBackgroundPolicy.acceptsActivityHelpExit(0))
        assertTrue(WorkBackgroundPolicy.acceptsActivityHelpExit(255))
        assertFalse(WorkBackgroundPolicy.acceptsActivityHelpExit(127))
        assertEquals(WorkBackgroundPolicy.STOP or WorkBackgroundPolicy.WATCH,
            WorkBackgroundPolicy.capabilities(help, { "19 (CACHED_EMPTY)" }) { false })
        assertEquals(WorkBackgroundPolicy.ACTIVITY_HELP_UNAVAILABLE,
            WorkBackgroundPolicy.capabilities(" ", { error("Must not probe UID state") }) { false })
        assertEquals(WorkBackgroundPolicy.COMMANDS_UNAVAILABLE,
            WorkBackgroundPolicy.capabilities("Error: permission denied", { error("Must not probe UID state") }) { false })
        assertEquals(WorkBackgroundPolicy.UID_QUERY_FAILED,
            WorkBackgroundPolicy.capabilities(help, { null }) { false })
    }

    @Test
    fun trustsTheReadOnlyStateProbeEvenWhenVendorHelpOmitsIt() {
        val help = "  force-stop [--user <USER_ID>] <PACKAGE>\n  watch-uids [--oom <uid>]"
        assertEquals(WorkBackgroundPolicy.STOP or WorkBackgroundPolicy.WATCH,
            WorkBackgroundPolicy.capabilities(help, { "20 (NONEXISTENT)" }) { false })
        assertEquals(WorkBackgroundPolicy.UID_OUTPUT_INVALID,
            WorkBackgroundPolicy.capabilities(help, { "Unknown command: get-uid-state" }) { true })
    }

    @Test
    fun keepsLockCleanupAvailableWithoutUidObserverSupport() {
        val help = "  force-stop [--user <USER_ID>] <PACKAGE>"
        assertEquals(WorkBackgroundPolicy.STOP,
            WorkBackgroundPolicy.capabilities(help, { "7 (IMPORTANT_BACKGROUND)" }) { true })
        assertEquals("CACHED_EMPTY", WorkBackgroundPolicy.uidState("19 (CACHED_EMPTY)\n"))
        assertNull(WorkBackgroundPolicy.uidState("Error: permission denied"))
    }

    @Test
    fun freezerRequiresBothTheCommandAndRuntimeSupport() {
        val help = "  force-stop [--user <USER_ID>] <PACKAGE>\n  watch-uids\n  freeze <PID>"
        val base = WorkBackgroundPolicy.STOP or WorkBackgroundPolicy.WATCH
        assertEquals(base, WorkBackgroundPolicy.capabilities(help, { "2 (TOP)" }) { false })
        assertEquals(base or WorkBackgroundPolicy.CACHE,
            WorkBackgroundPolicy.capabilities(help, { "2 (TOP)" }) { true })
    }

    @Test
    fun allowlistWinsAndEmptyDenylistSelectsNothing() {
        val installed = setOf("com.example.one", "com.example.two")
        val allow = setOf("com.example.one")
        assertEquals(setOf("com.example.two"), WorkBackgroundPolicy.targets(installed, allow, installed, false))
        assertEquals(setOf("com.example.two"), WorkBackgroundPolicy.targets(installed, allow, emptySet(), true))
        assertTrue(WorkBackgroundPolicy.targets(installed, allow, emptySet(), false).isEmpty())
    }

    @Test
    fun allowlistOverridesAnExplicitBackgroundTarget() {
        val selected = setOf("com.example.work", "com.example.mail")
        val allow = setOf("com.example.mail", "com.example.other")
        assertEquals(setOf("com.example.work"), WorkBackgroundPolicy.backgroundTargets(selected, allow))
        assertEquals(emptySet<String>(), WorkBackgroundPolicy.backgroundTargets(selected, selected))
        assertEquals(selected, WorkBackgroundPolicy.backgroundTargets(selected, emptySet()))
    }

    @Test
    fun automationEligibilityRejectsSystemUidsAndInvalidPackageNames() {
        assertTrue(WorkBackgroundPolicy.isAutomationPackage("com.example.work", 1010010))
        assertFalse(WorkBackgroundPolicy.isAutomationPackage("com.example.system", 1001000))
        assertFalse(WorkBackgroundPolicy.isAutomationPackage("com.example.bad-name", 1010010))
    }

    @Test
    fun visibleTransitionArmsOneTicketAndReturningClearsIt() {
        val transition = WorkBackgroundPolicy.Transition()
        var sequence = 0L
        fun observe(state: WorkBackgroundPolicy.Visibility) = transition.observe(state) { ++sequence }
        val visible = WorkBackgroundPolicy.Visibility.VISIBLE
        val background = WorkBackgroundPolicy.Visibility.BACKGROUND
        assertFalse(observe(background))
        assertTrue(observe(visible))
        assertTrue(observe(background))
        assertEquals(1L, transition.ticket)
        assertFalse(observe(background))
        assertTrue(observe(visible))
        assertEquals(0L, transition.ticket)
        assertTrue(observe(background))
        assertEquals(2L, transition.ticket)
        assertTrue(observe(WorkBackgroundPolicy.Visibility.UNKNOWN))
        assertEquals(0L, transition.ticket)
    }

    @Test
    fun recognizesAospStateAndIgnoresIdleNoise() {
        assertEquals(1010021 to WorkBackgroundPolicy.Visibility.VISIBLE,
            WorkBackgroundPolicy.visibilityEvent("1010021 procstate TOP  seq 9 capability 7"))
        assertEquals(1010021 to WorkBackgroundPolicy.Visibility.BACKGROUND,
            WorkBackgroundPolicy.visibilityEvent("1010021 procstate CAC  seq 10 capability 0"))
        assertEquals(1010021 to WorkBackgroundPolicy.Visibility.UNKNOWN,
            WorkBackgroundPolicy.visibilityEvent("1010021 gone disabled"))
        assertEquals(null, WorkBackgroundPolicy.visibilityEvent("1010021 idle"))
    }

    @Test
    fun excludesHavenAndSharedUidsEvenWhenOnlyOnePackageIsThirdParty() {
        val all = """
            package:com.arcturus.haven uid:1010010
            package:com.example.one uid:1010011
            package:com.example.shared uid:1010012
            package:com.example.system uid:1010012
        """.trimIndent()
        val thirdParty = all.lineSequence().filterNot { "system" in it }.joinToString("\n")
        assertEquals(mapOf("com.example.one" to 1010011),
            WorkBackgroundPolicy.inventory(10, "com.arcturus.haven", all, thirdParty))
    }

    @Test
    fun partialPickerSelectionCannotAddSharedUidOrMissingPackagesToCleanup() {
        val all = """
            package:com.arcturus.haven uid:1010010
            package:com.example.eligible uid:1010011
            package:com.example.shared uid:1010012
            package:com.example.system uid:1010012
        """.trimIndent()
        val thirdParty = all.lineSequence().filterNot { "system" in it }.joinToString("\n")
        val verified = WorkBackgroundPolicy.inventory(10, "com.arcturus.haven", all, thirdParty)
        val selected = setOf("com.example.eligible", "com.example.shared", "com.example.missing")

        assertEquals(setOf("com.example.eligible"),
            WorkBackgroundPolicy.targets(verified.keys, emptySet(), selected, false))
        assertEquals(mapOf("com.example.eligible" to 1010011), verified.filterKeys { it in selected })
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUidFromPersonalProfile() {
        WorkBackgroundPolicy.inventory(10, "com.arcturus.haven", "package:com.arcturus.haven uid:10010", "")
    }
}
