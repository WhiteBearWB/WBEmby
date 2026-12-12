package com.whitebear.emby.ui.screens.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailFocusNavigationTest {
    @Test
    fun `movie moves upward through cast and options to playback`() {
        val blocks = listOf(ActionsIndex, OptionsIndex, PeopleIndex, SimilarIndex)
        assertEquals(PeopleIndex, detailAdjacentBlock(blocks, SimilarIndex, -1))
        assertEquals(OptionsIndex, detailAdjacentBlock(blocks, PeopleIndex, -1))
        assertEquals(ActionsIndex, detailAdjacentBlock(blocks, OptionsIndex, -1))
        assertEquals(SimilarIndex, detailAdjacentBlock(blocks, PeopleIndex, 1))
        assertNull(detailAdjacentBlock(blocks, SimilarIndex, 1))
    }

    @Test
    fun `missing cast and empty episodes do not create dead focus targets`() {
        val movie = listOf(ActionsIndex, OptionsIndex, SimilarIndex)
        assertEquals(OptionsIndex, detailAdjacentBlock(movie, SimilarIndex, -1))
        val series = listOf(ActionsIndex, OptionsIndex, SeasonsIndex, PeopleIndex)
        assertEquals(SeasonsIndex, detailAdjacentBlock(series, PeopleIndex, -1))
        assertEquals(OptionsIndex, detailAdjacentBlock(series, SeasonsIndex, -1))
        assertNull(detailAdjacentBlock(series, EpisodesIndex, 1))
        assertNull(detailAdjacentBlock(series, ActionsIndex, -1))
    }
}
