package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PollinationsImageApiTest {
    @Test fun parses_live_image_catalog_without_duplicates() {
        val models = PollinationsImageApi.parseImageModels(
            """{"data":[{"id":"publisher/fast","name":"Fast"},{"id":"publisher/fast","name":"Duplicate"},{"id":"paid/model","paid_only":true},{"model":"community/artist/model","title":"Community"}]}"""
        )
        assertEquals(listOf("publisher/fast", "community/artist/model"), models.map { it.id })
        assertEquals("Fast", models.first().name)
    }

    @Test fun accepts_catalogues_that_use_name_as_the_model_id() {
        val models = PollinationsImageApi.parseImageModels(
            """{"data":[{"name":"community/artist/portrait","title":"Portrait Studio","source":"community","description":"A community image model","health":{"status":"degraded"}}]}"""
        )
        assertEquals(1, models.size)
        assertEquals("community/artist/portrait", models.single().id)
        assertEquals("Portrait Studio", models.single().name)
        assertEquals("community", models.single().source)
        assertEquals("degraded", models.single().health)
    }

    @Test fun empty_or_invalid_catalog_is_safe() {
        assertTrue(PollinationsImageApi.parseImageModels("not-json").isEmpty())
        assertTrue(PollinationsImageApi.parseImageModels("""{"data":[]}""").isEmpty())
    }

    @Test fun redirects_must_remain_on_pollinations_https_hosts() {
        assertTrue(PollinationsImageApi.urlAllowed("https://gen.pollinations.ai/image/test"))
        assertTrue(PollinationsImageApi.urlAllowed("https://image.pollinations.ai/prompt/test"))
        assertTrue(PollinationsImageApi.urlAllowed("https://media.pollinations.ai/file.png"))
        assertTrue(PollinationsImageApi.urlAllowed("https://enter.pollinations.ai/api/device/token"))
        assertFalse(PollinationsImageApi.urlAllowed("http://gen.pollinations.ai/image/test"))
        assertFalse(PollinationsImageApi.urlAllowed("https://gen.pollinations.ai:8443/image/test"))
        assertFalse(PollinationsImageApi.urlAllowed("https://user@gen.pollinations.ai/image/test"))
        assertFalse(PollinationsImageApi.urlAllowed("https://evil.example/image.png"))
        assertFalse(PollinationsImageApi.urlAllowed("https://gen.pollinations.ai.evil.example/image.png"))
    }
}
