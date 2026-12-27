package com.miraclebook

import kotlin.test.Test
import kotlin.test.assertEquals

class IndexParserTest {
    @Test fun leaders() {
        val e = IndexParser.parseLine("Autumn Leaves ........ 12")
        assertEquals(listOf(RawEntry("Autumn Leaves", 12)), e)
    }
    @Test fun twoColumns() {
        val e = IndexParser.parseLine("A Foggy Day 12   All of Me 14")
        assertEquals(listOf(RawEntry("A Foggy Day", 12), RawEntry("All of Me", 14)), e)
    }
    @Test fun numberInTitle() {
        val e = IndexParser.parseLine("500 Miles High 45")
        assertEquals(listOf(RawEntry("500 Miles High", 45)), e)
    }
    @Test fun csv() {
        val e = IndexParser.parseCsv("Title;Page\n\"Take Five\";88\nBlue Bossa;9")
        assertEquals(listOf(RawEntry("Take Five", 88), RawEntry("Blue Bossa", 9)), e)
    }
    @Test fun tocAndOffset() {
        val toc = (1..12).joinToString("\n") { "Song Number $it ..... ${it + 4}" }
        val pages = mutableMapOf(0 to "Cover", 1 to toc)
        for (i in 2..20) pages[i] = if (i >= 5) "Song Number ${i - 4} chart" else "front"
        val found = IndexParser.detectToc(21, { pages[it] ?: "" })
        assertEquals(12, found.size)
        val off = IndexParser.guessOffset(found, 21, { pages[it] ?: "" })
        // printed 5 -> song 1 sits on pdf index 5, so offset = 5 - (5-1) = 1
        assertEquals(1, off)
    }
    @Test fun tipTiming() {
        var t = TipState()
        for (d in 1L..4L) t = t.used(d).used(d)
        assertEquals(false, t.due(4))
        t = t.used(5)
        assertEquals(true, t.due(5))
        assertEquals(false, t.copy(laterDay = 65).due(64))
        assertEquals(false, t.copy(stopped = true).due(500))
    }
}
