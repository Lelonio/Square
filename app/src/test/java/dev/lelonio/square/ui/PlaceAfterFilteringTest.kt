package dev.lelonio.square.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceAfterFilteringTest {
    private fun place(all: String, index: Int, left: String) =
        placeAfterFiltering(all.toList(), index, left.toList()) { it.toString() }

    @Test fun theSecondOfTwoStaysTheSecond() {
        assertEquals(0, place("abac", 0, "abac"))
        assertEquals(2, place("abac", 2, "abac"))
        assertEquals(1, place("abac", 2, "aac"))
    }

    @Test fun oneThatIsLeftOutStartsAtTheTop() {
        assertEquals(0, place("abc", 1, "ac"))
        assertEquals(0, place("abc", 7, "abc"))
    }
}
