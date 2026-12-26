package com.arcturus.haven.provisioning

internal object ProfilePreparation {
    const val READY_KEY = "haves_profile_prepared"

    fun confirm(broadcastOutput: String, prepareDirectly: () -> String) {
        val result = broadcastOutput.lineSequence().lastOrNull(String::isNotBlank)?.trim().orEmpty()
        if (result == "Broadcast completed: result=0") {
            // Some systems resolve the explicit receiver but never deliver the broadcast.
            val response = prepareDirectly().trim()
            check(response == "Result: Bundle[{$READY_KEY=true}]") {
                "HaveS did not confirm direct work-profile preparation.\n${response.take(320)}"
            }
        } else {
            check(Regex("""Broadcast completed: result=-1(?:,.*)?""").matches(result)) {
                "HaveS did not confirm work-profile preparation.\n$result"
            }
        }
    }
}
