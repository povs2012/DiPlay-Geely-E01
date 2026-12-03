package com.shilapi.xcertplay.system

/**
 * What a gocsdk binary on the head unit is, judged by its hash against the backup and the payload.
 *
 * [ORIGINAL] is the head unit's own binary, [GEEKPLAY] this build's candidate, [REPLACED] something
 * else, [UNKNOWN] a hash that cannot be classified, and [UNREADABLE] a file that could not be hashed.
 */
internal enum class E01GocFirmwareKind {
    ORIGINAL,
    GEEKPLAY,
    REPLACED,
    UNKNOWN,
    UNREADABLE,
}
