package com.advancedvirtualspace

import com.advancedvirtualspace.core.util.Formatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class BackupDateFormattingTest {

    @Test
    fun `absoluteTime produces non-empty formatted string`() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val formatted = Formatters.absoluteTime(0L)
        assertTrue(formatted.isNotEmpty())
        assertTrue(formatted.contains("1970"))
    }

    @Test
    fun `absoluteTime is deterministic for same input`() {
        assertEquals(Formatters.absoluteTime(1700000000000L), Formatters.absoluteTime(1700000000000L))
    }
}
