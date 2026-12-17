package com.redline.reprobe8.inference

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatScrollPolicyTest {

    @Test
    fun `starts following and resets for a new turn`() {
        assertTrue(
            nextAutoFollow(
                currentlyFollowing = false,
                scrolling = false,
                atBottom = false,
                resetToTail = true,
            ),
        )
    }

    @Test
    fun `user drag disables auto-follow while an ongoing scroll keeps its state`() {
        assertFalse(
            nextAutoFollow(
                currentlyFollowing = true,
                scrolling = true,
                atBottom = true,
                userDragStarted = true,
            ),
        )
        assertTrue(
            nextAutoFollow(
                currentlyFollowing = true,
                scrolling = true,
                atBottom = true,
            ),
        )
        assertFalse(
            nextAutoFollow(
                currentlyFollowing = false,
                scrolling = true,
                atBottom = false,
            ),
        )
    }

    @Test
    fun `closing or clearing search restores auto follow`() {
        assertFalse(
            autoFollowAfterSearchChange(
                currentlyFollowing = true,
                searchActive = true,
                searchQueryBlank = false,
                searchOpen = true,
            ),
        )
        assertTrue(
            autoFollowAfterSearchChange(
                currentlyFollowing = false,
                searchActive = false,
                searchQueryBlank = true,
                searchOpen = false,
            ),
        )
        assertTrue(
            autoFollowAfterSearchChange(
                currentlyFollowing = false,
                searchActive = false,
                searchQueryBlank = true,
                searchOpen = true,
            ),
        )
    }

    @Test
    fun `settled scroll re-enables follow only when at the bottom`() {
        assertTrue(
            nextAutoFollow(
                currentlyFollowing = false,
                scrolling = false,
                atBottom = true,
            ),
        )
        assertFalse(
            nextAutoFollow(
                currentlyFollowing = true,
                scrolling = false,
                atBottom = false,
            ),
        )
    }
}
