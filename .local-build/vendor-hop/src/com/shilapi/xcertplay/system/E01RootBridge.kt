package com.shilapi.xcertplay.system

import android.os.IBinder
import android.os.Parcel
import com.shilapi.xcertplay.DiagLog
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Root on the head unit through the platform's own ExtraUtilsService.
 *
 * One transaction carries one shell line and brings back what it printed plus an exit code behind a
 * known marker ([RC_MARKER]). One-line discipline matters because the line becomes one line of shell input.
 */
internal object E01RootBridge {

    private const val TAG = "E01RootBridge"
    private const val SERVICE_NAME = "ExtraUtilsService"
    private const val SERVICE_TOKEN = "com.neusoft.alfus.os.IExtraUtilsService"
    private const val TRANSACTION_CODE = 6

    /** The reply ends with this marker followed by the exit code it names. */
    private const val RC_MARKER = "__GEEKPLAY_ROOT_RC:"
    private const val MAX_COMMAND_BYTES = 220

    /** Every root transaction this process makes holds this for its whole round trip. */
    private val transactionGate = Any()

    /** How long one transaction may take before this side abandons it - the reference bridge's own budget. */
    private const val TX_BUDGET_MS = 1_500L

    /** How long a quiet retry waits before asking the service again. */
    private const val RETRY_DELAY_MS = 250L

    /** What a script path may look like when handed to root; anything else is refused outright. */
    private val scriptPathPattern = Regex("^/[A-Za-z0-9_./-]+$")

    /** What one script argument may look like; no spaces means no second command smuggled inside one argument. */
    private val argumentPattern = Regex("^[A-Za-z0-9_.-]+$")

    /** What running one script came back as. */
    sealed class Result {
        /** Exit code zero; [output] is everything printed before the marker. */
        data class Success(val output: String) : Result()

        /** Non-zero exit; [output] as [Success]. */
        data class CommandFailed(val exitCode: Int, val output: String) : Result()

        /** The reply held no marker at all - whatever ran never reached its end. */
        data class MalformedReply(val output: String) : Result()

        /** There is no ExtraUtilsService on this head unit to ask. */
        object ServiceUnavailable : Result()

        /** The binder transaction itself failed before any shell ran. */
        data class TransactionFailed(val kind: String) : Result()
    }


    /**
     * Runs [scriptFile] under `/system/bin/sh`, detached from this process when asked.
     *
     * Detached closes stdin/stdout/stderr over so nothing waits on a pipe whose writer has gone home -
     * that is how a hijack outlives the app entirely. An unsafe path or argument throws before anything
     * reaches the car.
     */
    fun runScript(scriptFile: File, args: List<String>, detached: Boolean): Result {
        // Looked up first so its absence and an unsafe path fail in a fixed order every time.
        val binder = serviceBinder()
        if (!scriptFile.isAbsolute || !scriptPathPattern.matches(scriptFile.absolutePath)) {
            throw IllegalArgumentException("Unsafe Root script path")
        }
        for (arg in args) {
            if (!argumentPattern.matches(arg)) {
                throw IllegalArgumentException("Unsafe Root script argument")
            }
        }
        val command = buildString {
            append("/system/bin/sh ").append(scriptFile.absolutePath)
            for (arg in args) append(' ').append(arg)
            if (detached) append(" </dev/null >/dev/null 2>&1 &")
        }
        return execute(binder, command)
    }

    /**
     * Starts [scriptFile] in the background with everything it prints captured into [outputFile],
     * and returns as soon as the service accepted the spawn.
     *
     * The head unit's root service answers a synchronous transaction only within a short window -
     * long enough for a one-line probe or an instantly failing script, not for an inspect that has
     * to hash multi-megabyte binaries and walk every process table entry. This is how a long read
     * still goes through that same service: started detached like a hijack, its transcript lands in
     * [outputFile], and the caller polls that file for the runner's completion marker.
     */
    fun runScriptCaptured(scriptFile: File, args: List<String>, outputFile: File): Result {
        // Looked up first so its absence and an unsafe path fail in a fixed order every time.
        val binder = serviceBinder()
        if (!scriptFile.isAbsolute || !scriptPathPattern.matches(scriptFile.absolutePath)) {
            throw IllegalArgumentException("Unsafe Root script path")
        }
        if (!outputFile.isAbsolute || !scriptPathPattern.matches(outputFile.absolutePath)) {
            throw IllegalArgumentException("Unsafe Root output path")
        }
        for (arg in args) {
            if (!argumentPattern.matches(arg)) {
                throw IllegalArgumentException("Unsafe Root script argument")
            }
        }
        val command = buildString {
            append("/system/bin/sh ").append(scriptFile.absolutePath)
            for (arg in args) append(' ').append(arg)
            append(" </dev/null >").append(outputFile.absolutePath).append(" 2>&1 &")
        }
        return execute(binder, command)
    }

    /**
     * Runs one shell line and reads its exit code back out of the marker.
     *
     * The line is wrapped so stderr lands in the captured output - a failing script says why it failed.
     * A blank line cannot go inside braces (`{ ; }` is a shell syntax error), so its marker rides bare.
     *
     * The concurrency shape is the reference bridge's own, because the head unit's service answers one
     * ask at a time and drops whatever arrives while it is still answering: every transaction holds
     * [transactionGate] for its whole round trip, runs on its own thread so this thread never hangs
     * past [TX_BUDGET_MS], and an ask that comes back with no reply at all gets one quiet retry before
     * it is believed.
     */
    internal fun execute(binder: IBinder?, command: String): Result {

        if ('\n' in command || '\r' in command || '\u0000' in command) {
            throw IllegalArgumentException("Root command must be one line")
        }
        val wrapped = if (command.trim().isBlank()) {
            command + " rc=${'$'}?; echo $RC_MARKER${'$'}rc"
        } else {
            "{ " + command + "; } 2>&1; rc=${'$'}?; echo $RC_MARKER${'$'}rc"
        }
        val bytes = wrapped.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_COMMAND_BYTES) {
            throw IllegalArgumentException("Root command exceeds $MAX_COMMAND_BYTES bytes")
        }
        if (binder == null) return Result.ServiceUnavailable
        synchronized(transactionGate) {
            val answer = AtomicReference<Result?>(null)
            val worker = Thread({ answer.set(runOnce(binder, wrapped, command)) }, "root-shell-tx")
            worker.isDaemon = true
            worker.start()
            worker.join(TX_BUDGET_MS)
            return answer.get() ?: run {
                DiagLog.w(TAG, "transaction exceeded ${TX_BUDGET_MS}ms; command=[$command]")
                Result.TransactionFailed("tx-timeout")
            }
        }
    }

    /** One transaction attempt with its quiet retry; runs on the worker thread inside the gate. */
    private fun runOnce(binder: IBinder, wrapped: String, command: String): Result =
        try {
            var raw = transact(binder, wrapped)
            var reply = String(raw, Charsets.UTF_8)
            if (reply.lastIndexOf(RC_MARKER) < 0 && raw.isEmpty()) {
                // The service occasionally answers a valid ask with nothing at all. One quiet
                // retry settles whether that was a transient refusal or its real answer.
                Thread.sleep(RETRY_DELAY_MS)
                raw = transact(binder, wrapped)
                reply = String(raw, Charsets.UTF_8)
            }
            parseReply(command, raw, reply)
        } catch (t: Throwable) {
            DiagLog.w(TAG, "transaction failed: ${t.javaClass.simpleName}: ${t.message}")
            Result.TransactionFailed(t.javaClass.simpleName)
        }

    /** Reads one transaction's reply bytes into a [Result], forensics included when the marker is gone. */
    private fun parseReply(command: String, raw: ByteArray, reply: String): Result {
        val markerIndex = reply.lastIndexOf(RC_MARKER)
        if (markerIndex < 0) {
            // Byte-level forensics: an empty-looking reply may be zero bytes or bytes that do
            // not decode as text. The length and hex head tell those apart, and ride inside the
            // result so the card's detail line carries them without a logcat.
            val head = raw.take(48).joinToString(" ") { "%02x".format(it) }
            DiagLog.w(TAG, "no RC marker; command=[$command] len=${raw.size} head=[$head] utf8=${clip(reply)}")
            return Result.MalformedReply(
                if (reply.isBlank()) "[empty len=${raw.size}]" else clip(reply),
            )
        }
        val output = reply.substring(0, markerIndex).trim()
        val rc = reply.substring(markerIndex + RC_MARKER.length).trim().toIntOrNull()
        return when {
            rc == null -> {
                DiagLog.w(TAG, "RC not a number; reply=${clip(reply)}")
                Result.MalformedReply(output)
            }
            rc == 0 -> Result.Success(output)
            else -> Result.CommandFailed(rc, output)
        }
    }

    /** One line for the log, however much the service sent back. */
    private fun clip(text: String): String {
        val flat = text.replace('\n', ' ').replace('\r', ' ').trim()
        return if (flat.length <= 300) flat else flat.substring(0, 300) + "..."
    }


    /** The transaction itself: token, two ints, one UTF-8 byte array; back come the raw reply bytes. */
    private fun transact(binder: IBinder, command: String): ByteArray {
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            request.writeInterfaceToken(SERVICE_TOKEN)
            request.writeInt(8)
            request.writeInt(0)
            request.writeByteArray(command.toByteArray(Charsets.UTF_8))
            if (!binder.transact(TRANSACTION_CODE, request, reply, 0)) {
                throw IllegalStateException("Binder transaction rejected")
            }
            reply.readException()
            return reply.createByteArray() ?: ByteArray(0)
        } finally {
            reply.recycle()
            request.recycle()
        }
    }

    internal fun serviceBinder(): IBinder? =
        try {
            Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, SERVICE_NAME) as? IBinder
        } catch (_: Throwable) {
            null
        }
}

