package com.shilapi.xcertplay.system

import java.io.File

/**
 * This boot's id.
 *
 * The head unit's scripts stamp every state file they write with it ([hijack-goc.sh] reads the same
 * file), so "was this written by this boot" is an equality rather than a guess from the clock: a head
 * unit whose clock was reset by a battery pull otherwise makes the previous uptime's state file read
 * as this one's.
 *
 * Empty when it cannot be read — which the readers here take as "not this boot's".
 */
internal object DeviceBoot {

    /** The contents of `/proc/sys/kernel/random/boot_id`, trimmed; empty when unreadable. */
    fun bootId(): String =
        try {
            File("/proc/sys/kernel/random/boot_id").readText().trim()
        } catch (_: Throwable) {
            ""
        }
}
