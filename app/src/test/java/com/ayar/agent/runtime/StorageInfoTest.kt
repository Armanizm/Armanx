package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 4.3 Settings › Storage: offline Wikipedia files with their real size, Persian first. */
class StorageInfoTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun rowsSortedPersianFirstThenBySize() {
        val r = StorageInfo.rows(Toolkit.ZIM_DIR, listOf(
            "wikipedia_en_top1m_mini_2026-11.zim" to 4_900_000_000L,
            "wikipedia_fa_all_mini_2026-12.zim" to 3_500_000_000L,
            "wikipedia_en_top_mini_2026-09.zim" to 300_000_000L,
            "notes.txt" to 10L,
            "my_own.zim" to 5L,
            "wikipedia_fa_top_mini_2026-07a.zim.part" to 7L,
        ))
        assertEquals(listOf("fa", "fa", "en", "en", "?"), r.map { it.lang })
        assertEquals("wikipedia_fa_all_mini_2026-12.zim", r[0].name)
        assertEquals(Toolkit.ZIM_DIR + "/wikipedia_en_top1m_mini_2026-11.zim", r[2].path)
        assertFalse(r.any { it.name == "notes.txt" })
    }

    @Test fun readsTheFolderAndDeletesWithThePart() {
        val d = tmp.newFolder("zim")
        java.io.File(d, "wikipedia_en_top_mini_2026-09.zim").writeBytes(ByteArray(1234))
        java.io.File(d, "wikipedia_en_top_mini_2026-09.zim.part").writeBytes(ByteArray(3))
        val z = StorageInfo.zims(d)
        assertEquals(2, z.size)
        assertEquals(1234L, z.first { it.name.endsWith(".zim") }.bytes)
        assertTrue(StorageInfo.delete(java.io.File(z.first { it.name.endsWith(".zim") }.path)))
        assertEquals(0, d.list()!!.size)
        assertEquals(0, StorageInfo.zims(java.io.File(d, "missing")).size)
    }
}
