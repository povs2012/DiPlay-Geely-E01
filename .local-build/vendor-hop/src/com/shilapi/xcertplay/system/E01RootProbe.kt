package com.shilapi.xcertplay.system

import java.util.regex.Pattern

/**
 * Whether the root bridge actually runs as root, by asking it who it is.
 *
 * One `/system/bin/id` through the bridge; the uid out of its output decides. This is the check the
 * connection page's status line and the firmware card's preflight both rest on, so it answers what
 * the service said rather than what this side hopes.
 */
internal object E01RootProbe {

    /** What asking the bridge who it is came back as. */
    sealed class Result {
        /** uid=0: the bridge runs commands as root. */
        data class RootAvailable(val idOutput: String) : Result()

        /** The service answered, but not as root. */
        data class NotRoot(val uid: Int, val idOutput: String) : Result()

        /** The id line never produced a uid, or exited non-zero, or came back malformed. */
        data class CommandFailed(val detail: String) : Result()

        /** The binder transaction itself failed. */
        data class TransactionFailed(val kind: String) : Result()

        /** There is no ExtraUtilsService on this head unit to ask. */
        object ServiceUnavailable : Result()
    }

    private val UID_PATTERN = Pattern.compile("uid=(\\d+)")

    /** Asks the bridge to run `/system/bin/id` and reads the uid out of its output. */
    fun probe(): Result {
        val binder = E01RootBridge.serviceBinder() ?: return Result.ServiceUnavailable
        return when (val answer = E01RootBridge.execute(binder, "/system/bin/id")) {
            is E01RootBridge.Result.Success -> {
                val output = answer.output.trim()
                val matcher = UID_PATTERN.matcher(output)
                val uid = if (matcher.find()) matcher.group(1)?.toIntOrNull() else null
                when (uid) {
                    null -> Result.CommandFailed(output)
                    0 -> Result.RootAvailable(output)
                    else -> Result.NotRoot(uid, output)
                }
            }
            is E01RootBridge.Result.CommandFailed -> Result.CommandFailed("id rc=" + answer.exitCode)
            is E01RootBridge.Result.MalformedReply -> Result.CommandFailed(answer.output)
            is E01RootBridge.Result.TransactionFailed -> Result.TransactionFailed(answer.kind)
            E01RootBridge.Result.ServiceUnavailable -> Result.ServiceUnavailable
        }
    }
}
