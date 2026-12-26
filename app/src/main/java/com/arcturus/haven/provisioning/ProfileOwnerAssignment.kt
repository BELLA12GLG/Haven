package com.arcturus.haven.provisioning

import java.io.IOException

/** Verification uses fresh owner snapshots, since a shell command can fail after committing. */
internal object ProfileOwnerAssignment {
    data class Outcome(val confirmed: Boolean, val detail: String)

    fun assign(
        readOwner: () -> String?,
        isExpectedOwner: (String) -> Boolean,
        assignOwner: () -> Unit,
        pause: () -> Unit,
    ): Outcome {
        fun verify(owner: String): Outcome {
            check(isExpectedOwner(owner)) { "The work profile belongs to another administrator" }
            return Outcome(true, "")
        }

        readOwner()?.let { return verify(it) }
        var failure: Exception? = null
        var completed = false
        repeat(2) { attempt ->
            try {
                assignOwner()
                completed = true
            } catch (e: IOException) {
                failure = e
            } catch (e: IllegalStateException) {
                failure = e
            } catch (e: SecurityException) {
                failure = e
            }

            var knownUnowned = false
            repeat(5) {
                pause()
                val owner = try {
                    readOwner().also { knownUnowned = it == null }
                } catch (e: IOException) {
                    failure = failure ?: e
                    knownUnowned = false
                    null
                } catch (e: IllegalArgumentException) {
                    failure = failure ?: e
                    knownUnowned = false
                    null
                } catch (e: IllegalStateException) {
                    failure = failure ?: e
                    knownUnowned = false
                    null
                } catch (e: SecurityException) {
                    failure = failure ?: e
                    knownUnowned = false
                    null
                }
                if (owner != null) return verify(owner)
            }

            if (completed || !knownUnowned) {
                return Outcome(false, failure?.message ?: "Waiting for Android to report HaveS as profile owner")
            }
            if (attempt == 1) throw checkNotNull(failure)
        }
        error("Unexpected owner assignment state")
    }
}
