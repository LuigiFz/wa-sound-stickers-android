package com.luigi.wasoundstickers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Un texto sin traducir sale en inglés, y una variable descuadrada cierra la app al mostrarlo. */
class TranslationsTest {

    private fun strings(folder: String): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings.xml")).getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .filter { it.getAttribute("translatable") != "false" }
            .associate { it.getAttribute("name") to it.textContent }
    }

    private fun placeholders(text: String) = Regex("%(\\d+\\$[.\\d]*[a-z]|%)").findAll(text).map { it.value }.toSet()

    @Test
    fun `español y portugués tienen los mismos textos y variables que el inglés`() {
        val english = strings("values")
        assertTrue(english.size > 200)
        listOf("values-es", "values-pt").forEach { folder ->
            val other = strings(folder)
            assertEquals(folder, english.keys, other.keys)
            english.forEach { (name, text) ->
                assertEquals("$folder/$name", placeholders(text), placeholders(other.getValue(name)))
            }
        }
    }
}
