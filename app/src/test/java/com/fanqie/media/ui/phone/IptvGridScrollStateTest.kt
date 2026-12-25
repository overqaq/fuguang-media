package com.fanqie.media.ui.phone

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Item 19 ②: expanding the player used to scroll the channel grid back to the
 * top, and an activity rebuild reset the grid because the state was only
 * `remember`ed. [IptvGridScrollState.Saver] must round-trip the scroll position
 * through the saveable registry.
 */
class IptvGridScrollStateTest {

    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    @Test
    fun savesAndRestoresFirstVisibleRow() {
        val scrolled = LazyGridState(
            firstVisibleItemIndex = 37,
            firstVisibleItemScrollOffset = 240,
        )

        val saved = with(IptvGridScrollState.Saver) { scope.save(scrolled) }
        assertNotNull("saver produced no value", saved)

        val restored = IptvGridScrollState.Saver.restore(saved!!)
        assertNotNull("saver did not restore a grid state", restored)
        assertEquals(37, restored!!.firstVisibleItemIndex)
        assertEquals(240, restored.firstVisibleItemScrollOffset)
    }

    @Test
    fun restoresTopOfList() {
        val saved = with(IptvGridScrollState.Saver) { scope.save(LazyGridState(0, 0)) }
        val restored = IptvGridScrollState.Saver.restore(saved!!)!!
        assertEquals(0, restored.firstVisibleItemIndex)
        assertEquals(0, restored.firstVisibleItemScrollOffset)
    }

    @Test
    fun negativeValuesAreClamped() {
        val restored = IptvGridScrollState.Saver.restore(listOf(-4, -9))!!
        assertEquals(0, restored.firstVisibleItemIndex)
        assertEquals(0, restored.firstVisibleItemScrollOffset)
    }
}
