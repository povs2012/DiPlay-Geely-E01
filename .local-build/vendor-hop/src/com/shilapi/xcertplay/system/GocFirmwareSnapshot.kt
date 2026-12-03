package com.shilapi.xcertplay.system

/**
 * One read of the head unit's firmware state, as `inspect-goc.sh` reported it.
 *
 * [canInstall] and [canRestore] are the preflight gates an operation must pass before it touches
 * `/system`; [failure] names why the read itself failed, when it did.
 */
internal data class GocFirmwareSnapshot(
    val rootAvailable: Boolean,
    val systemMountSource: String?,
    val systemMountReadOnly: Boolean?,
    val serviceState: String?,
    val systemSha256: String?,
    val systemKind: E01GocFirmwareKind,
    val backupExists: Boolean,
    val backupSha256: String?,
    val backupKind: E01GocFirmwareKind,
    val payloadReady: Boolean,
    val temporaryActive: Boolean,
    val failure: String?,
    val candidateRunning: Boolean,
) {

    /** True when an install would move the system binary to this build's candidate. */
    fun canInstall(): Boolean {
        if (!rootAvailable || !payloadReady || temporaryActive) return false
        if (systemKind != E01GocFirmwareKind.ORIGINAL && systemKind != E01GocFirmwareKind.REPLACED) {
            return false
        }
        return backupKind == E01GocFirmwareKind.ORIGINAL ||
            (systemKind == E01GocFirmwareKind.ORIGINAL && !backupExists)
    }

    /** True when a restore would put the head unit's original binary back. */
    fun canRestore(): Boolean =
        rootAvailable && !temporaryActive &&
            systemKind != E01GocFirmwareKind.ORIGINAL &&
            systemKind != E01GocFirmwareKind.UNREADABLE &&
            backupKind == E01GocFirmwareKind.ORIGINAL
}
