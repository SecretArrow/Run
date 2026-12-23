package com.advancedvirtualspace

import com.advancedvirtualspace.data.database.InstanceState
import org.junit.Assert.assertEquals
import org.junit.Test

class InstanceStateTest {

    @Test
    fun `all lifecycle states are defined`() {
        val expected = setOf(
            "IDLE", "RUNNING", "STOPPED", "CRASHED",
            "INSTALLING", "BACKING_UP", "RESTORING", "UNKNOWN"
        )
        val actual = InstanceState.entries.map { it.name }.toSet()
        assertEquals(expected, actual)
    }

    @Test
    fun `value of round trips`() {
        InstanceState.entries.forEach { state ->
            assertEquals(state, InstanceState.valueOf(state.name))
        }
    }
}
