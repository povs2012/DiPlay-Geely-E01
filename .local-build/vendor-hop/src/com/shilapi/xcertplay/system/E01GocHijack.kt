package com.shilapi.xcertplay.system

import android.content.Context
import java.io.File

/**
 * The hijack half of the hop.
 *
 * [hijack-goc.sh] does the work - stopping gocsdk, starting this build's candidate from the payload
 * directory, staying alive as its watcher - and reports through `hijack-state` as key=value lines.
 * This side sends one action detached through the root bridge and polls that file for the outcome.
 */
internal object E01GocHijack {

    /** True from when a launch is sent until its outcome is read; the hop's busy() asks for it. */
    @Volatile
    var launchInProgress: Boolean = false
        private set

    /** What hijack-state said the last time it could be read. */
    data class HijackState(
        val state: String,
        val detail: String,
        val bootId: String,
        val candidateSha: String,
    )

    /** The three files one hijack lives by, all inside [GocPayloadStore.payloadDir]. */
    data class Payload(val script: File, val stateFile: File, val stopFile: File)

    /**
     * Sends [action] (`hijack` or `restart`) detached and waits out the script's own verdict.
     *
     * The stop file goes first so a leftover one cannot end a fresh watcher's loop early, then the
     * state file, whose absence is what "not yet answered" reads as while polling.
     */
    fun launch(context: Context, action: String): E01RootBridge.Result {
        launchInProgress = true
        try {
            val payload = payload(context)
            payload.stopFile.delete()
            if (payload.stateFile.exists() && !payload.stateFile.delete()) {
                return E01RootBridge.Result.CommandFailed(-1, "state-file-not-replaceable")
            }
            // Detached: the watcher has to outlive this process by design.
            val sent = E01RootBridge.runScript(payload.script, listOf(action.trim()), detached = true)
            return if (sent is E01RootBridge.Result.Success) awaitOutcome(payload.stateFile) else sent
        } catch (t: Throwable) {
            return E01RootBridge.Result.CommandFailed(-1, t.message ?: t.javaClass.simpleName)
        } finally {
            launchInProgress = false
        }
    }

    /**
     * Polls [stateFile] until the script reports hijacked or failed.
     *
     * A file that cannot be read this instant reads as still-starting; the next poll tries again.
     * Out of patience, this writes the stop file - what a watcher still asleep above an earlier
     * candidate is waiting for - and says so rather than leaving the car to guess.
     */
    private fun awaitOutcome(stateFile: File): E01RootBridge.Result {
        val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            var current = STARTING_STATE
            try {
                if (stateFile.isFile) current = parse(stateFile.readText())
            } catch (_: Throwable) {
                // Half-written or gone between isFile and readText: still-starting, then.
            }
            when (current.state) {
                STATE_HIJACKED -> return E01RootBridge.Result.Success(current.detail)
                STATE_FAILED -> return E01RootBridge.Result.CommandFailed(-1, current.detail)
            }
            try {
                Thread.sleep(POLL_INTERVAL_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        try {
            File(stateFile.parentFile, STOP_FILE_NAME).writeText("stop\n")
        } catch (_: Throwable) {
        }
        return E01RootBridge.Result.CommandFailed(-1, "hijack-start-timeout")
    }

    /** Parses `key=value` lines; unknown keys are ignored, missing ones keep their defaults. */
    fun parse(raw: String): HijackState {
        var state = STATE_STARTING
        var detail = ""
        var bootId = ""
        var candidateSha = ""
        for (line in raw.lineSequence()) {
            val index = line.indexOf('=')
            if (index <= 0) continue
            val value = line.substring(index + 1).trim()
            when (line.substring(0, index).trim()) {
                "state" -> state = value
                "detail" -> detail = value
                "boot" -> bootId = value
                "candidate_sha" -> candidateSha = value
            }
        }
        return HijackState(state, detail, bootId, candidateSha)
    }

    /** Makes sure the payload and script are installed from this build's assets, then names the files. */
    private fun payload(context: Context): Payload {
        val dir = GocPayloadStore.payloadDir(context)
        GocPayloadStore.ensureCandidateInstalled(context, dir, GocPayloadStore.candidateSha(context, dir))
        return Payload(
            script = GocPayloadStore.scriptFile(context, dir, SCRIPT_NAME),
            stateFile = File(dir, STATE_FILE_NAME),
            stopFile = File(dir, STOP_FILE_NAME),
        )
    }

    /** What hijack-state says right now, or null when there is nothing to read. */
    fun currentState(context: Context): HijackState? =
        try {
            val file = File(GocPayloadStore.payloadDir(context), STATE_FILE_NAME)
            if (file.isFile) parse(file.readText()) else null
        } catch (_: Throwable) {
            null
        }

    /**
     * The onAppStart/session gate: hijack only when it is actually needed.
     *
     * A firmware operation owns the service and refuses everything else. A state file from this boot,
     * naming this build's candidate sha while SPP is listening already describes the wanted state -
     * re-running hijack over it would only restart a working process - so it answers success in place.
     */
    fun ensureHijacked(context: Context): E01RootBridge.Result {
        if (E01GocFirmware.isOperationRunning(context)) {
            return E01RootBridge.Result.CommandFailed(-1, "firmware-operation-running")
        }
        val state = currentState(context) ?: return launch(context, ACTION_HIJACK)
        val sha = try {
            GocPayloadStore.candidateSha(context, GocPayloadStore.payloadDir(context))
        } catch (_: Throwable) {
            null
        } ?: return launch(context, ACTION_HIJACK)
        val bootId = DeviceBoot.bootId()
        val already =
            state.state == STATE_HIJACKED && bootId.isNotEmpty() && state.bootId == bootId &&
                state.candidateSha == sha && GocSppPresence.isListening()
        if (!already) return launch(context, ACTION_HIJACK)
        return E01RootBridge.Result.Success(
            if (state.detail.isEmpty()) "already-hijacked" else "already-hijacked ${state.detail}",
        )
    }

    /** The payload-swap action: whatever holds the socket has to become what is on disk now. */
    fun restartHijacked(context: Context): E01RootBridge.Result =
        if (E01GocFirmware.isOperationRunning(context)) {
            E01RootBridge.Result.CommandFailed(-1, "firmware-operation-running")
        } else {
            launch(context, ACTION_RESTART)
        }

    /**
     * Stops a running candidate and hands the daemon back to the head unit's own gocsdk.
     *
     * The script's own `unhijack` action, asked synchronously: it is a short stop-and-restart, well
     * inside what one transaction may wait for. This is the manual mode's off switch.
     */
    fun stopHijack(context: Context): E01RootBridge.Result {
        if (E01GocFirmware.isOperationRunning(context)) {
            return E01RootBridge.Result.CommandFailed(-1, "firmware-operation-running")
        }
        val script = GocPayloadStore.scriptFile(
            context,
            GocPayloadStore.payloadDir(context),
            SCRIPT_NAME,
        )
        return E01RootBridge.runScript(script, listOf(ACTION_UNHIJACK), detached = false)
    }

    private const val SCRIPT_NAME = "hijack-goc.sh"
    private const val STATE_FILE_NAME = "hijack-state"
    private const val STOP_FILE_NAME = "hijack-stop"
    private const val AWAIT_TIMEOUT_MILLIS = 45_000L
    private const val POLL_INTERVAL_MILLIS = 200L
    private const val ACTION_HIJACK = "hijack"
    private const val ACTION_RESTART = "restart"
    private const val ACTION_UNHIJACK = "unhijack"
    private const val STATE_STARTING = "starting"
    private const val STATE_HIJACKED = "hijacked"
    private const val STATE_FAILED = "failed"

    private val STARTING_STATE = HijackState(STATE_STARTING, "", "", "")
}
