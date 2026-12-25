package com.ayar.agent.files

import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.zip.Inflater

/**
 * 2.7: a small, pure-Kotlin PDF text extractor for the offline chat (Android's PdfRenderer only draws pages, it cannot
 * read text, and PDFBox would triple the APK). Good enough for PDFs that carry real text: reports, papers, manuals,
 * exported code. Handles classic and compressed (object-stream) files, FlateDecode / ASCIIHex / ASCII85 streams,
 * ToUnicode maps (incl. Identity-H CID fonts), /Differences, nested page trees and form XObjects.
 * Not handled: encrypted PDFs, scanned pages (images, no text), LZW streams. Arabic-script presentation forms are
 * folded to normal letters; visual-order Persian PDFs may still come out in a scrambled order.
 */
object PdfText {
    data class Result(val text: String, val pages: Int, val encrypted: Boolean = false, val notPdf: Boolean = false)

    // ------------------------------------------------------------------ object model
    data class Ref(val num: Int, val gen: Int)
    data class Name(val v: String)
    class Str(val bytes: ByteArray)
    data class Op(val v: String)
    private class Obj(val value: Any?, val stream: ByteArray?)

    /** Upper limits so a hostile or huge file cannot hang the phone. */
    private const val MAX_OBJECTS = 200_000
    private const val MAX_INFLATED = 64 * 1024 * 1024
    private const val MAX_PAGES = 2_000

    fun isPdf(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
        return head.contains("%PDF-")
    }

    fun extract(bytes: ByteArray, maxChars: Int = 400_000): Result {
        if (!isPdf(bytes)) return Result("", 0, notPdf = true)
        val doc = Doc(bytes)
        doc.load()
        if (doc.encrypted) return Result("", doc.pageList().size, encrypted = true)
        val pages = doc.pageList()
        val out = StringBuilder()
        for ((i, p) in pages.withIndex()) {
            if (out.length >= maxChars) break
            val t = try { doc.pageText(p) } catch (_: Exception) { "" }
            if (t.isNotBlank()) {
                if (out.isNotEmpty()) out.append("\n\n")
                if (pages.size > 1) out.append("[").append(i + 1).append("]\n")
                out.append(t.trim())
            }
        }
        val text = Normalizer.normalize(out.toString(), Normalizer.Form.NFKC).replace("\u0000", "")
        return Result(if (text.length > maxChars) text.substring(0, maxChars) else text, pages.size)
    }

    // ------------------------------------------------------------------ lexer / parser
    private class Lexer(val b: ByteArray, var pos: Int = 0, val end: Int = b.size) {
        fun isWs(c: Int) = c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32
        fun isDelim(c: Int) = c == '('.code || c == ')'.code || c == '<'.code || c == '>'.code || c == '['.code ||
            c == ']'.code || c == '{'.code || c == '}'.code || c == '/'.code || c == '%'.code

        fun skipWs() {
            while (pos < end) {
                val c = b[pos].toInt() and 0xFF
                if (isWs(c)) pos++
                else if (c == '%'.code) { while (pos < end && b[pos].toInt() != 10 && b[pos].toInt() != 13) pos++ }
                else break
            }
        }

        /** Next token as a value; arrays and dictionaries are parsed whole; "n g R" becomes a [Ref]. */
        fun next(): Any? {
            skipWs()
            if (pos >= end) return EOF
            val c = b[pos].toInt() and 0xFF
            when {
                c == '/'.code -> {
                    pos++
                    val s = StringBuilder()
                    while (pos < end) {
                        val d = b[pos].toInt() and 0xFF
                        if (isWs(d) || isDelim(d)) break
                        if (d == '#'.code && pos + 2 < end) {
                            val h = String(b, pos + 1, 2, Charsets.ISO_8859_1).toIntOrNull(16)
                            if (h != null) { s.append(h.toChar()); pos += 3; continue }
                        }
                        s.append(d.toChar()); pos++
                    }
                    return Name(s.toString())
                }
                c == '('.code -> return Str(literal())
                c == '<'.code -> {
                    if (pos + 1 < end && b[pos + 1].toInt() == '<'.code) { pos += 2; return dict() }
                    return Str(hex())
                }
                c == '>'.code -> { pos += if (pos + 1 < end && b[pos + 1].toInt() == '>'.code) 2 else 1; return DICT_END }
                c == '['.code -> { pos++; return array() }
                c == ']'.code -> { pos++; return ARRAY_END }
                c == '{'.code || c == '}'.code -> { pos++; return Op(c.toChar().toString()) }
                else -> {
                    val start = pos
                    while (pos < end) {
                        val d = b[pos].toInt() and 0xFF
                        if (isWs(d) || isDelim(d)) break
                        pos++
                    }
                    if (pos == start) { pos++; return Op(c.toChar().toString()) }
                    val w = String(b, start, pos - start, Charsets.ISO_8859_1)
                    val num = w.toDoubleOrNull()
                    if (num != null) {
                        // "12 0 R" → Ref
                        if (w.all { it.isDigit() }) {
                            val save = pos
                            skipWs()
                            val gs = pos
                            while (pos < end && (b[pos].toInt() and 0xFF).toChar().isDigit()) pos++
                            if (pos > gs) {
                                val gen = String(b, gs, pos - gs, Charsets.ISO_8859_1).toInt()
                                skipWs()
                                if (pos < end && b[pos].toInt() == 'R'.code && (pos + 1 >= end || isWs(b[pos + 1].toInt() and 0xFF) || isDelim(b[pos + 1].toInt() and 0xFF))) {
                                    pos++
                                    return Ref(w.toIntOrNull() ?: 0, gen)
                                }
                            }
                            pos = save
                        }
                        return num
                    }
                    return when (w) {
                        "true" -> true
                        "false" -> false
                        "null" -> null
                        else -> Op(w)
                    }
                }
            }
        }

        fun value(): Any? { val v = next(); return if (v === EOF || v === DICT_END || v === ARRAY_END) null else v }

        private fun dict(): Map<String, Any?> {
            val m = HashMap<String, Any?>()
            while (true) {
                val k = next()
                if (k === DICT_END || k === EOF) break
                if (k !is Name) continue
                val v = next()
                if (v === DICT_END || v === EOF) { m[k.v] = null; break }
                m[k.v] = v
            }
            return m
        }

        private fun array(): List<Any?> {
            val l = ArrayList<Any?>()
            while (true) {
                val v = next()
                if (v === ARRAY_END || v === EOF) break
                if (v === DICT_END) continue
                l += v
            }
            return l
        }

        private fun literal(): ByteArray {
            pos++ // (
            val out = ByteArrayOutputStream()
            var depth = 1
            while (pos < end) {
                val c = b[pos].toInt() and 0xFF
                pos++
                when (c) {
                    '\\'.code -> {
                        if (pos >= end) break
                        val e = b[pos].toInt() and 0xFF
                        pos++
                        when (e) {
                            'n'.code -> out.write(10); 'r'.code -> out.write(13); 't'.code -> out.write(9)
                            'b'.code -> out.write(8); 'f'.code -> out.write(12)
                            10 -> Unit
                            13 -> if (pos < end && b[pos].toInt() == 10) pos++
                            in '0'.code..'7'.code -> {
                                var v = e - '0'.code
                                var k = 0
                                while (k < 2 && pos < end && (b[pos].toInt() and 0xFF) in '0'.code..'7'.code) { v = v * 8 + (b[pos].toInt() - '0'.code); pos++; k++ }
                                out.write(v and 0xFF)
                            }
                            else -> out.write(e)
                        }
                    }
                    '('.code -> { depth++; out.write(c) }
                    ')'.code -> { depth--; if (depth == 0) return out.toByteArray(); out.write(c) }
                    else -> out.write(c)
                }
            }
            return out.toByteArray()
        }

        private fun hex(): ByteArray {
            pos++ // <
            val out = ByteArrayOutputStream()
            var hi = -1
            while (pos < end) {
                val c = b[pos].toInt() and 0xFF
                pos++
                if (c == '>'.code) break
                val d = Character.digit(c, 16)
                if (d < 0) continue
                if (hi < 0) hi = d else { out.write(hi * 16 + d); hi = -1 }
            }
            if (hi >= 0) out.write(hi * 16)
            return out.toByteArray()
        }

        companion object {
            val EOF = Any()
            val DICT_END = Any()
            val ARRAY_END = Any()
        }
    }

    // ------------------------------------------------------------------ document
    private class Doc(val b: ByteArray) {
        val objs = HashMap<Int, Obj>()
        var encrypted = false
        var rootRef: Ref? = null

        fun load() {
            val s = String(b, Charsets.ISO_8859_1)
            encrypted = Regex("/Encrypt\\s*(\\d+\\s+\\d+\\s+R|<<)").containsMatchIn(s)
            val head = Regex("(\\d+)\\s+(\\d+)\\s+obj\\b")
            var m = head.find(s)
            var count = 0
            while (m != null && count < MAX_OBJECTS) {
                count++
                val num = m.groupValues[1].toInt()
                val lx = Lexer(b, m.range.last + 1)
                val v = try { lx.value() } catch (_: Exception) { null }
                var stream: ByteArray? = null
                var next = lx.pos
                if (v is Map<*, *>) {
                    lx.skipWs()
                    if (s.startsWith("stream", lx.pos)) {
                        var p = lx.pos + 6
                        if (p < b.size && b[p].toInt() == 13) p++
                        if (p < b.size && b[p].toInt() == 10) p++
                        val len = (v["Length"] as? Double)?.toInt()
                        val endAt = if (len != null && len >= 0 && p + len <= b.size && s.startsWith("endstream", skip(s, p + len))) p + len
                        else s.indexOf("endstream", p).let { if (it < 0) b.size else trimEol(it, p) }
                        stream = b.copyOfRange(p, endAt.coerceIn(p, b.size))
                        next = endAt
                    }
                }
                // later definitions (incremental updates) win
                objs[num] = Obj(v, stream)
                m = head.find(s, next.coerceAtMost(s.length))
            }
            // object streams (PDF 1.5+): many small objects, fonts included, live compressed inside them
            for (o in objs.values.toList()) {
                val d = o.value as? Map<*, *> ?: continue
                if ((d["Type"] as? Name)?.v != "ObjStm" || o.stream == null) continue
                val data = decode(d, o.stream) ?: continue
                val n = (d["N"] as? Double)?.toInt() ?: continue
                val first = (d["First"] as? Double)?.toInt() ?: continue
                val lx = Lexer(data)
                val pairs = ArrayList<Pair<Int, Int>>()
                for (i in 0 until n) {
                    val on = lx.value() as? Double ?: break
                    val off = lx.value() as? Double ?: break
                    pairs += on.toInt() to off.toInt()
                }
                for ((on, off) in pairs) {
                    if (first + off >= data.size) continue
                    val v = try { Lexer(data, first + off).value() } catch (_: Exception) { null }
                    if (!objs.containsKey(on)) objs[on] = Obj(v, null)
                }
            }
            // trailer /Root (classic trailer or xref-stream dictionary)
            Regex("/Root\\s+(\\d+)\\s+(\\d+)\\s+R").findAll(s).lastOrNull()?.let { rootRef = Ref(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
            if (!encrypted) encrypted = objs.values.any { (it.value as? Map<*, *>)?.get("Encrypt") != null && (it.value as Map<*, *>)["Root"] != null }
        }

        private fun skip(s: String, p: Int): Int {
            var i = p
            while (i < s.length && (s[i] == '\r' || s[i] == '\n' || s[i] == ' ')) i++
            return i
        }

        private fun trimEol(at: Int, min: Int): Int {
            var e = at
            if (e > min && b[e - 1].toInt() == 10) e--
            if (e > min && b[e - 1].toInt() == 13) e--
            return e
        }

        fun resolve(v: Any?, depth: Int = 0): Any? = if (v is Ref && depth < 32) resolve(objs[v.num]?.value, depth + 1) else v

        fun streamOf(v: Any?): ByteArray? {
            val o = (v as? Ref)?.let { objs[it.num] } ?: return null
            val d = o.value as? Map<*, *> ?: return null
            return decode(d, o.stream ?: return null)
        }

        fun dictOf(v: Any?): Map<*, *>? = resolve(v) as? Map<*, *>

        fun pageList(): List<Map<*, *>> {
            val out = ArrayList<Map<*, *>>()
            val seen = HashSet<Map<*, *>>()
            fun walk(node: Any?, inherited: Map<*, *>?, depth: Int) {
                if (depth > 64 || out.size >= MAX_PAGES) return
                val d = dictOf(node) ?: return
                if (!seen.add(d)) return
                val res = d["Resources"] ?: inherited?.get("Resources")
                val type = (d["Type"] as? Name)?.v
                if (type == "Pages" || (type == null && d["Kids"] != null)) {
                    val inh = if (res != null) mapOf("Resources" to res) else inherited
                    (resolve(d["Kids"]) as? List<*>)?.forEach { walk(it, inh, depth + 1) }
                } else if (type == "Page" || d["Contents"] != null) {
                    out += if (d["Resources"] == null && res != null) HashMap<Any?, Any?>(d).apply { put("Resources", res) } else d
                }
            }
            val root = dictOf(rootRef)
            if (root != null) walk(root["Pages"], null, 0)
            if (out.isEmpty()) {
                objs.keys.sorted().forEach { k ->
                    val d = objs[k]?.value as? Map<*, *>
                    if (d != null && (d["Type"] as? Name)?.v == "Page" && out.size < MAX_PAGES) out += d
                }
            }
            return out
        }

        fun pageText(page: Map<*, *>): String {
            val contents = resolve(page["Contents"])
            val data = ByteArrayOutputStream()
            val parts: List<Any?> = if (contents is List<*>) contents else listOf(page["Contents"])
            for (c in parts) streamOf(c)?.let { data.write(it); data.write(10) }
            val res = dictOf(page["Resources"])
            val sb = StringBuilder()
            Interp(this, sb).apply { run(data.toByteArray(), res, 0); endLine() }
            return sb.toString()
        }

        private val fontCache = HashMap<Any, Font>()
        fun font(ref: Any?): Font {
            val key: Any = ref ?: "null"
            fontCache[key]?.let { return it }
            val f = Font.from(this, dictOf(ref))
            fontCache[key] = f
            return f
        }
    }

    // ------------------------------------------------------------------ fonts
    private class Font(
        val twoByte: Boolean,
        val map: Map<Int, String>,
        val diffs: Map<Int, String>,
        /** Glyph widths in 1/1000 of the font size, by code; [defaultWidth] for the rest. */
        val widths: Map<Int, Double> = emptyMap(),
        val defaultWidth: Double = 500.0,
    ) {
        /** Advance of [bytes] in 1/1000 text-space units. */
        fun advance(bytes: ByteArray): Double {
            var w = 0.0
            if (twoByte) {
                var i = 0
                while (i + 1 < bytes.size) { w += widths[((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)] ?: defaultWidth; i += 2 }
            } else for (x in bytes) w += widths[x.toInt() and 0xFF] ?: defaultWidth
            return w
        }

        /** One string per glyph code (a ligature glyph can stand for several letters). */
        fun units(bytes: ByteArray): List<String> {
            val out = ArrayList<String>()
            if (twoByte) {
                var i = 0
                while (i + 1 < bytes.size) {
                    out += map[((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)] ?: ""
                    i += 2
                }
            } else for (x in bytes) { val c = x.toInt() and 0xFF; out += map[c] ?: diffs[c] ?: winAnsi(c) }
            return out
        }

        fun decode(bytes: ByteArray): String {
            val sb = StringBuilder()
            if (twoByte) {
                var i = 0
                while (i + 1 < bytes.size) {
                    val code = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
                    sb.append(map[code] ?: "") // no ToUnicode: CIDs are glyph ids, not text
                    i += 2
                }
            } else {
                for (x in bytes) {
                    val code = x.toInt() and 0xFF
                    val s = map[code] ?: diffs[code] ?: winAnsi(code)
                    sb.append(s)
                }
            }
            return sb.toString()
        }

        companion object {
            fun from(doc: Doc, d: Map<*, *>?): Font {
                if (d == null) return Font(false, emptyMap(), emptyMap())
                val enc = doc.resolve(d["Encoding"])
                val sub = (d["Subtype"] as? Name)?.v
                val twoByte = sub == "Type0" || (enc is Name && (enc.v.startsWith("Identity") || enc.v.endsWith("-H") || enc.v.endsWith("-V")))
                var cmapWidth = 0
                val map = HashMap<Int, String>()
                doc.streamOf(d["ToUnicode"])?.let { cmapWidth = parseCMap(it, map) }
                val diffs = HashMap<Int, String>()
                (enc as? Map<*, *>)?.let { e ->
                    (doc.resolve(e["Differences"]) as? List<*>)?.let { arr ->
                        var code = 0
                        for (x in arr) when (x) {
                            is Double -> code = x.toInt()
                            is Name -> { glyph(x.v)?.let { diffs[code] = it }; code++ }
                        }
                    }
                }
                // simple fonts (Type1, TrueType, Type3) always use one-byte codes, whatever their ToUnicode's codespace
                // says (Word writes <0000> <FFFF> there); composite (Type0) fonts use two unless their CMap says one
                val two = if (sub != null && sub != "Type0") false else if (cmapWidth == 1 && !(enc is Name && enc.v.startsWith("Identity"))) false else twoByte
                val widths = HashMap<Int, Double>()
                var dw = 500.0
                if (two) {
                    val desc = (doc.resolve(d["DescendantFonts"]) as? List<*>)?.firstOrNull()?.let { doc.dictOf(it) }
                    (doc.resolve(desc?.get("DW")) as? Double)?.let { dw = it } ?: run { dw = 1000.0 }
                    (doc.resolve(desc?.get("W")) as? List<*>)?.let { w ->
                        var i = 0
                        while (i < w.size && widths.size < 70_000) {
                            val first = (w[i] as? Double)?.toInt() ?: break
                            val next = doc.resolve(w.getOrNull(i + 1))
                            if (next is List<*>) {
                                next.forEachIndexed { k, x -> (doc.resolve(x) as? Double)?.let { widths[first + k] = it } }
                                i += 2
                            } else {
                                val last = (next as? Double)?.toInt() ?: break
                                val width = doc.resolve(w.getOrNull(i + 2)) as? Double ?: break
                                if (last - first in 0..65535) for (c in first..last) widths[c] = width
                                i += 3
                            }
                        }
                    }
                } else {
                    val first = (doc.resolve(d["FirstChar"]) as? Double)?.toInt() ?: 0
                    (doc.resolve(d["Widths"]) as? List<*>)?.forEachIndexed { k, x -> (doc.resolve(x) as? Double)?.let { widths[first + k] = it } }
                    (doc.dictOf(d["FontDescriptor"])?.get("MissingWidth") as? Double)?.let { dw = it }
                }
                return Font(two, map, diffs, widths, dw)
            }

            /** Fills [map] from a ToUnicode CMap; returns the code width in bytes (0 when unknown). */
            fun parseCMap(data: ByteArray, map: MutableMap<Int, String>): Int {
                val lx = Lexer(data)
                var width = 0
                val stack = ArrayList<Any?>()
                while (true) {
                    val t = lx.next()
                    if (t === Lexer.EOF) break
                    if (t is Op) {
                        when (t.v) {
                            "endcodespacerange" -> stack.firstOrNull { it is Str }?.let { if (width == 0) width = (it as Str).bytes.size }
                            "endbfchar" -> {
                                var i = 0
                                while (i + 1 < stack.size) {
                                    val a = stack[i] as? Str; val v = stack[i + 1]
                                    if (a != null) {
                                        if (width == 0) width = a.bytes.size
                                        when (v) {
                                            is Str -> map[num(a.bytes)] = utf16(v.bytes)
                                            is Name -> glyph(v.v)?.let { map[num(a.bytes)] = it }
                                        }
                                    }
                                    i += 2
                                }
                            }
                            "endbfrange" -> {
                                var i = 0
                                while (i + 2 < stack.size) {
                                    val lo = stack[i] as? Str; val hi = stack[i + 1] as? Str; val dst = stack[i + 2]
                                    if (lo != null && hi != null) {
                                        if (width == 0) width = lo.bytes.size
                                        val a = num(lo.bytes); val z = num(hi.bytes)
                                        if (z >= a && z - a <= 65535) {
                                            when (dst) {
                                                is Str -> {
                                                    val base = dst.bytes
                                                    for (c in a..z) {
                                                        val bb = base.copyOf()
                                                        // add (c - a) to the last byte(s)
                                                        var carry = c - a
                                                        var k = bb.size - 1
                                                        while (carry > 0 && k >= 0) {
                                                            val sum = (bb[k].toInt() and 0xFF) + carry
                                                            bb[k] = (sum and 0xFF).toByte(); carry = sum shr 8; k--
                                                        }
                                                        map[c] = utf16(bb)
                                                    }
                                                }
                                                is List<*> -> dst.forEachIndexed { j, x -> if (x is Str && a + j <= z) map[a + j] = utf16(x.bytes) }
                                            }
                                        }
                                    }
                                    i += 3
                                }
                            }
                        }
                        stack.clear()
                    } else stack += t
                }
                return width
            }

            fun num(b: ByteArray): Int { var v = 0; for (x in b) v = (v shl 8) or (x.toInt() and 0xFF); return v }

            fun utf16(b: ByteArray): String {
                if (b.size == 1) return (b[0].toInt() and 0xFF).toChar().toString()
                return String(if (b.size % 2 == 1) b.copyOf(b.size + 1) else b, Charsets.UTF_16BE).replace("\u0000", "")
            }

            private val GLYPHS = mapOf(
                "space" to " ", "exclam" to "!", "quotedbl" to "\"", "numbersign" to "#", "dollar" to "$", "percent" to "%",
                "ampersand" to "&", "quotesingle" to "'", "quoteright" to "’", "quoteleft" to "‘", "parenleft" to "(", "parenright" to ")",
                "asterisk" to "*", "plus" to "+", "comma" to ",", "hyphen" to "-", "minus" to "-", "period" to ".", "slash" to "/",
                "zero" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5", "six" to "6", "seven" to "7",
                "eight" to "8", "nine" to "9", "colon" to ":", "semicolon" to ";", "less" to "<", "equal" to "=", "greater" to ">",
                "question" to "?", "at" to "@", "bracketleft" to "[", "backslash" to "\\", "bracketright" to "]", "asciicircum" to "^",
                "underscore" to "_", "grave" to "`", "braceleft" to "{", "bar" to "|", "braceright" to "}", "asciitilde" to "~",
                "bullet" to "•", "endash" to "–", "emdash" to "—", "quotedblleft" to "“", "quotedblright" to "”", "fi" to "fi",
                "fl" to "fl", "ellipsis" to "…", "copyright" to "©", "registered" to "®", "degree" to "°", "trademark" to "™",
            )

            fun glyph(n: String): String? {
                GLYPHS[n]?.let { return it }
                if (n.length == 1 && n[0].isLetter()) return n
                if (n.startsWith("uni") && n.length >= 7) return n.substring(3, 7).toIntOrNull(16)?.toChar()?.toString()
                if (n.startsWith("u") && n.length in 5..7) return n.substring(1).toIntOrNull(16)?.let { String(Character.toChars(it)) }
                return null
            }

            fun winAnsi(c: Int): String = when (c) {
                in 0x20..0x7E -> c.toChar().toString()
                0x91 -> "‘"; 0x92 -> "’"; 0x93 -> "“"; 0x94 -> "”"; 0x95 -> "•"; 0x96 -> "–"; 0x97 -> "—"; 0x85 -> "…"
                0x80 -> "€"; 0x99 -> "™"
                in 0xA0..0xFF -> c.toChar().toString()
                9, 10, 13 -> " "
                else -> ""
            }
        }
    }

    // ------------------------------------------------------------------ content stream interpreter
    private class Interp(val doc: Doc, val main: StringBuilder) {
        private var font = Font(false, emptyMap(), emptyMap())
        private var fontSize = 10.0
        /** Horizontal scale of the text matrix (Tm a), to compare text-space and user-space distances. */
        private var scale = 1.0
        private var lineX = 0.0; private var lineY = Double.NaN
        /** Where the last shown text ended, in text space relative to the last positioning. */
        private var advance = 0.0

        /**
         * Marked content: Chromium («Save as PDF») draws right-to-left runs in visual order inside /ReversedChars and
         * gives odd glyphs an /ActualText. Glyphs inside a reversed run are kept as units (a ligature glyph is one unit).
         */
        private class Mark(val reversed: Boolean, val actual: String?) { val units = ArrayList<String>() }
        private val marks = ArrayList<Mark>()
        private fun sink(): Mark? = marks.lastOrNull { it.reversed || it.actual != null }
        private val suppressed get() = marks.any { it.actual != null }

        /** The current line as pieces (text, came from a reversed run); plain text collects in [plain]. */
        private val pieces = ArrayList<Pair<String, Boolean>>()
        private val plain = StringBuilder()
        private var lineHasReversed = false

        private fun lastChar(): Char? = plain.lastOrNull() ?: pieces.lastOrNull()?.first?.lastOrNull() ?: main.lastOrNull()

        private fun flushPlain() { if (plain.isNotEmpty()) { pieces += plain.toString() to false; plain.setLength(0) } }

        /** Ends the line: a right-to-left line drawn run by run in visual order gets its runs back in reading order. */
        fun endLine() {
            flushPlain()
            if (pieces.isEmpty()) return
            val ordered = if (lineHasReversed && rtlDominant(pieces.joinToString("") { it.first })) pieces.asReversed() else pieces
            val line = ordered.joinToString("") { it.first }.replace(Regex(" {2,}"), " ").trim()
            if (line.isNotEmpty()) {
                if (main.isNotEmpty() && main.last() != '\n') main.append('\n')
                main.append(line)
            }
            pieces.clear(); lineHasReversed = false
        }

        private fun newline() {
            val m = sink()
            // a run that has not drawn anything yet belongs to the next line: end the current one
            if (m != null && m.units.isNotEmpty()) { if (m.units.last() != "\n") m.units += "\n"; return }
            endLine()
        }

        private fun space() {
            val m = sink()
            if (m != null && m.units.isNotEmpty()) { if (m.units.last() != " ") m.units += " "; return }
            val c = lastChar()
            if (c != null && c != ' ' && c != '\n') plain.append(' ')
        }

        private fun show(bytes: ByteArray) {
            advance += font.advance(bytes) / 1000.0 * fontSize
            if (suppressed) return
            val m = sink()
            if (m != null) m.units += font.units(bytes) else plain.append(font.decode(bytes))
        }

        /** Text that a closed mark produced: into the enclosing reversed run, or onto the line. */
        private fun emit(text: String, fromReversed: Boolean) {
            val m = sink()
            if (m != null) { if (m.actual == null) m.units += text; return }
            if (fromReversed) { flushPlain(); pieces += text to true; lineHasReversed = true } else plain.append(text)
        }

        private fun closeMark(m: Mark) {
            when {
                m.actual != null -> emit(m.actual, false)
                m.reversed -> emit(reverseUnits(m.units), true)
                else -> Unit
            }
        }

        /** A move by (dx, dy) in text space from the last positioning. */
        private fun moveBy(dx: Double, dy: Double) {
            if (kotlin.math.abs(dy) > 0.25 * fontSize.coerceAtLeast(1.0)) newline()
            else if (dx - advance > 0.15 * fontSize || dx < -0.5) space()
            advance = 0.0
        }

        fun run(data: ByteArray, res: Map<*, *>?, depth: Int) {
            if (depth > 8) return
            val fonts = doc.dictOf(res?.get("Font"))
            val xobjs = doc.dictOf(res?.get("XObject"))
            val lx = Lexer(data)
            val ops = ArrayList<Any?>()
            val markBase = marks.size
            var guard = 0
            while (guard++ < 5_000_000) {
                val t = lx.next()
                if (t === Lexer.EOF) break
                if (t !is Op) { if (t !== Lexer.DICT_END && t !== Lexer.ARRAY_END) ops += t; continue }
                when (t.v) {
                    "BI" -> { // inline image: skip to EI
                        val s = String(data, lx.pos, data.size - lx.pos, Charsets.ISO_8859_1)
                        val e = Regex("\\sEI[\\s]").find(s)
                        lx.pos = if (e != null) lx.pos + e.range.last else data.size
                    }
                    "BMC", "BDC" -> {
                        val tag = (ops.getOrNull(if (t.v == "BMC") ops.size - 1 else ops.size - 2) as? Name)?.v
                        val props = if (t.v == "BDC") doc.dictOf(ops.lastOrNull()) else null
                        val actual = (props?.get("ActualText") as? Str)?.let { Font.utf16(it.bytes.let { b -> if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) b.copyOfRange(2, b.size) else b }) }
                        marks += Mark(tag == "ReversedChars", if (suppressed) null else actual)
                    }
                    "EMC" -> if (marks.size > markBase) closeMark(marks.removeAt(marks.size - 1))
                    "Tf" -> {
                        val name = ops.getOrNull(ops.size - 2) as? Name
                        (ops.lastOrNull() as? Double)?.let { fontSize = it }
                        if (name != null) font = doc.font(fonts?.get(name.v))
                    }
                    "Tj" -> (ops.lastOrNull() as? Str)?.let { show(it.bytes) }
                    "'", "\"" -> { newline(); advance = 0.0; (ops.lastOrNull() as? Str)?.let { show(it.bytes) } }
                    "TJ" -> (ops.lastOrNull() as? List<*>)?.forEach { x ->
                        when (x) {
                            is Str -> show(x.bytes)
                            is Double -> { if (x < -180) space(); advance -= x / 1000.0 * fontSize }
                        }
                    }
                    "Td", "TD" -> {
                        val ty = ops.getOrNull(ops.size - 1) as? Double ?: 0.0
                        val tx = ops.getOrNull(ops.size - 2) as? Double ?: 0.0
                        moveBy(tx, ty)
                        lineX += tx * scale; lineY = (if (lineY.isNaN()) 0.0 else lineY) + ty * scale
                    }
                    "Tm" -> {
                        val y = ops.getOrNull(ops.size - 1) as? Double
                        val x = ops.getOrNull(ops.size - 2) as? Double
                        val a = ops.getOrNull(ops.size - 6) as? Double
                        if (y != null && x != null) {
                            if (lineY.isNaN()) Unit
                            else if (kotlin.math.abs(y - lineY) > 0.25 * fontSize * kotlin.math.abs(scale)) newline()
                            else moveBy((x - lineX) / (if (scale == 0.0) 1.0 else scale), 0.0)
                            lineX = x; lineY = y; advance = 0.0
                        }
                        if (a != null && a != 0.0) scale = kotlin.math.abs(a)
                    }
                    "T*" -> { newline(); advance = 0.0 }
                    "BT" -> scale = 1.0
                    "ET" -> space()
                    "Do" -> {
                        val n = ops.lastOrNull() as? Name
                        val ref = n?.let { xobjs?.get(it.v) }
                        val d = doc.dictOf(ref)
                        if (d != null && (d["Subtype"] as? Name)?.v == "Form") {
                            doc.streamOf(ref)?.let { s ->
                                val saved = font
                                run(s, doc.dictOf(d["Resources"]) ?: res, depth + 1)
                                font = saved
                            }
                        }
                    }
                }
                ops.clear()
            }
            // unbalanced marked content at the end of a stream
            while (marks.size > markBase) closeMark(marks.removeAt(marks.size - 1))
        }

        fun rtlDominant(t: String): Boolean {
            var rtl = 0; var ltr = 0
            for (c in t) when (Character.getDirectionality(c)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> rtl++
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> ltr++
            }
            return rtl > ltr
        }

        private fun ltrUnit(u: String): Boolean = u.isNotEmpty() && u.all { c ->
            Character.getDirectionality(c).let {
                it == Character.DIRECTIONALITY_LEFT_TO_RIGHT || it == Character.DIRECTIONALITY_EUROPEAN_NUMBER ||
                    it == Character.DIRECTIONALITY_ARABIC_NUMBER || it == Character.DIRECTIONALITY_EUROPEAN_NUMBER_SEPARATOR ||
                    it == Character.DIRECTIONALITY_COMMON_NUMBER_SEPARATOR
            }
        }

        /**
         * Glyph units drawn in visual (left-to-right) order for a right-to-left run: reversed, except that runs of
         * digits and Latin letters (numbers, names) keep their own order.
         */
        fun reverseUnits(units: List<String>): String {
            val r = units.asReversed()
            val out = StringBuilder()
            var i = 0
            while (i < r.size) {
                if (ltrUnit(r[i])) {
                    var j = i
                    while (j < r.size && ltrUnit(r[j])) j++
                    for (k in j - 1 downTo i) out.append(r[k])
                    i = j
                } else { out.append(r[i]); i++ }
            }
            return out.toString()
        }
    }

    // ------------------------------------------------------------------ filters
    private fun decode(d: Map<*, *>, raw: ByteArray): ByteArray? {
        val f = d["Filter"]
        val filters: List<String> = when (f) {
            is Name -> listOf(f.v)
            is List<*> -> f.mapNotNull { (it as? Name)?.v }
            else -> emptyList()
        }
        var data = raw
        for (name in filters) {
            data = when (name) {
                "FlateDecode", "Fl" -> inflate(data) ?: return null
                "ASCIIHexDecode", "AHx" -> asciiHex(data)
                "ASCII85Decode", "A85" -> ascii85(data)
                else -> return null // DCT/JPX images, LZW, CCITT: not text
            }
        }
        return data
    }

    fun inflate(data: ByteArray): ByteArray? {
        val inf = Inflater()
        return try {
            inf.setInput(data)
            val out = ByteArrayOutputStream(data.size * 3)
            val buf = ByteArray(16 * 1024)
            while (!inf.finished()) {
                val n = try { inf.inflate(buf) } catch (_: Exception) { break } // keep what decoded before a broken tail
                if (n == 0) { if (inf.needsInput() || inf.needsDictionary()) break }
                out.write(buf, 0, n)
                if (out.size() > MAX_INFLATED) break
            }
            out.toByteArray()
        } finally {
            inf.end()
        }
    }

    private fun asciiHex(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var hi = -1
        for (x in data) {
            val c = x.toInt() and 0xFF
            if (c == '>'.code) break
            val d = Character.digit(c, 16)
            if (d < 0) continue
            if (hi < 0) hi = d else { out.write(hi * 16 + d); hi = -1 }
        }
        if (hi >= 0) out.write(hi * 16)
        return out.toByteArray()
    }

    private fun ascii85(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val group = IntArray(5); var n = 0
        var i = 0
        val s = String(data, Charsets.ISO_8859_1).let { if (it.startsWith("<~")) it.substring(2) else it }
        while (i < s.length) {
            val c = s[i++]
            if (c == '~') break
            if (c.isWhitespace()) continue
            if (c == 'z' && n == 0) { repeat(4) { out.write(0) }; continue }
            if (c !in '!'..'u') continue
            group[n++] = c - '!'
            if (n == 5) {
                var v = 0L; for (k in 0 until 5) v = v * 85 + group[k]
                for (k in 3 downTo 0) out.write(((v shr (8 * k)) and 0xFF).toInt())
                n = 0
            }
        }
        if (n > 1) {
            for (k in n until 5) group[k] = 84
            var v = 0L; for (k in 0 until 5) v = v * 85 + group[k]
            for (k in 3 downTo 4 - (n - 1)) out.write(((v shr (8 * k)) and 0xFF).toInt())
        }
        return out.toByteArray()
    }
}
