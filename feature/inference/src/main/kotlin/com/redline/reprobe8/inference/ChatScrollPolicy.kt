package com.redline.reprobe8.inference

/**
 * Decides whether the chat list should keep following streaming output.
 *
 * A user drag disables auto-follow immediately; when scrolling settles,
 * auto-follow re-enables only if the list is at the bottom. Programmatic
 * scrolls from streaming do not emit drag interactions and stay enabled.
 */
internal fun nextAutoFollow(
    currentlyFollowing: Boolean,
    scrolling: Boolean,
    atBottom: Boolean,
    userDragStarted: Boolean = false,
    resetToTail: Boolean = false,
): Boolean = when {
    resetToTail -> true
    userDragStarted -> false
    !scrolling -> atBottom
    else -> currentlyFollowing
}
