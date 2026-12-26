package com.arcturus.haven.provisioning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilePreparationTest {
    @Test
    fun requiresAWorkProfileAcknowledgementWhenFlymeSkipsDelivery() {
        val flymeOutput = "Broadcasting: Intent { act=com.arcturus.haven.action.PREPARE_SHIZUKU_PROFILE }\n" +
            "Broadcast completed: result=0"
        var directCalls = 0
        ProfilePreparation.confirm(flymeOutput) {
            directCalls++
            "Result: Bundle[{haves_profile_prepared=true}]\n"
        }
        assertEquals(1, directCalls)
    }

    @Test
    fun rejectsFalseAndMissingDirectAcknowledgements() {
        for (response in listOf("Result: Bundle[{haves_profile_prepared=false}]", "Result: null", "")) {
            val error = assertThrows(IllegalStateException::class.java) {
                ProfilePreparation.confirm("Broadcast completed: result=0") { response }
            }
            assertTrue(error.message.orEmpty().contains("did not confirm direct work-profile preparation"))
        }
    }

    @Test
    fun leavesAnAcknowledgedBroadcastOnItsExistingPath() {
        ProfilePreparation.confirm("Broadcast completed: result=-1") {
            throw AssertionError("An acknowledged broadcast does not need the direct call")
        }
    }

    @Test
    fun preservesExplicitReceiverRejectionWithoutChangingTransport() {
        val error = assertThrows(IllegalStateException::class.java) {
            ProfilePreparation.confirm(
                "Broadcast completed: result=0, data=\"HaveS receiver is not running in a managed profile\"",
            ) { throw AssertionError("An explicit rejection should not be retried") }
        }
        assertTrue(error.message.orEmpty().contains("not running in a managed profile"))
    }
}
