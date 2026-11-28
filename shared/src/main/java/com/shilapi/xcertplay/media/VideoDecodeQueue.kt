package com.shilapi.xcertplay.media

import android.view.Surface
import com.shilapi.xcertplay.airplay.VideoCodec
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

internal sealed interface VideoJob {
    data class Config(val codec: VideoCodec, val codecData: ByteArray) : VideoJob
    data class Frame(val nalus: ByteArray, val receivedNs: Long = System.nanoTime()) : VideoJob
    data class SurfaceChanged(
        val surface: Surface?,
        val applied: (Boolean) -> Unit = {},
    ) : VideoJob
    data object Resync : VideoJob

    /** A frame was lost before it reached this queue; dependents must not be decoded (#288). */
    data object ReferenceLost : VideoJob
}

/** Do not resume dependent pictures after losing a reference frame. */
internal class VideoReferenceChain {
    var needsKeyFrame = true
        private set
    fun reset() { needsKeyFrame = true }
    fun accepts(bytes: ByteArray, codec: VideoCodec): Boolean =
        !needsKeyFrame || MediaCodecSupport.isRandomAccessLengthPrefixed(bytes, codec)
    fun onQueued() { needsKeyFrame = false }
}

/** Limit latency and memory without ever dropping a reference frame silently. */
internal class VideoDecodeQueue(
    // Wi-Fi delivers frames in bursts after a radio gap; the decoder's 800 ms age check bounds latency.
    private val maxFrames: Int = 60,
    private val maxBytes: Int = 8 * 1024 * 1024,
) {
    private val jobs = LinkedBlockingQueue<VideoJob>()
    private var queuedFrames = 0
    private var queuedBytes = 0L

    @Synchronized fun offer(job: VideoJob) {
        if (job is VideoJob.Frame) {
            val frameBytes = job.nalus.size.toLong()
            if (queuedFrames >= maxFrames || queuedBytes + frameBytes > maxBytes) {
                discardFrames()
                jobs.offer(VideoJob.Resync)
            }
            // A single oversized frame is also a lost reference chain.
            if (frameBytes > maxBytes) return
            queuedFrames++
            queuedBytes += frameBytes
        }
        jobs.offer(job)
    }

    @Synchronized fun discardFrames() {
        val iterator = jobs.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            if (item is VideoJob.Frame || item is VideoJob.Resync) iterator.remove()
        }
        queuedFrames = 0
        queuedBytes = 0L
    }

    /**
     * Offers one frame, waiting up to [waitMillis] for a slot instead of dropping at once (#288).
     *
     * Ported from legacy ScreenStream's decrypt queue: on units whose decode pipeline is barely as
     * fast as the stream, one slow stretch fills the queue and plain-offer drops shatter the
     * reference chain — mosaic blocks and a frozen picture while rx stays healthy. Waiting stalls
     * the receive loop instead, TCP backpressure paces the iPhone, and spikes degrade into latency
     * rather than lost frames. Returns false when still full after the grace wait; the caller then
     * keeps its existing overflow path. Never holds the queue monitor while waiting, so the decoder
     * thread can drain concurrently.
     */
    fun offerAwaitingSlot(job: VideoJob.Frame, waitMillis: Long): Boolean {
        // An oversized frame can never fit; send it straight to the overflow handling.
        if (job.nalus.size > maxBytes) return false
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis)
        while (true) {
            val fits = synchronized(this) {
                if (queuedFrames < maxFrames && queuedBytes + job.nalus.size <= maxBytes) {
                    queuedFrames++
                    queuedBytes += job.nalus.size
                    jobs.offer(job)
                    true
                } else {
                    false
                }
            }
            if (fits) return true
            if (System.nanoTime() >= deadlineNs) return false
            try {
                Thread.sleep(2)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    fun poll(timeoutMillis: Long): VideoJob? {
        val job = jobs.poll(timeoutMillis, TimeUnit.MILLISECONDS) ?: return null
        synchronized(this) {
            if (job is VideoJob.Frame) {
                queuedFrames = maxOf(0, queuedFrames - 1)
                queuedBytes = maxOf(0L, queuedBytes - job.nalus.size)
            }
        }
        return job
    }
}

/** Drain output while waiting for input: full output buffers can otherwise starve input forever. */
internal object VideoInputPump {
    fun acquire(
        running: () -> Boolean,
        drain: () -> Unit,
        dequeue: () -> Int,
        nanoTime: () -> Long = System::nanoTime,
        timeoutNs: Long = TimeUnit.MILLISECONDS.toNanos(500),
    ): Int {
        val start = nanoTime()
        while (running()) {
            drain()
            val index = dequeue()
            if (index >= 0) return index
            if (nanoTime() - start >= timeoutNs) break
        }
        return -1
    }
}
