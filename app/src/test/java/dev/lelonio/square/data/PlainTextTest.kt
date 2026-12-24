package dev.lelonio.square.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PlainTextTest {
    @Test fun entitiesAreTheCharactersTheyStandFor() {
        assertEquals("The name 'ILLIT' & \"I will,\"", plainText("The name &#39;ILLIT&#x27; &amp; &quot;I will,&quot;"))
    }

    @Test fun markupGoesAndTheLinesStay() {
        assertEquals("one two\n\nthree", plainText(" <p>one <a href=\"spotify:artist:1\">two</a></p>\n\nthree"))
    }

    @Test fun whatIsNoEntityIsLeftAlone() {
        assertEquals("R&B; &nothing; &#99999999; Q&A", plainText("R&B; &nothing; &#99999999; Q&A"))
        assertEquals("&#39;", plainText("&amp;#39;"))
    }
}
