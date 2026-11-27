package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class PopularPageModelTest {
    @Test
    fun `popular page has exactly four editorial streams and no filters`() {
        assertEquals(
            listOf("popular_movies", "popular_tv", "latest_movies", "latest_tv"),
            popularShelfIds(),
        )
    }
}
