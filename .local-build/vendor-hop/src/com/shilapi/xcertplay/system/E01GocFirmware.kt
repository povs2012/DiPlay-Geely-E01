package com.shilapi.xcertplay.system

import android.content.Context
import com.shilapi.xcertplay.DiagLog
import java.io.File
import java.util.Locale

/**
 * The firmware half of the hop.
 *
 * Installs this build's gocsdk over `/system/bin/gocsdk` and puts the head unit's original back,
 * driving `firmware-goc.sh` through the root bridge and reading its `firmware-state` back as
 * [GocFirmwareProgress]. One operation at a time, through [GocOperationGate].
 */
internal object E01GocFirmware {

    private const val TAG = "E01GocFirmware"

    private val SHA256 = Regex("^[0-9a-f]{64}$")
    private val TEMPORARY_ACTIVE_STATES = setOf("starting", "ready", "restoring")
    private val IDLE_PROGRESS = GocFirmwareProgress(
        E01GocFirmwareAction.NONE,
        E01GocFirmwareStage.IDLE,
        null,
        null,
    )

    /** True from the moment an install or restore starts until it returns. */
    @Volatile
    private var inFlight: Boolean = false

    /** The files one firmware operation lives by, all inside [GocPayloadStore.payloadDir]. */
    private data class PayloadPaths(
        val inspectScript: File,
        val firmwareScript: File,
        val temporaryState: File,
        val firmwareState: File,
        val expectedShaFile: File,
        val candidateSha: String,
    )

    /** True while an install or restore is running, so a hijack launch can refuse to race it. */
    fun isOperationRunning(context: Context): Boolean = inFlight

    /** Installs this build's candidate over the head unit's gocsdk. */
    fun install(context: Context): GocFirmwareOutcome =
        GocOperationGate.run(
            "firmware-operation",
            onBusy = { name -> GocFirmwareOutcome.Failure("$name-in-progress") },
        ) { execute(context, E01GocFirmwareAction.INSTALL) }

    /** Puts the head unit's original gocsdk back. */
    fun restore(context: Context): GocFirmwareOutcome =
        GocOperationGate.run(
            "firmware-operation",
            onBusy = { name -> GocFirmwareOutcome.Failure("$name-in-progress") },
        ) { execute(context, E01GocFirmwareAction.RESTORE) }

    /** Runs one install or restore under the in-flight flag. */
    private fun execute(context: Context, action: E01GocFirmwareAction): GocFirmwareOutcome {
        inFlight = true
        try {
            val appContext = context.applicationContext ?: context
            try {
                val paths = payloadPaths(appContext)
                val current = snapshot(appContext)
                val isInstall = action == E01GocFirmwareAction.INSTALL
                val preflightOk = if (isInstall) current.canInstall() else current.canRestore()
                if (!preflightOk) {
                    val detail = current.failure
                        ?: if (isInstall) "install-preflight-rejected" else "restore-preflight-rejected"
                    return fail(paths, action, detail)
                }
                val currentSha = current.systemSha256
                    ?: return fail(paths, action, "current-system-goc-unreadable")
                if (isInstall && current.candidateRunning) {
                    val unhijacked = GocOperationGate.run(
                        "hijack",
                        onBusy = { name -> E01RootBridge.Result.CommandFailed(-1, "$name-in-progress") },
                    ) { unhijack(appContext) }
                    if (unhijacked !is E01RootBridge.Result.Success) {
                        return fail(paths, action, "unhijack:" + describe(unhijacked))
                    }
                }
                writeState(paths.firmwareState, action, E01GocFirmwareStage.VALIDATING, "launched", null)
                if (!writeExpectedSha(paths.expectedShaFile, currentSha)) {
                    return fail(paths, action, "expected-sha-not-writable")
                }
                try {
                    val verb = action.name.lowercase(Locale.ROOT)
                    val result = E01RootBridge.runScript(paths.firmwareScript, listOf(verb), detached = true)
                    return if (result is E01RootBridge.Result.Success) {
                        GocFirmwareOutcome.Success
                    } else {
                        fail(paths, action, describe(result))
                    }
                } catch (t: Throwable) {
                    return fail(paths, action, "launch:" + t.javaClass.simpleName)
                }
            } catch (t: Throwable) {
                return GocFirmwareOutcome.Failure("payload:" + t.javaClass.simpleName)
            }
        } finally {
            inFlight = false
        }
    }

    /** Writes the failure state, keeping the last active stage the operation had reached. */
    private fun fail(
        paths: PayloadPaths,
        action: E01GocFirmwareAction,
        detail: String,
    ): GocFirmwareOutcome.Failure {
        val progress = readProgress(paths.firmwareState)
        val stage = progress.stage
        var lastActive = progress.lastActiveStage
        if (lastActive == null) {
            lastActive = if (stage != E01GocFirmwareStage.IDLE &&
                stage != E01GocFirmwareStage.COMPLETED &&
                stage != E01GocFirmwareStage.FAILED
            ) {
                stage
            } else {
                null
            }
            if (lastActive == null) lastActive = E01GocFirmwareStage.VALIDATING
        } else {
            if (lastActive == E01GocFirmwareStage.IDLE ||
                lastActive == E01GocFirmwareStage.COMPLETED ||
                lastActive == E01GocFirmwareStage.FAILED
            ) {
                lastActive = null
            }
            if (lastActive == null) {
                lastActive = if (stage != E01GocFirmwareStage.IDLE) stage else null
                if (lastActive == null) lastActive = E01GocFirmwareStage.VALIDATING
            }
        }
        writeState(paths.firmwareState, action, E01GocFirmwareStage.FAILED, detail, lastActive)
        return GocFirmwareOutcome.Failure(detail)
    }

    /** Reads the head unit's current firmware state by running `inspect-goc.sh`. */
    fun snapshot(context: Context): GocFirmwareSnapshot =
        synchronized(snapshotLock) {
            try {
                val appContext = context.applicationContext ?: context
                val paths = payloadPaths(appContext)
                // Official asks synchronously and that is what works on these units - start there.
                // Only when the synchronous ask comes back unusable does this side fall back to the
                // detached-and-poll route.
                var result = E01RootBridge.runScript(paths.inspectScript, emptyList(), detached = false)
                if (result is E01RootBridge.Result.MalformedReply ||
                    result is E01RootBridge.Result.TransactionFailed
                ) {
                    DiagLog.w(TAG, "sync inspect ${result.javaClass.simpleName}; falling back to detached")
                    result = runInspectDetached(paths)
                }
                if (result !is E01RootBridge.Result.Success) {
                    val failure = when (result) {
                        is E01RootBridge.Result.ServiceUnavailable -> "root-service-unavailable"
                        is E01RootBridge.Result.TransactionFailed -> "root-transaction:" + result.kind
                        is E01RootBridge.Result.CommandFailed ->
                            if (result.exitCode < 0) {
                                describeError(result.output, "inspect-timeout")
                            } else {
                                describeError(result.output, "inspect-rc-" + result.exitCode)
                            }
                        is E01RootBridge.Result.MalformedReply ->
                            describeError(result.output, "root-reply-malformed")
                        is E01RootBridge.Result.Success -> result.output
                    }
                    DiagLog.w(TAG, "inspect failed: $failure")
                    unreadableSnapshot(failure, payloadReady = true)
                } else {
                    val fields = parseKeyValues(result.output)
                    val systemSha = normalizeSha(fields["system_sha"])
                    val backupExists = fields["backup_exists"] == "yes"
                    val backupSha = normalizeSha(fields["backup_sha"])
                    val id = fields["id"]
                    val rootAvailable = id != null && id.contains("uid=0")
                    val mountSourceRaw = fields["mount_source"]
                    val mountSource =
                        if (mountSourceRaw == null || mountSourceRaw.isBlank()) null else mountSourceRaw
                    val mountOptions = fields["mount_options"]
                    val readOnly: Boolean? = if (mountOptions != null) {
                        val parts = mountOptions.split(',')
                        when {
                            parts.contains("ro") -> true
                            parts.contains("rw") -> false
                            else -> null
                        }
                    } else {
                        null
                    }
                    val serviceRaw = fields["service"]
                    val service = if (serviceRaw == null || serviceRaw.isBlank()) null else serviceRaw
                    val systemKind = when {
                        systemSha == null -> E01GocFirmwareKind.UNREADABLE
                        backupExists && backupSha != null && systemSha == backupSha ->
                            E01GocFirmwareKind.ORIGINAL
                        systemSha == normalizeSha(paths.candidateSha) -> E01GocFirmwareKind.GEEKPLAY
                        !backupExists -> E01GocFirmwareKind.ORIGINAL
                        backupSha == null -> E01GocFirmwareKind.UNKNOWN
                        else -> E01GocFirmwareKind.REPLACED
                    }
                    val backupKind = if (backupExists) {
                        if (backupSha == null) E01GocFirmwareKind.UNKNOWN else E01GocFirmwareKind.ORIGINAL
                    } else {
                        E01GocFirmwareKind.UNREADABLE
                    }
                    // An empty hash with a successful run means the script answered but could not
                    // hash - say what it actually printed, or the card would just say unreadable
                    // with nothing to go on.
                    val missingHash =
                        if (systemSha == null) "system-sha-empty: " + cleanDetail(result.output) else null
                    GocFirmwareSnapshot(
                        rootAvailable = rootAvailable,
                        systemMountSource = mountSource,
                        systemMountReadOnly = readOnly,
                        serviceState = service,
                        systemSha256 = systemSha,
                        systemKind = systemKind,
                        backupExists = backupExists,
                        backupSha256 = backupSha,
                        backupKind = backupKind,
                        payloadReady = true,
                        temporaryActive = isTemporaryActive(paths.temporaryState),
                        failure = missingHash,
                        candidateRunning = fields["candidate_running"] == "yes",
                    )
                }
            } catch (t: Throwable) {
                DiagLog.w(TAG, "snapshot crashed: ${t.javaClass.simpleName}: ${t.message}")
                unreadableSnapshot("payload:" + t.javaClass.simpleName, payloadReady = false)
            }
        }

    /**
     * Runs the inspect script detached, its transcript landing in a file this side polls.
     *
     * A synchronous ask through the root service comes back with no reply once the script runs to
     * completion - three busybox hashes plus a walk of every process table entry outrun what the
     * service waits for - which is why this goes the way a hijack goes: started detached, read back
     * from disk. The runner script appends the real exit code behind [INSPECT_DONE_MARKER], so the
     * poll knows both when to stop and what the script concluded.
     */
    private fun runInspectDetached(paths: PayloadPaths): E01RootBridge.Result {
        val dir = paths.inspectScript.parentFile ?: return E01RootBridge.Result.CommandFailed(-1, "")
        val out = File(dir, INSPECT_OUT)
        try {
            out.delete()
        } catch (_: Throwable) {
        }
        ensureInspectRunner(dir, paths.inspectScript)
        val spawned = E01RootBridge.runScriptCaptured(File(dir, INSPECT_RUNNER), emptyList(), out)
        if (spawned !is E01RootBridge.Result.Success) {
            DiagLog.w(TAG, "inspect spawn failed: ${spawned.javaClass.simpleName}")
            return spawned
        }
        val deadline = System.currentTimeMillis() + POLL_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_INTERVAL_MS)
            val raw = try {
                if (out.isFile) out.readText() else null
            } catch (_: Throwable) {
                null
            } ?: continue
            val doneIndex = raw.indexOf(INSPECT_DONE_MARKER)
            if (doneIndex < 0) continue
            val rc = raw.substring(doneIndex + INSPECT_DONE_MARKER.length)
                .lineSequence().firstOrNull()?.trim()?.toIntOrNull()
            if (rc == null) {
                DiagLog.w(TAG, "inspect done marker without a number; tail=${raw.takeLast(120)}")
                return E01RootBridge.Result.MalformedReply(raw)
            }
            val output = raw.substring(0, doneIndex).trim()
            DiagLog.d(TAG, "inspect done rc=$rc after ${POLL_TIMEOUT_MS - (deadline - System.currentTimeMillis())}ms")
            return if (rc == 0) {
                E01RootBridge.Result.Success(output)
            } else {
                E01RootBridge.Result.CommandFailed(rc, output)
            }
        }
        DiagLog.w(TAG, "inspect timed out after ${POLL_TIMEOUT_MS}ms")
        return E01RootBridge.Result.CommandFailed(-1, "")
    }

    /** Writes the one-line runner that captures the inspect script's real exit code, LF endings. */
    private fun ensureInspectRunner(dir: File, inspectScript: File) {
        val runner = File(dir, INSPECT_RUNNER)
        val wanted = buildString {
            append("#!/system/bin/sh\n")
            append("/system/bin/sh ").append(inspectScript.absolutePath).append('\n')
            append("echo ").append(INSPECT_DONE_MARKER).append("$?\n")
        }
        val current = try {
            if (runner.isFile) runner.readText() else null
        } catch (_: Throwable) {
            null
        }
        if (current != wanted) {
            try {
                runner.writeText(wanted)
            } catch (t: Throwable) {
                DiagLog.w(TAG, "runner write failed: ${t.javaClass.simpleName}")
            }
        }
    }

    /** The snapshot shape every failure path returns. */
    private fun unreadableSnapshot(failure: String, payloadReady: Boolean): GocFirmwareSnapshot =
        GocFirmwareSnapshot(
            rootAvailable = false,
            systemMountSource = null,
            systemMountReadOnly = null,
            serviceState = null,
            systemSha256 = null,
            systemKind = E01GocFirmwareKind.UNREADABLE,
            backupExists = false,
            backupSha256 = null,
            backupKind = E01GocFirmwareKind.UNREADABLE,
            payloadReady = payloadReady,
            temporaryActive = false,
            failure = failure,
            candidateRunning = false,
        )

    /** Makes sure the payload and scripts are installed, then names the files one operation uses. */
    private fun payloadPaths(context: Context): PayloadPaths {
        val dir = GocPayloadStore.payloadDir(context)
        val candidateSha = GocPayloadStore.candidateSha(context, dir)
        GocPayloadStore.ensureCandidateInstalled(context, dir, candidateSha)
        val temporaryState = File(dir, "temporary-state")
        val firmwareState = File(dir, "firmware-state")
        if (!temporaryState.isFile) {
            try {
                temporaryState.writeText("state=idle\ndetail=not-started\n")
            } catch (_: Throwable) {
            }
        }
        if (!firmwareState.isFile) {
            try {
                firmwareState.writeText("action=none\nstage=idle\ndetail=not-started\n")
            } catch (_: Throwable) {
            }
        }
        return PayloadPaths(
            inspectScript = GocPayloadStore.scriptFile(context, dir, "inspect-goc.sh"),
            firmwareScript = GocPayloadStore.scriptFile(context, dir, "firmware-goc.sh"),
            temporaryState = temporaryState,
            firmwareState = firmwareState,
            expectedShaFile = File(dir, "firmware-expected"),
            candidateSha = candidateSha,
        )
    }

    /** Reads `firmware-state` into a progress, marking it running only inside the 45s window. */
    private fun readProgress(file: File): GocFirmwareProgress {
        val raw = try {
            if (file.isFile) file.readText() else null
        } catch (_: Throwable) {
            null
        } ?: return IDLE_PROGRESS
        val fields = parseKeyValues(raw)
        val lastStage = stageOf(fields["last_stage"])
        val action = when {
            fields["action"] == "install" -> E01GocFirmwareAction.INSTALL
            fields["action"] == "restore" -> E01GocFirmwareAction.RESTORE
            else -> E01GocFirmwareAction.NONE
        }
        val stage = stageOf(fields["stage"])
        val detailRaw = fields["detail"]
        val detail = if (detailRaw == null || detailRaw.isBlank()) null else detailRaw
        val lastActiveStage = if (lastStage != E01GocFirmwareStage.IDLE) lastStage else null
        val boot = fields["boot"]?.trim() ?: ""
        val age = try {
            System.currentTimeMillis() - file.lastModified()
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }
        val bootId = DeviceBoot.bootId()
        val running = stage != E01GocFirmwareStage.IDLE &&
            stage != E01GocFirmwareStage.COMPLETED &&
            stage != E01GocFirmwareStage.FAILED &&
            age in 0L..45000L &&
            (bootId.isEmpty() || boot.isEmpty() || boot == bootId)
        return GocFirmwareProgress(action, stage, detail, lastActiveStage, boot, running)
    }

    /** The stage a state file's name stands for; unknown names read as idle. */
    private fun stageOf(name: String?): E01GocFirmwareStage = when (name) {
        "validating" -> E01GocFirmwareStage.VALIDATING
        "preparing-rollback" -> E01GocFirmwareStage.PREPARING_ROLLBACK
        "remounting-rw" -> E01GocFirmwareStage.REMOUNTING_READ_WRITE
        "backing-up" -> E01GocFirmwareStage.BACKING_UP
        "stopping-service" -> E01GocFirmwareStage.STOPPING_SERVICE
        "copying-target" -> E01GocFirmwareStage.COPYING_TARGET
        "verifying-target" -> E01GocFirmwareStage.VERIFYING_TARGET
        "remounting-ro" -> E01GocFirmwareStage.REMOUNTING_READ_ONLY
        "starting-service" -> E01GocFirmwareStage.STARTING_SERVICE
        "rolling-back" -> E01GocFirmwareStage.ROLLING_BACK
        "completed" -> E01GocFirmwareStage.COMPLETED
        "failed" -> E01GocFirmwareStage.FAILED
        else -> E01GocFirmwareStage.IDLE
    }

    /** Whether `temporary-state` says a temporary swap is in flight. */
    private fun isTemporaryActive(file: File): Boolean {
        if (!file.isFile) return false
        val raw = try {
            file.readText()
        } catch (_: Throwable) {
            null
        } ?: return false
        val line = raw.lineSequence().firstOrNull { it.startsWith("state=") } ?: return false
        return line.removePrefix("state=").trim() in TEMPORARY_ACTIVE_STATES
    }

    /**
     * Whether the temporary swap is in flight right now.
     *
     * A file read and nothing more, so the hop's busy() can ask from the main thread.
     */
    internal fun temporaryActive(context: Context): Boolean =
        isTemporaryActive(File(GocPayloadStore.payloadDir(context), "temporary-state"))

    /** Writes the expected current sha beside the script and reads it back to prove it landed. */
    private fun writeExpectedSha(file: File, sha: String): Boolean =
        try {
            file.delete()
            file.writeText(sha + "\n")
            file.readText().trim() == sha
        } catch (_: Throwable) {
            false
        }

    /** Writes `firmware-state` in the exact key=value shape the script reads back. */
    private fun writeState(
        file: File,
        action: E01GocFirmwareAction,
        stage: E01GocFirmwareStage,
        detail: String?,
        lastActiveStage: E01GocFirmwareStage?,
    ) {
        val last = lastActiveStage ?: stage
        val text = buildString {
            append("action=").append(action.name.lowercase(Locale.ROOT))
            append("\nstage=").append(stage.name.lowercase(Locale.ROOT).replace('_', '-'))
            append("\nlast_stage=").append(last.name.lowercase(Locale.ROOT).replace('_', '-'))
            append("\ndetail=").append(cleanDetail(detail))
            append("\nboot=").append(DeviceBoot.bootId())
            append('\n')
        }
        try {
            file.delete()
            file.writeText(text)
        } catch (_: Throwable) {
        }
    }

    /** The current progress, read from the default `firmware-state`. */
    fun progress(context: Context): GocFirmwareProgress {
        val file = try {
            File(GocPayloadStore.payloadDir(context), "firmware-state")
        } catch (_: Throwable) {
            null
        }
        return if (file == null) IDLE_PROGRESS else readProgress(file)
    }

    /** Stops a running candidate before an install: `hijack-goc.sh unhijack`, in place. */
    private fun unhijack(context: Context): E01RootBridge.Result =
        try {
            val dir = GocPayloadStore.payloadDir(context)
            GocPayloadStore.ensureCandidateInstalled(context, dir, GocPayloadStore.candidateSha(context, dir))
            val script = GocPayloadStore.scriptFile(context, dir, "hijack-goc.sh")
            E01RootBridge.runScript(script, listOf("unhijack"), detached = false)
        } catch (t: Throwable) {
            E01RootBridge.Result.CommandFailed(-1, t.message ?: t.javaClass.simpleName)
        }

    /** Parses `key=value` lines; a line without a key is dropped. */
    private fun parseKeyValues(raw: String): Map<String, String> =
        raw.lineSequence()
            .mapNotNull { line ->
                val index = line.indexOf('=')
                if (index <= 0) null else line.substring(0, index) to line.substring(index + 1)
            }
            .toMap()

    /** A trimmed, lowercased SHA-256, or null when [raw] is not one. */
    private fun normalizeSha(raw: String?): String? {
        if (raw == null) return null
        val lower = raw.trim().lowercase(Locale.ROOT)
        return if (SHA256.matches(lower)) lower else null
    }

    /** The `error=` line from a script reply, else [fallback] with the cleaned output appended. */
    private fun describeError(raw: String, fallback: String): String {
        val error = parseKeyValues(raw)["error"]
        if (error != null && !error.isBlank()) return error
        val cleaned = cleanDetail(raw)
        return if (cleaned.isEmpty()) fallback else "$fallback: $cleaned"
    }

    /** One line, at most 700 characters: what a state file's `detail=` may hold. */
    private fun cleanDetail(raw: String?): String =
        (raw ?: "").replace('\n', ' ').replace('\r', ' ').trim().take(700)

    /** A root result as the detail a failure state carries. */
    private fun describe(result: E01RootBridge.Result): String = when (result) {
        is E01RootBridge.Result.ServiceUnavailable -> "root-service-unavailable"
        is E01RootBridge.Result.TransactionFailed -> "root-transaction:" + result.kind
        is E01RootBridge.Result.CommandFailed ->
            describeError(result.output, "root-command-rc-" + result.exitCode)
        is E01RootBridge.Result.MalformedReply ->
            describeError(result.output, "root-reply-malformed")
        is E01RootBridge.Result.Success -> result.output
    }

    /** Guards the whole snapshot flow; install preflight and card refresh must not interleave. */
    private val snapshotLock = Any()

    /** The runner script this side writes beside the payload, capturing the inspect exit code. */
    private const val INSPECT_RUNNER = "inspect-run.sh"

    /** Where the detached inspect's transcript lands. */
    private const val INSPECT_OUT = "inspect-out"

    /** The runner appends this followed by the inspect script's exit code as its last line. */
    private const val INSPECT_DONE_MARKER = "__INSPECT_DONE:"

    /** How often the poller re-reads the transcript file. */
    private const val POLL_INTERVAL_MS = 250L

    /** How long a detached inspect may take before this side gives up on it. */
    private const val POLL_TIMEOUT_MS = 20_000L
}
