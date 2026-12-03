package com.shilapi.xcertplay.system

/**
 * One read of `firmware-state`.
 *
 * [running] is true only when the stage is neither idle, completed nor failed, the file was written
 * inside the last 45 seconds, and its boot id is this boot's (or either side could not be read).
 */
internal data class GocFirmwareProgress(
    val action: E01GocFirmwareAction,
    val stage: E01GocFirmwareStage,
    val detail: String?,
    val lastActiveStage: E01GocFirmwareStage?,
    val bootId: String = "",
    val running: Boolean = false,
)
