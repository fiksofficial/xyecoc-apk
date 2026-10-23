package com.xyecoc.mail.util

import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class DateUtilsTest {
    private lateinit var previousLocale: Locale
    private lateinit var previousTimeZone: TimeZone

    @Before
    fun setUp() {
        previousLocale = Locale.getDefault()
        previousTimeZone = TimeZone.getDefault()
        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun tearDown() {
        Locale.setDefault(previousLocale)
        TimeZone.setDefault(previousTimeZone)
    }

    @Test
    fun formatsIsoDateAndTime() {
        assertEquals("20 Oct, 14:30", DateUtils.formatDate("2026-10-20T14:30:12"))
    }

    @Test
    fun acceptsFractionalSecondsAndUtcSuffix() {
        assertEquals("20 Oct, 14:30", DateUtils.formatDate("2026-10-20T14:30:12.123456Z"))
    }

    @Test
    fun convertsOffsetToDeviceTimeZoneAcrossDayBoundary() {
        assertEquals("19 Oct, 23:30", DateUtils.formatDate("2026-10-20T02:30:00+03:00"))
    }

    @Test
    fun acceptsDatabaseTimestampAndSurroundingWhitespace() {
        assertEquals("20 Oct, 14:30", DateUtils.formatDate(" 2026-10-20 14:30:12 "))
    }

    @Test
    fun handlesDaylightSavingTransition() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
        assertEquals("29 Mar, 01:30", DateUtils.formatDate("2026-03-29T00:30:00Z"))
        assertEquals("29 Mar, 03:30", DateUtils.formatDate("2026-03-29T01:30:00Z"))
    }

    @Test
    fun usesCurrentLocale() {
        Locale.setDefault(Locale.FRANCE)
        assertEquals("20 oct., 14:30", DateUtils.formatDate("2026-10-20T14:30:12"))
    }

    @Test
    fun emptyDatesStayEmpty() {
        assertEquals("", DateUtils.formatDate(null))
        assertEquals("", DateUtils.formatDate(""))
        assertEquals("", DateUtils.formatDate("   "))
    }

    @Test
    fun preservesDateOnlyAndFallsBackOnMalformedInput() {
        assertEquals("2026-10-20", DateUtils.formatDate("2026-10-20"))
        assertEquals("unknown", DateUtils.formatDate("unknown"))
        assertEquals("2026-10-20", DateUtils.formatDate("2026-10-20Tbad-time"))
    }
}
