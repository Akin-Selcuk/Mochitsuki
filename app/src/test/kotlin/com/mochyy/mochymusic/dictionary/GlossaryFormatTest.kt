package com.mochyy.mochymusic.dictionary

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlossaryFormatTest {

    // the same shape YomitanImport.readNode builds, from kotlinx json since android's JsonReader isn't there in unit tests
    private fun node(e: JsonElement): GlossaryFormat.Node = when (e) {
        is JsonPrimitive -> GlossaryFormat.Node.Text(e.content)
        is JsonArray -> GlossaryFormat.Node.Element(null, null, null, null, e.map(::node))
        is JsonObject -> {
            val data = e["data"] as? JsonObject
            val style = e["style"] as? JsonObject
            GlossaryFormat.Node.Element(
                tag = (e["tag"] as? JsonPrimitive)?.contentOrNull,
                role = (data?.get("content") as? JsonPrimitive)?.contentOrNull,
                cls = (data?.get("class") as? JsonPrimitive)?.contentOrNull,
                marker = (style?.get("listStyleType") as? JsonPrimitive)?.contentOrNull?.trim('"', ' '),
                children = listOfNotNull(e["content"]?.let(::node)),
            )
        }
    }

    // jitendex's 革命 entry, as it is in the dictionary
    private val kakumei = """[{"tag": "ul", "lang": "ja", "data": {"content": "sense-groups"}, "content": {"tag": "li", "data": {"content": "sense-group"}, "content": [{"tag": "span", "title": "noun (common) (futsuumeishi)", "data": {"class": "tag", "code": "n", "content": "part-of-speech-info"}, "content": "noun"}, {"tag": "ol", "content": [{"tag": "li", "style": {"listStyleType": "\"①\""}, "data": {"content": "sense"}, "content": [{"tag": "ul", "data": {"content": "glossary"}, "content": {"tag": "li", "content": "revolution"}}, {"tag": "div", "data": {"content": "extra-info"}, "content": {"tag": "div", "content": {"tag": "div", "data": {"class": "extra-box", "content": "example-sentence", "sentence-key": "革命", "source": "125229", "source-type": "tat"}, "content": [{"tag": "div", "data": {"content": "example-sentence-a"}, "content": {"tag": "span", "lang": "ja", "content": ["鉄道はある種の", {"tag": "span", "data": {"content": "example-keyword"}, "content": "革命"}, "を引き起こした。"]}}, {"tag": "div", "data": {"content": "example-sentence-b"}, "content": {"tag": "span", "lang": "en", "content": "The railroad provoked a kind of revolution."}}]}}}]}, {"tag": "li", "style": {"listStyleType": "\"②\""}, "data": {"content": "sense"}, "content": [{"tag": "ul", "data": {"content": "glossary"}, "content": {"tag": "li", "content": "58th year of the sexagenary cycle (in Onmyōdō)"}}, {"tag": "div", "data": {"content": "extra-info"}, "content": {"tag": "div", "content": [{"tag": "div", "data": {"class": "extra-box", "content": "xref"}, "content": [{"tag": "div", "data": {"content": "xref-content"}, "content": [{"tag": "span", "lang": "en", "data": {"content": "reference-label"}, "content": "See also"}, {"tag": "a", "lang": "ja", "href": "?query=%E4%B8%89%E9%9D%A9&wildcards=off&primary_reading=%E3%81%95%E3%82%93%E3%81%8B%E3%81%8F", "content": [{"tag": "ruby", "content": ["三", {"tag": "rt", "content": "さん"}]}, {"tag": "ruby", "content": ["革", {"tag": "rt", "content": "かく"}]}]}]}, {"tag": "div", "data": {"content": "xref-glossary"}, "content": "② kakurei, kakuun and kakumei (first, fifth and fifty-eighth years of the sexagenary cycle; times of civil unrest according to Onmyōdō)"}]}, {"tag": "div", "data": {"class": "extra-box", "content": "xref"}, "content": [{"tag": "div", "data": {"content": "xref-content"}, "content": [{"tag": "span", "lang": "en", "data": {"content": "reference-label"}, "content": "See also"}, {"tag": "a", "lang": "ja", "href": "?query=%E8%BE%9B%E9%85%89&wildcards=off&primary_reading=%E3%81%8B%E3%81%AE%E3%81%A8%E3%81%A8%E3%82%8A", "content": [{"tag": "ruby", "content": ["辛", {"tag": "rt", "content": "かのと"}]}, {"tag": "ruby", "content": ["酉", {"tag": "rt", "content": "とり"}]}]}]}, {"tag": "div", "data": {"content": "xref-glossary"}, "content": "Metal Rooster (58th term of the sexagenary cycle, e.g. 1921, 1981, 2041)"}]}]}}]}]}]}}, {"tag": "div", "data": {"content": "attribution"}, "content": [{"tag": "a", "href": "https://www.edrdg.org/jmwsgi/entr.py?svc=jmdict&q=1206500", "content": "JMdict"}, " | ", {"tag": "a", "href": "https://tatoeba.org/en/sentences/show/125229", "content": "Tatoeba"}]}]"""

    @Test
    fun jitendexEntryKeepsItsParts() {
        val stored = GlossaryFormat.flatten(node(Json.parseToJsonElement(kakumei)))
        val paragraphs = GlossaryFormat.parse(stored)
        val byKind = paragraphs.groupBy { it.kind }

        assertEquals("noun", byKind[GlossaryFormat.Tags]!!.single().text)
        assertEquals("① revolution", byKind[GlossaryFormat.Gloss]!!.first().text)
        assertTrue(byKind[GlossaryFormat.Gloss]!!.any { it.text.startsWith("② 58th year") })
        assertEquals("鉄道はある種の\u0002革命\u0003を引き起こした。", byKind[GlossaryFormat.ExampleJa]!!.single().text)
        assertEquals("The railroad provoked a kind of revolution.", byKind[GlossaryFormat.ExampleEn]!!.single().text)
        assertTrue(stored.replace("\u0004", "<").replace("\u0005", ">").replace("\u0002", "[").replace("\u0003", "]"), byKind[GlossaryFormat.Note]!!.any { it.text.contains("See also") && it.text.contains("三\u0004さん\u0005") })
        // the jmdict | tatoeba line is dropped
        assertFalse(stored.contains("Tatoeba"))
    }

    @Test
    fun plainMeaningIsOneGloss() {
        assertEquals(listOf(GlossaryFormat.Paragraph(GlossaryFormat.Gloss, "to eat")), GlossaryFormat.parse(GlossaryFormat.plain("to eat")))
    }
}
