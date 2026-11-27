package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class EditorialFocusTest {
    @Test
    fun `rapid focus changes settle on the last title`() {
        assertEquals("third", heroAfterFocusDelay(listOf("first", "second", "third")))
        assertEquals(null, heroAfterFocusDelay(emptyList()))
    }

    @Test
    fun `focus never changes editorial card dimensions`() {
        for (layout in EditorialShelfLayout.entries) {
            assertEquals(editorialCardDimensions(layout, focused = false), editorialCardDimensions(layout, focused = true))
        }
        assertEquals(EditorialCardDimensions(116, 174), editorialCardDimensions(EditorialShelfLayout.POSTER, false))
        assertEquals(EditorialCardDimensions(300, 169), editorialCardDimensions(EditorialShelfLayout.LANDSCAPE, false))
    }
}
