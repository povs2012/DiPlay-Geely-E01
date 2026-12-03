package com.shilapi.xcertplay.system

/**
 * The payload encryption key.
 *
 * The key lives in the native half ([payload_crypto](../../../../../../../jni/payload_key.h)) rather
 * than in a class constant pool: a string or a byte-array literal in Kotlin survives every shrink and
 * every dump of the APK's dex. The library exports one function that returns the same thirty-two bytes
 * the build encrypted the payloads with.
 */
object PayloadKey {

    init {
        System.loadLibrary("payload_crypto")
    }

    /** The thirty-two payload-encryption bytes. */
    external fun nativeKey(): ByteArray

    /** The key as [nativeKey] returns it. */
    fun key(): ByteArray = nativeKey()
}
