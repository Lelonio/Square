package dev.lelonio.square.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * The words in a search field, with the cursor, beside the query held outside.
 *
 * What is typed goes out and comes back as the query a frame or more later, by
 * which time there may be another letter in the field. Taken for a change from
 * outside, that older query was written over it, and letters went missing under
 * a fast hand. So the field remembers what it has sent, and follows only a
 * query that is none of its own: the cross, a search from the history.
 */
class QueryField(query: String) {
    /** Held with a selection, so a field that opens on words already typed has the cursor after them. */
    var value by mutableStateOf(at(query))
        private set

    /** The query as it was last sent or received. */
    private var told = query

    /** What was sent and has not come back yet, oldest first. */
    private val onTheWay = ArrayDeque<String>()

    /** [next] from the keyboard. True when its words are to be sent, not for a moved cursor. */
    fun type(next: TextFieldValue): Boolean {
        value = next
        if (next.text == told) return false
        told = next.text
        onTheWay.addLast(told)
        return true
    }

    /** The query outside is now [query]. */
    fun follow(query: String) {
        val sent = onTheWay.indexOf(query)
        if (sent >= 0) {
            // Those before it were passed over on the way.
            repeat(sent + 1) { onTheWay.removeFirst() }
            return
        }
        onTheWay.clear()
        told = query
        if (value.text != query) value = at(query)
    }

    private fun at(query: String) = TextFieldValue(query, TextRange(query.length))
}
