package com.ayar.agent.release

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 4.2: with English selected every text is English, with Persian every text is Persian. Fails when a Persian string
 * has no English counterpart (or the other way round), or when an English string contains Persian/Arabic script
 * (U+0600–U+06FF), except the few that name Persian on purpose (the language picker, the Persian voice prompt).
 */
class StringsParityTest {
    private fun res(rel: String) = listOf(File("src/main/res/$rel"), File("app/src/main/res/$rel")).first { it.exists() }

    private fun load(f: File): Map<String, String?> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
        val out = LinkedHashMap<String, String?>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i) as? org.w3c.dom.Element ?: continue
            if (n.tagName !in setOf("string", "plurals", "string-array")) continue
            out[n.getAttribute("name")] = if (n.getAttribute("translatable") == "false") null else n.textContent
        }
        return out
    }

    private val fa = load(res("values/strings.xml"))
    private val en = load(res("values-en/strings.xml"))
    private val persian = Regex("[\u0600-\u06FF]")
    /** Strings that show Persian on purpose in the English UI. */
    private val allowedPersianInEn = setOf("lang_fa", "language_toggle", "voice_prompt_fa")

    @Test fun every_string_has_both_languages() {
        val missingEn = fa.filter { it.value != null && it.key !in en }.keys
        val missingFa = en.keys.filter { it !in fa }
        assertTrue("missing in values-en: $missingEn", missingEn.isEmpty())
        assertTrue("only in values-en: $missingFa", missingFa.isEmpty())
    }

    @Test fun english_strings_have_no_persian_script() {
        val bad = en.filter { (k, v) -> v != null && k !in allowedPersianInEn && persian.containsMatchIn(v) }
        assertTrue("Persian text in values-en: " + bad.keys, bad.isEmpty())
    }

    @Test fun persian_strings_are_not_left_in_english() {
        // a sentence of two or more English words with no Persian at all is usually a missed translation
        // 5.9: the creator's name, email and GitHub address stay Latin in both languages
        val allowed = setOf("pair_hint", "voice_prompt_en",
            "about_creator_name", "about_email_address", "about_github_address")
        val bad = fa.filter { (k, v) -> v != null && k !in allowed && !persian.containsMatchIn(v) && Regex("[A-Za-z]{3,}\\s+[a-z]{3,}\\s+[a-z]{3,}").containsMatchIn(v) }
        assertTrue("English sentences in values (Persian): " + bad.keys, bad.isEmpty())
    }
}
