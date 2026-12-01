package de.steppicrew.healthconnectview

import de.steppicrew.healthconnectview.health.dayRange
import de.steppicrew.healthconnectview.health.missingRuns
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class PastDaysTest {
    private val first = LocalDate.of(2026, 11, 1)

    @Test
    fun `a range of days runs up to its end, not including it`() {
        assertEquals(3, dayRange(first, first.plusDays(3)).size)
        assertEquals(first.plusDays(2), dayRange(first, first.plusDays(3)).last())
        assertEquals(0, dayRange(first, first).size)
    }

    @Test
    fun `only the days not kept are asked, in runs`() {
        val days = dayRange(first, first.plusDays(10))
        val kept = setOf(first.plusDays(2), first.plusDays(3), first.plusDays(7))
        val runs = missingRuns(days) { it in kept }
        assertEquals(
            listOf(
                listOf(first, first.plusDays(1)),
                listOf(first.plusDays(4), first.plusDays(5), first.plusDays(6)),
                listOf(first.plusDays(8), first.plusDays(9)),
            ),
            runs,
        )
    }

    @Test
    fun `a day step back asks one day, and today is always asked`() {
        // Kept: the year up to yesterday. A step back by a day needs only the new first day.
        val today = first.plusDays(365)
        val keptDays = dayRange(first, today).toSet()
        val stepped = dayRange(first.minusDays(1), today.plusDays(1))
        val runs = missingRuns(stepped) { it < today && it in keptDays }
        assertEquals(listOf(listOf(first.minusDays(1)), listOf(today)), runs)
    }
}
