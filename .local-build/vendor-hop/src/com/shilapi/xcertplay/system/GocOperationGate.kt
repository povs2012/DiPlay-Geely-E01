package com.shilapi.xcertplay.system

import java.util.concurrent.locks.ReentrantLock

/**
 * One gocsdk operation at a time.
 *
 * The head unit's gocsdk cannot survive two callers racing over it — a firmware install started while
 * a hijack launch is still polling would stop the service out from under the candidate being waited
 * on. Every long operation here enters through [run]: the first one in holds the lock and names
 * itself, and every other caller gets [onBusy] instead of waiting — the answer names who holds the
 * gate so the page can say so.
 */
internal object GocOperationGate {

    private const val FALLBACK_BUSY_NAME = "another-goc-operation"

    private val lock = ReentrantLock()

    /** What currently holds the gate, when it named itself. */
    @Volatile
    private var currentOperationName: String? = null

    /**
     * Runs [block] under the gate when it is free.
     *
     * [name] labels the operation while it runs; [onBusy] receives either that label or the fallback,
     * and answers in its place rather than blocking its caller.
     */
    fun <R> run(name: String?, onBusy: (String) -> R, block: () -> R): R {
        if (!lock.tryLock()) {
            return onBusy(currentOperationName ?: FALLBACK_BUSY_NAME)
        }
        // Only clear a name this call set: a nested entry keeps the outer operation's label until it ends.
        val namedHere = currentOperationName == null
        if (namedHere) currentOperationName = name
        try {
            return block()
        } finally {
            if (namedHere) currentOperationName = null
            lock.unlock()
        }
    }

    /**
     * Runs [block] under the gate, waiting for it when busy - the session path, which cannot start
     * without the listener a firmware operation is worth waiting out.
     */
    fun <R> runBlocked(name: String?, block: () -> R): R {
        lock.lock()
        val namedHere = currentOperationName == null
        if (namedHere) currentOperationName = name
        try {
            return block()
        } finally {
            if (namedHere) currentOperationName = null
            lock.unlock()
        }
    }
}
