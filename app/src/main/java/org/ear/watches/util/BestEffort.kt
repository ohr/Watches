package org.ear.watches.util

/**
 * Runs [block] for its side effect only and ignores a failure on purpose, e.g. closing a socket
 * that is already closed or unregistering a listener that was never registered.
 */
internal inline fun bestEffort(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
        // Nothing to do: the cleanup is optional.
    }
}
