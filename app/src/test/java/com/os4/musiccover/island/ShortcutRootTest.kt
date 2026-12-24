package com.os4.musiccover.island

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ShortcutRootTest {
    private class Node(var parent: Node? = null)

    private val host = Node()
    private val root = Node(host)
    private val bottom = Node(root)
    private val button = Node(bottom)

    @Test fun coldStartDoesNotNeedAVisiblePill() {
        assertSame(root, shortcutRoot(button, host, null, Node::parent) { it === root })
    }

    @Test fun liveCacheSkipsResourceLookups() {
        assertSame(root, shortcutRoot(button, host, root, Node::parent) { error("unnecessary lookup") })
    }

    @Test fun replacingTheThemeDiscardsTheOldRoot() {
        val replacement = Node(host)
        bottom.parent = replacement
        assertSame(replacement, shortcutRoot(button, host, root, Node::parent) { it === replacement })
    }

    @Test fun aMissingRootFallsBackWithoutSearchingOutsideTheWindow() {
        bottom.parent = host
        assertNull(shortcutRoot(button, host, root, Node::parent) { it === host })
        button.parent = null
        assertNull(shortcutRoot(button, host, root, Node::parent) { true })
    }
}
