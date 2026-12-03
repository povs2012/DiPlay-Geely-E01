package com.shilapi.xcertplay.system

/**
 * The step a firmware operation has reached.
 *
 * Written to `firmware-state` as `stage=` and `last_stage=` (lowercased, `_` turned into `-`), and
 * read back by [E01GocFirmware] and the `firmware-goc.sh` script that produces it.
 */
internal enum class E01GocFirmwareStage {
    IDLE,
    VALIDATING,
    PREPARING_ROLLBACK,
    REMOUNTING_READ_WRITE,
    BACKING_UP,
    STOPPING_SERVICE,
    COPYING_TARGET,
    VERIFYING_TARGET,
    REMOUNTING_READ_ONLY,
    STARTING_SERVICE,
    ROLLING_BACK,
    COMPLETED,
    FAILED,
}
