package com.shilapi.xcertplay.system

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Installs the hop's payloads from this build's encrypted assets into the app's own files.
 *
 * Assets arrive AES/GCM-encrypted with a twelve-byte nonce ahead of the ciphertext; the key comes from
 * [PayloadKey]. Everything lands in `payload/` under no-backup files - nothing here ever writes /system,
 * and nothing survives an uninstall.
 */
internal object GocPayloadStore {

    private const val CANDIDATE_NAME = "gocsdk-spp-uuid128-v2"
    private const val CANDIDATE_PIN_NAME = "candidate-sha"
    private const val NONCE_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private val SHA256_PATTERN = Regex("^[0-9a-f]{64}$")

    /** Where payloads live on the head unit; created on first use. */
    fun payloadDir(context: Context): File {
        val base =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) context.noBackupFilesDir else context.filesDir

        val dir = File(base, "payload")
        if (dir.isDirectory || dir.mkdirs()) return dir
        throw IllegalStateException("Could not create GOC payload directory")
    }

    /** The candidate sha this build pins, read from the installed pin file. */
    fun candidateSha(context: Context, dir: File): String {
        val text = scriptFile(context, dir, CANDIDATE_PIN_NAME).readText().trim().lowercase(Locale.ROOT)
        if (!SHA256_PATTERN.matches(text)) {
            throw IllegalStateException("candidate-sha is not a SHA-256")
        }
        return text
    }

    /**
     * Makes sure the candidate binary on disk is this build's.
     *
     * A file already matching the pin stays; anything else - missing, older, replaced - is decrypted
     * again, verified against the pin byte-for-byte by hash, and only then swapped in by rename.
     */
    fun ensureCandidateInstalled(context: Context, dir: File, sha: String?) {
        val target = File(dir, CANDIDATE_NAME)
        if (target.isFile && sha != null && sha256Hex(target) == sha) return
        val staging = File(dir, "$CANDIDATE_NAME.new")
        staging.delete()
        context.assets.open(assetPath(CANDIDATE_NAME)).use { encrypted ->
            val key = PayloadKey.key()
            val nonce = ByteArray(NONCE_BYTES)
            var filled = 0
            while (filled < NONCE_BYTES) {
                val read = encrypted.read(nonce, filled, NONCE_BYTES - filled)
                if (read <= 0) {
                    throw IllegalStateException("GOC payload asset is too short to hold a nonce")
                }
                filled += read
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
            CipherInputStream(encrypted, cipher).use { plain ->
                FileOutputStream(staging).use { out -> plain.copyTo(out) }
            }
            if (sha == null || sha256Hex(staging) != sha) {
                staging.delete()
                throw IllegalStateException("GOC payload hash mismatch: ${assetPath(CANDIDATE_NAME)}")
            }
            makeExecutable(staging)
            target.delete()
            if (!staging.renameTo(target)) {
                throw IllegalStateException("Could not install GOC payload: ${assetPath(CANDIDATE_NAME)}")
            }
        }
    }

    /** Installs one script asset when its bytes differ from what is on disk; answers its file. */
    fun scriptFile(context: Context, dir: File, name: String): File {
        val target = File(dir, name)
        context.assets.open(assetPath(name)).use { encrypted ->
            val all = encrypted.readBytes()
            if (all.size <= NONCE_BYTES) {
                throw IllegalStateException("GOC payload asset is too short to hold a nonce")
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(PayloadKey.key(), "AES"),
                GCMParameterSpec(GCM_TAG_BITS, all, 0, NONCE_BYTES),
            )
            val text = String(cipher.doFinal(all, NONCE_BYTES, all.size - NONCE_BYTES), Charsets.UTF_8)
            if (!target.isFile || target.readText() != text) {
                val staging = File(target.parentFile, target.name + ".new")
                staging.writeText(text)
                makeExecutable(staging)
                target.delete()
                if (!staging.renameTo(target)) {
                    throw IllegalStateException("Could not install GOC script: ${target.name}")
                }
            }
        }
        return target
    }

    /** The SHA-256 of [file]'s bytes as lowercase hex. */
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { String.format("%02x", it) }
    }

    /** Owner-only rwx; a file the shell cannot run would fail later and further from the reason. */
    private fun makeExecutable(file: File) {
        if (!file.setReadable(true, true) ||
            !file.setWritable(true, true) ||
            !file.setExecutable(true, true)
        ) {
            throw IllegalStateException("Check failed.")
        }
    }

    private fun assetPath(name: String): String = "payload/$name.enc"
}
