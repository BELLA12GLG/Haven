package com.arcturus.haven.util

import org.junit.Assert.assertEquals
import org.junit.Test

class FreezeGroupsTest {
    @Test
    fun unionsEnabledGroupsWithoutDuplicates() {
        val groups = listOf(
            FreezeGroups.Group("one", "One", true, setOf("com.example.first", "com.example.shared")),
            FreezeGroups.Group("two", "Two", false, setOf("com.example.disabled", "com.example.shared")),
            FreezeGroups.Group("three", "Three", true, setOf("com.example.third", "com.example.shared")),
        )
        assertEquals(setOf("com.example.first", "com.example.shared", "com.example.third"),
            FreezeGroups.enabledPackages(groups))
    }

    @Test
    fun disablingTheLastGroupClearsOneTapTargets() {
        val group = FreezeGroups.Group("only", "Only", false, setOf("com.example.first"))
        assertEquals(emptySet<String>(), FreezeGroups.enabledPackages(listOf(group)))
    }
}
