package com.advancedvirtualspace

import com.advancedvirtualspace.ui.screens.backup.formatBackupDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date
import java.util.TimeZone

class BackupDateFormattingTest {

    @Test
    fun `formatBackupDate produces non-empty formatted string`() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val date = Date(0L)
        val formatted = formatBackupDate(date)
        assertTrue(formatted.isNotEmpty())
        assertTrue(formatted.contains("1970"))
    }

    @Test
    fun `formatBackupDate is deterministic for same input`() {
        val date = Date(1700000000000L)
        assertEquals(formatBackupDate(date), formatBackupDate(date))
    }
}
