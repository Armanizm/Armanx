package com.ayar.agent.chat

import com.ayar.agent.chat.HomeModel.Ask
import com.ayar.agent.chat.HomeModel.Conv
import com.ayar.agent.chat.HomeModel.Filter
import com.ayar.agent.chat.HomeModel.Kind
import com.ayar.agent.chat.HomeModel.Live
import com.ayar.agent.chat.HomeModel.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.5 Home «گفتگوها»: grouping into «همین حالا» / «اخیر», filters, counts, labels. */
class HomeModelTest {
    private val now = 1_800_000_000_000L
    private val all = listOf(
        Conv("s1", Kind.ONLINE, "Run the tests", "oc_app", "", now - 5 * 60_000, Live.NEEDS_YOU, Ask.Online("p1", "npm test")),
        Conv("c1", Kind.OFFLINE, "سلام", null, "سلام! چه کمکی؟", now - 86_400_000L),
        Conv("g1", Kind.GOAL, "مرتب کردن دانلودها", null, "", now - 1_000, Live.WORKING, onlineGoal = false),
        Conv("p1", Kind.PROJECT, "تحلیل سورس", "site", "آماده است", now - 2 * 86_400_000L),
        Conv("s2", Kind.ONLINE, "Fix the login bug", "site", "", now - 3 * 86_400_000L),
        Conv("g2", Kind.GOAL, "گزارش هفتگی", null, "", now - 4 * 86_400_000L, onlineGoal = true),
    )

    @Test fun sectionsPutLiveWorkFirstAndApprovalsOnTop() {
        val s = HomeModel.sections(all, Filter())
        assertEquals(listOf("s1", "g1"), s.now.map { it.id }) // needs-you before working, even though older
        assertEquals(listOf("c1", "p1", "s2", "g2"), s.recent.map { it.id })
        assertEquals(6, s.total)
        assertEquals(2, s.running)
        assertEquals(listOf("oc_app", "site"), s.projects) // newest activity first
    }

    @Test fun recentIsCappedButTotalCountsEverything() {
        val many = (1..20).map { Conv("x$it", Kind.OFFLINE, "chat $it", null, "", now - it * 1000L) }
        val s = HomeModel.sections(many, Filter(), recentMax = 8)
        assertEquals(8, s.recent.size); assertEquals(20, s.total)
        assertEquals("x1", s.recent.first().id)
        assertEquals(20, HomeModel.everything(many, Filter()).size)
    }

    @Test fun placeFilterUsesTheGoalsModel() {
        val on = HomeModel.filter(all, Filter(place = Place.ONLINE)).map { it.id }
        assertEquals(listOf("s1", "s2", "g2"), on)
        val off = HomeModel.filter(all, Filter(place = Place.OFFLINE)).map { it.id }
        assertEquals(listOf("c1", "g1", "p1"), off)
    }

    @Test fun projectRunningAndSearchFilters() {
        assertEquals(listOf("p1", "s2"), HomeModel.filter(all, Filter(project = "site")).map { it.id })
        assertEquals(listOf("s1", "g1"), HomeModel.filter(all, Filter(runningOnly = true)).map { it.id })
        // Arabic ي/ك, ZWNJ and digits do not matter
        assertEquals(listOf("g1"), HomeModel.filter(all, Filter(query = "دانلود")).map { it.id })
        assertEquals(listOf("g1"), HomeModel.filter(all, Filter(query = "مرتب كردن")).map { it.id })
        assertEquals(listOf("p1"), HomeModel.filter(all, Filter(query = "آماده")).map { it.id })
        assertTrue(HomeModel.filter(all, Filter(query = "nothing here")).isEmpty())
        // the running chip counts within the place/project choice, not the search
        val s = HomeModel.sections(all, Filter(place = Place.ONLINE, query = "zzz"))
        assertEquals(1, s.running); assertEquals(0, s.total)
        assertEquals(0, HomeModel.sections(all, Filter(project = "site")).running)
    }

    @Test fun relativeTimesInPersianAndEnglish() {
        assertEquals("همین حالا", HomeModel.ago(now - 10_000, now))
        assertEquals("۵ دقیقه", HomeModel.ago(now - 5 * 60_000, now))
        assertEquals("۲ ساعت", HomeModel.ago(now - 2 * 3_600_000, now))
        assertEquals("دیروز", HomeModel.ago(now - 30 * 3_600_000L, now))
        assertEquals("۳ روز", HomeModel.ago(now - 3 * 86_400_000L, now))
        assertEquals("۲ هفته", HomeModel.ago(now - 15 * 86_400_000L, now))
        assertEquals("۴ ماه", HomeModel.ago(now - 125 * 86_400_000L, now))
        assertEquals("5m", HomeModel.ago(now - 5 * 60_000, now, fa = false))
        assertEquals("1d", HomeModel.ago(now - 30 * 3_600_000L, now, fa = false))
        assertEquals("", HomeModel.ago(0, now))
    }

    @Test fun sublineMergeAndColours() {
        assertEquals("oc_app", HomeModel.subline(all[0]))
        assertEquals("site · آماده است", HomeModel.subline(all[3]))
        assertEquals("سلام! چه کمکی؟", HomeModel.subline(all[1]))
        val m = HomeModel.merge(listOf(all[0]), listOf(all[0].copy(title = "dup"), all[1]))
        assertEquals(listOf("Run the tests", "سلام"), m.map { it.title })
        assertEquals(HomeModel.colorSlot("site"), HomeModel.colorSlot("site"))
        assertTrue(HomeModel.colorSlot("oc_app") in 0 until 8)
        assertEquals(0, HomeModel.colorSlot(null))
    }

    @Test fun lastLineIsOneCleanLine() {
        assertEquals("Hello world", HomeModel.lastLine("```kotlin\nx\n```\n**Hello**   world\nmore"))
        assertEquals("عنوان", HomeModel.lastLine("# عنوان\nمتن"))
        val long = HomeModel.lastLine("a".repeat(200), 20)
        assertEquals(20, long.length); assertTrue(long.endsWith("…"))
        assertFalse(HomeModel.lastLine("📎 file.pdf\nسؤال").startsWith("📎"))
    }
}
