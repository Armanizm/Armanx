package com.ayar.agent.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/** 2.7: the built-in PDF text reader of the offline chat, on small PDFs built here byte by byte. */
class PdfTextTest {
    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(); d.setInput(b); d.finish()
        val out = ByteArrayOutputStream(); val buf = ByteArray(4096)
        while (!d.finished()) { val n = d.deflate(buf); out.write(buf, 0, n) }
        d.end(); return out.toByteArray()
    }

    /** Objects are dictionaries (String) or (dictionary, stream bytes); numbered from 1; object 1 is the catalog. */
    private fun pdf(objs: List<Any>, trailerExtra: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n")
        val offsets = ArrayList<Int>()
        objs.forEachIndexed { i, o ->
            offsets += out.size()
            w("${i + 1} 0 obj\n")
            when (o) {
                is String -> w(o)
                is Pair<*, *> -> {
                    val data = o.second as ByteArray
                    w((o.first as String).replace("LEN", data.size.toString()))
                    w("\nstream\n"); out.write(data); w("\nendstream")
                }
            }
            w("\nendobj\n")
        }
        val xref = out.size()
        w("xref\n0 ${objs.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { w(String.format("%010d 00000 n \n", it)) }
        w("trailer\n<< /Size ${objs.size + 1} /Root 1 0 R $trailerExtra>>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    @Test fun simpleTextPdf() {
        val content = "BT /F1 12 Tf 72 720 Td (Hello World) Tj 0 -14 Td (Second \\(line\\)) Tj ET".toByteArray()
        val bytes = pdf(listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
            "<< /Length LEN >>" to content,
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        ))
        val r = PdfText.extract(bytes)
        assertEquals(1, r.pages)
        assertEquals("Hello World\nSecond (line)", r.text)
    }

    @Test fun compressedCidFontWithToUnicodeAndTwoPages() {
        // CID 1 → س, 2 → ل, 3 → ا, 4 → م (bfrange), 5 → space; Identity-H two-byte codes
        val cmap = """
            /CIDInit /ProcSet findresource begin
            12 dict begin begincmap
            1 begincodespacerange <0000> <FFFF> endcodespacerange
            2 beginbfchar <0001> <0633> <0002> <0644> endbfchar
            1 beginbfrange <0003> <0004> [<0627> <0645>] endbfrange
            1 beginbfchar <0005> <0020> endbfchar
            endcmap CMapName currentdict /CMap defineresource pop end end
        """.trimIndent().toByteArray()
        val page1 = "BT /F1 14 Tf 100 700 Td <0001000200030004> Tj ET".toByteArray()
        val page2 = "BT /F1 14 Tf 1 0 0 1 50 600 Tm [<0004>-50<0003>] TJ 1 0 0 1 50 580 Tm <00010005> Tj ET".toByteArray()
        val bytes = pdf(listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /Resources << /Font << /F1 7 0 R >> >> >>",
            "<< /Type /Page /Parent 2 0 R /Contents 5 0 R >>", // resources inherited from the page tree
            "<< /Type /Page /Parent 2 0 R /Contents [6 0 R] >>",
            "<< /Length LEN /Filter /FlateDecode >>" to deflate(page1),
            "<< /Length LEN /Filter [/FlateDecode] >>" to deflate(page2),
            "<< /Type /Font /Subtype /Type0 /BaseFont /Vazir /Encoding /Identity-H /DescendantFonts [] /ToUnicode 8 0 R >>",
            "<< /Length LEN /Filter /FlateDecode >>" to deflate(cmap),
        ))
        val r = PdfText.extract(bytes)
        assertEquals(2, r.pages)
        assertEquals("[1]\nسلام\n\n[2]\nما\nس", r.text)
    }

    @Test fun objectStreamsAndXObjectForms() {
        // the font lives inside a compressed object stream (PDF 1.5); the text is drawn by a form XObject
        val fontObj = "<< /Type /Font /Subtype /Type1 /BaseFont /Courier /Encoding << /Differences [65 /uni0628 /space] >> >>"
        val header = "9 0 "
        val objStm = (header + fontObj).toByteArray()
        val form = "BT /F2 10 Tf 0 0 Td (AB) Tj ET".toByteArray()
        val page = "q /Fm1 Do Q".toByteArray()
        val bytes = pdf(listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /Contents 4 0 R /Resources << /XObject << /Fm1 5 0 R >> >> >>",
            "<< /Length LEN >>" to page,
            "<< /Type /XObject /Subtype /Form /BBox [0 0 100 100] /Resources << /Font << /F2 9 0 R >> >> /Length LEN /Filter /FlateDecode >>" to deflate(form),
            "<< /Type /ObjStm /N 1 /First ${header.length} /Length LEN /Filter /FlateDecode >>" to deflate(objStm),
        ))
        assertEquals("ب", PdfText.extract(bytes).text)
    }

    @Test fun presentationFormsAreFolded() {
        // ﺳﻼﻡ (Arabic presentation forms) comes out as normal letters
        val content = "BT /F1 12 Tf <FEB3FEFCFEE1> Tj ET".toByteArray()
        val cmap = "1 begincodespacerange <0000> <FFFF> endcodespacerange 3 beginbfchar <FEB3> <FEB3> <FEFC> <FEFC> <FEE1> <FEE1> endbfchar".toByteArray()
        val bytes = pdf(listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
            "<< /Length LEN >>" to content,
            "<< /Type /Font /Subtype /Type0 /Encoding /Identity-H /ToUnicode 6 0 R >>",
            "<< /Length LEN >>" to cmap,
        ))
        assertEquals("سلام", PdfText.extract(bytes).text)
    }

    @Test fun chromiumVisualOrderPersian() {
        // «Save as PDF» in Chrome: each right-to-left run is drawn left to right inside /ReversedChars, the runs of a
        // line in visual order, a ligature glyph (لا) with an /ActualText
        val cmap = ("1 begincodespacerange <0000> <FFFF> endcodespacerange 7 beginbfchar <0001> <0627> <0002> <06CC> " +
            "<0003> <0646> <0004> <062F> <0005> <0645> <0006> <0633> <0009> <06440627> endbfchar").toByteArray()
        val content = ("BT /ReversedChars BMC /F1 10 Tf 1 0 0 1 50 700 Tm <0001000200030004> Tj EMC ET\n" +
            "BT /ReversedChars BMC /F1 10 Tf 1 0 0 1 100 700 Tm <0005> Tj /Span <</ActualText <FEFF06440627> >> BDC <0009> Tj EMC " +
            "<0006> Tj EMC ET\n" +
            "BT /ReversedChars BMC /F1 10 Tf 1 0 0 1 60 680 Tm <0006> Tj 10 0 Td <0001> Tj EMC ET").toByteArray()
        val bytes = pdf(listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
            "<< /Length LEN >>" to content,
            "<< /Type /Font /Subtype /Type0 /Encoding /Identity-H /ToUnicode 6 0 R >>",
            "<< /Length LEN >>" to cmap,
        ))
        assertEquals("سلام دنیا\nاس", PdfText.extract(bytes).text)
    }

    @Test fun encryptedAndNotPdf() {
        val bytes = pdf(listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [] /Count 0 >>"), "/Encrypt 3 0 R ")
        assertTrue(PdfText.extract(bytes).encrypted)
        val r = PdfText.extract("just some text".toByteArray())
        assertTrue(r.notPdf)
        assertEquals("", r.text)
    }

    @Test fun brokenFilesNeverThrow() {
        val good = pdf(listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Contents 4 0 R >>",
            "<< /Length LEN /Filter /FlateDecode >>" to deflate("BT (x) Tj ET".toByteArray()),
        ))
        for (cut in listOf(20, good.size / 2, good.size - 30)) {
            val r = PdfText.extract(good.copyOf(cut)) // truncated download
            assertFalse(r.encrypted)
        }
        assertEquals(0, PdfText.extract("%PDF-1.4\n1 0 obj << /Kids [ 2 0 R ".toByteArray()).pages)
    }
}
