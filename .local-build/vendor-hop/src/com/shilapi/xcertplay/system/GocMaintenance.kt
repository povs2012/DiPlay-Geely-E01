package com.shilapi.xcertplay.system

import com.shilapi.xcertplay.carhop.CarBluetoothMaintenanceStatus

/**
 * The maintenance card's read-only half: what blocks an operation, and how one stands.
 *
 * [STEPS] is the order the card draws; [blocked] and [status] answer from a snapshot and a progress
 * record without touching the head unit. [Plan] is the whole card, assembled by the hop.
 */
internal object GocMaintenance {

    /** The stages a card draws, in the order the script walks them. */
    val STEPS: List<E01GocFirmwareStage> = listOf(
        E01GocFirmwareStage.VALIDATING,
        E01GocFirmwareStage.PREPARING_ROLLBACK,
        E01GocFirmwareStage.REMOUNTING_READ_WRITE,
        E01GocFirmwareStage.BACKING_UP,
        E01GocFirmwareStage.STOPPING_SERVICE,
        E01GocFirmwareStage.COPYING_TARGET,
        E01GocFirmwareStage.VERIFYING_TARGET,
        E01GocFirmwareStage.REMOUNTING_READ_ONLY,
        E01GocFirmwareStage.STARTING_SERVICE,
    )

    /** Why an operation cannot start now; [NONE] means it can. */
    enum class Blocked {
        NONE,
        OPERATION_RUNNING,
        NO_ROOT,
        ALREADY_CANDIDATE,
        UNREADABLE,
        REPLACED_WITHOUT_BACKUP,
        TEMPORARY_RUNNING,
    }

    /** Everything the card shows, read once so the page cannot see a half-updated head unit. */
    data class Plan(
        val state: E01GocFirmwareKind,
        val blocked: Blocked,
        val install: Boolean,
        val restore: Boolean,
        val payload: Boolean,
        val step: Int,
        val status: CarBluetoothMaintenanceStatus,
        val reason: String?,
        val listening: Boolean,
        val hijacked: Boolean,
    )

    /**
     * Why an operation cannot start, in the order the reasons are checked.
     *
     * A running operation outranks everything; then root, then what the installed firmware is. A
     * replaced system with an original backup is allowed - that is what restore is for.
     */
    fun blocked(snapshot: GocFirmwareSnapshot, operationRunning: Boolean): Blocked {
        if (operationRunning) return Blocked.OPERATION_RUNNING
        if (!snapshot.rootAvailable) return Blocked.NO_ROOT
        val kind = snapshot.systemKind
        if (kind == E01GocFirmwareKind.GEEKPLAY) return Blocked.ALREADY_CANDIDATE
        if (kind == E01GocFirmwareKind.UNREADABLE || kind == E01GocFirmwareKind.UNKNOWN) return Blocked.UNREADABLE
        if (kind != E01GocFirmwareKind.REPLACED || snapshot.backupKind == E01GocFirmwareKind.ORIGINAL) {
            return if (snapshot.temporaryActive) Blocked.TEMPORARY_RUNNING else Blocked.NONE
        }
        return Blocked.REPLACED_WITHOUT_BACKUP
    }

    /**
     * How the operation a progress record describes stands.
     *
     * Running wins; then the terminal stages. Anything else that is not idle is interrupted - a
     * record left mid-operation by a script that died reads exactly like a live one.
     */
    fun status(progress: GocFirmwareProgress): CarBluetoothMaintenanceStatus {
        if (progress.running) return CarBluetoothMaintenanceStatus.RUNNING
        val stage = progress.stage
        if (stage == E01GocFirmwareStage.COMPLETED) return CarBluetoothMaintenanceStatus.DONE
        if (stage == E01GocFirmwareStage.ROLLING_BACK || stage == E01GocFirmwareStage.FAILED) return CarBluetoothMaintenanceStatus.FAILED
        return if (stage == E01GocFirmwareStage.IDLE || stage == E01GocFirmwareStage.COMPLETED || stage == E01GocFirmwareStage.FAILED) {
            CarBluetoothMaintenanceStatus.NONE
        } else {
            CarBluetoothMaintenanceStatus.INTERRUPTED
        }
    }
}
