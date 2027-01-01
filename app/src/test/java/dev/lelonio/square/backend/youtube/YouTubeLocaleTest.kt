package dev.lelonio.square.backend.youtube

import com.metrolist.innertube.YouTube.SearchFilter
import com.metrolist.innertube.models.YouTubeClient
import com.metrolist.innertube.models.YouTubeLocale
import com.metrolist.innertube.models.body.SearchBody
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class YouTubeLocaleTest {
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun musicSearchOmitsRejectedRegionAndKeepsTheRequestedLanguage() {
        val json = Json {
            explicitNulls = false
            encodeDefaults = true
        }
        for (language in listOf("zh", "en")) {
            val locale = YouTubeLocale(gl = "CN", hl = language)
            val context = YouTubeClient.WEB_REMIX.toContext(locale, null, null)
            val body = SearchBody(context, "Coldplay", SearchFilter.FILTER_SONG.value)
            val client = json.encodeToJsonElement(body).jsonObject
                .getValue("context").jsonObject.getValue("client").jsonObject
            assertFalse(client.containsKey("gl"))
            assertEquals(language, client.getValue("hl").jsonPrimitive.content)
        }
    }

    @Test
    fun musicKeepsOtherRegionsWhenTheLanguageIsChinese() {
        for (region in listOf("HK", "TW", "SG", "US")) {
            val locale = YouTubeLocale(gl = region, hl = "zh")
            assertEquals(region, YouTubeClient.WEB_REMIX.toContext(locale, null, null).client.gl)
        }
    }

    @Test
    fun webKeepsTheSameRegionThatMusicRejects() {
        val locale = YouTubeLocale(gl = "CN", hl = "zh")
        assertEquals("CN", YouTubeClient.WEB.toContext(locale, null, null).client.gl)
    }
}
