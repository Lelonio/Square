package dev.lelonio.square.ui.components

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class QueryFieldTest {
    private fun QueryField.typed(text: String) = type(TextFieldValue(text, TextRange(text.length)))

    @Test fun anEarlierQueryComingBackLeavesWhatWasTypedSince() {
        val field = QueryField("")
        field.typed("B")
        field.typed("Ba")
        field.follow("B")
        field.typed("Bab")
        field.follow("Bab")
        assertEquals("Bab", field.value.text)
    }

    @Test fun aQueryFromOutsideIsTaken() {
        val field = QueryField("")
        field.typed("abc")
        field.follow("abc")
        field.follow("")
        assertEquals("", field.value.text)
        field.follow("from the history")
        assertEquals("from the history", field.value.text)
        assertEquals(TextRange(16), field.value.selection)
    }

    @Test fun onlyNewWordsAreSent() {
        val field = QueryField("ab")
        assertFalse(field.type(TextFieldValue("ab", TextRange(0))))
        assertTrue(field.typed("abc"))
        // Taken back before the query was ever "abc" outside.
        assertTrue(field.typed("ab"))
        assertEquals("ab", field.value.text)
    }
}
