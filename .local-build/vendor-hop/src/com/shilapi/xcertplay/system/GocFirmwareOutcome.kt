package com.shilapi.xcertplay.system

/**
 * What an install or restore call answered.
 *
 * [Success] means the script was launched detached; its own verdict arrives later through
 * `firmware-state`. [Failure] carries the detail written into that state file.
 */
internal sealed class GocFirmwareOutcome {

    /** The operation was refused or failed before the script could be launched. */
    data class Failure(val detail: String) : GocFirmwareOutcome()

    /** The script was launched; the outcome is read from `firmware-state` afterwards. */
    object Success : GocFirmwareOutcome() {
        override fun toString(): String = "Success(message=launched)"
    }
}
