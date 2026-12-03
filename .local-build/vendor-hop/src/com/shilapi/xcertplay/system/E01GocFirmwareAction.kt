package com.shilapi.xcertplay.system

/**
 * Which firmware operation a state file describes.
 *
 * Written to `firmware-state` as `action=` (lowercased) and read back by [E01GocFirmware].
 */
internal enum class E01GocFirmwareAction {
    NONE,
    INSTALL,
    RESTORE,
}
