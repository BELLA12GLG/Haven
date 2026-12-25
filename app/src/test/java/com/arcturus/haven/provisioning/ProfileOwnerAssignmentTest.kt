package com.arcturus.haven.provisioning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileOwnerAssignmentTest {
    @Test
    fun confirmsDelayedAssignmentEvenIfTheShellReportedFailure() {
        var reads = 0
        var writes = 0
        val result = ProfileOwnerAssignment.assign(
            readOwner = { if (++reads >= 4) "haven" else null },
            isExpectedOwner = { it == "haven" },
            assignOwner = { writes++; error("Vendor command reported failure") },
            pause = {},
        )
        assertTrue(result.confirmed)
        assertEquals(1, writes)
    }

    @Test
    fun retriesOneFailedWriteWhenProfileIsStillUnowned() {
        var writes = 0
        val result = ProfileOwnerAssignment.assign(
            readOwner = { if (writes == 2) "haven" else null },
            isExpectedOwner = { it == "haven" },
            assignOwner = { if (++writes == 1) error("Profile not ready") },
            pause = {},
        )
        assertTrue(result.confirmed)
        assertEquals(2, writes)
    }

    @Test
    fun defersToTheAuthenticatedProbeWhenOwnerVisibilityIsLost() {
        var writes = 0
        val result = ProfileOwnerAssignment.assign(
            readOwner = { if (writes > 0) throw SecurityException("Shell owner lookup denied") else null },
            isExpectedOwner = { it == "haven" },
            assignOwner = { writes++ },
            pause = {},
        )
        assertFalse(result.confirmed)
        assertEquals(1, writes)
    }

    @Test
    fun stopsImmediatelyWhenAnotherOwnerAppears() {
        var writes = 0
        assertThrows(IllegalStateException::class.java) {
            ProfileOwnerAssignment.assign(
                readOwner = { if (writes > 0) "other" else null },
                isExpectedOwner = { it == "haven" },
                assignOwner = { writes++ },
                pause = {},
            )
        }
        assertEquals(1, writes)
    }
}
