package com.advancedvirtualspace

import com.advancedvirtualspace.data.database.Converters
import com.advancedvirtualspace.data.database.InstanceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Date

class ConvertersTest {

    private val converters = Converters()

    @Test
    fun `fromTimestamp converts null to null`() {
        assertNull(converters.fromTimestamp(null))
    }

    @Test
    fun `fromTimestamp converts millis to Date`() {
        val date = converters.fromTimestamp(1000L)
        assertNotNull(date)
        assertEquals(Date(1000L), date)
    }

    @Test
    fun `dateToTimestamp converts null to null`() {
        assertNull(converters.dateToTimestamp(null))
    }

    @Test
    fun `dateToTimestamp converts Date to millis`() {
        assertEquals(1000L, converters.dateToTimestamp(Date(1000L)))
    }

    @Test
    fun `timestamp round trip is lossless`() {
        val original = Date()
        val timestamp = converters.dateToTimestamp(original)
        val restored = converters.fromTimestamp(timestamp)
        assertEquals(original, restored)
    }

    @Test
    fun `fromBoolean defaults null to false`() {
        assertEquals(false, converters.fromBoolean(null))
        assertEquals(true, converters.fromBoolean(true))
        assertEquals(false, converters.fromBoolean(false))
    }

    @Test
    fun `instance state conversion handles null safely`() {
        assertEquals(InstanceState.UNKNOWN.name, converters.fromInstanceState(null))
        assertEquals(InstanceState.RUNNING, converters.instanceStateFromString("RUNNING"))
    }
}
