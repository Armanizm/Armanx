package com.ayar.agent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.5.1: both languages are complete. The default resources are Persian and values-en is English; every string /
 * array / plural exists in both, the English file has no Persian text (except the names of languages and the Persian
 * voice prompt), the Persian file has no English-only UI text (except names), and every string the online chat shows
 * (header, empty state, suggestions, composer, context line) is translated.
 */
class Strings351Test {
    private fun res(p: String) = listOf(File("src/main/res/$p"), File("app/src/main/res/$p")).first { it.exists() }

    private fun load(dir: String): Map<String, String> {
        val t = res("$dir/strings.xml").readText()
        val out = LinkedHashMap<String, String>()
        Regex("""<string name="(\w+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach { out[it.groupValues[1]] = it.groupValues[2] }
        Regex("""<(string-array|plurals) name="(\w+)"[^>]*>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach {
            out["@" + it.groupValues[2]] = Regex("""<item[^>]*>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL).findAll(it.groupValues[3]).joinToString("|") { m -> m.groupValues[1] }
        }
        return out
    }

    private val persian = Regex("[\u0600-\u06FF]")
    private val latinWord = Regex("[A-Za-z]{3,}")

    @Test fun every_string_exists_in_both_languages() {
        val fa = load("values"); val en = load("values-en")
        assertTrue(fa.size > 1400)
        assertEquals("missing in values-en", emptySet<String>(), fa.keys - en.keys)
        assertEquals("missing in values (fa)", emptySet<String>(), en.keys - fa.keys)
    }

    @Test fun english_has_no_persian_and_persian_has_no_english_only_text() {
        val fa = load("values"); val en = load("values-en")
        val enOk = setOf("language_toggle", "lang_fa", "voice_prompt_fa")
        val leftovers = en.filter { (k, v) -> k !in enOk && persian.containsMatchIn(v) }
        assertTrue("Persian in values-en: $leftovers", leftovers.isEmpty())
        // 5.9: the creator's name, email and GitHub address stay Latin in both languages
        val faOk = setOf("app_name", "srv_notif_title", "pair_hint", "language_toggle", "lang_en", "voice_prompt_en",
            "about_creator_name", "about_email_address", "about_github_address")
        val english = fa.filter { (k, v) -> k !in faOk && !persian.containsMatchIn(v) && latinWord.containsMatchIn(v) }
        assertTrue("English-only text in values (fa): $english", english.isEmpty())
    }

    @Test fun online_chat_strings_are_translated() {
        val fa = load("values"); val en = load("values-en")
        val chat = listOf("empty_greeting", "empty_sub", "@chat_suggestions", "cp_hint", "new_chat_title", "model_free_tag", "ctx_fill",
            "ctx_unknown", "session_total", "model_chip_desc", "cp_mode_title", "cp_mode_ask", "cp_mode_auto", "tl_jump", "list_sep",
            "offline_provider_label", "new_session", "compact", "switch_model")
        for (k in chat) {
            assertTrue("$k missing", k in fa && k in en)
            if (k != "list_sep") assertTrue("$k not Persian: ${fa[k]}", persian.containsMatchIn(fa.getValue(k)))
            assertTrue("$k not English: ${en[k]}", !persian.containsMatchIn(en.getValue(k)))
        }
    }

    @Test fun per_app_language_is_declared() {
        val lc = res("xml/locales_config.xml").readText()
        assertTrue("fa" in lc && "en" in lc)
        val man = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }.readText()
        assertTrue("@xml/locales_config" in man && "supportsRtl=\"true\"" in man)
    }
}
