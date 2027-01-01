package com.lagradost.cloudstream3.ui.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Passive, zero-distortion ExoPlayer [AudioProcessor] for Tier 3 (Approach A) subtitle auto-sync.
 *
 * - Passes PCM bytes through bit-for-bit untouched so audio quality & latency are unaffected.
 * - When idle ([collecting] == false), skips all DSP work in O(1).
 * - When armed, filters mono-downmixed audio to the ~300Hz–3400Hz human voice band (language-
 *   agnostic: works equally for English, Japanese, Chinese, Korean, Hindi, etc.) and combines
 *   energy with short-term syllable modulation so flat BGM is naturally suppressed.
 * - Collects a compact 50ms-bin window (max 90s = ~7 KB RAM), disarms itself, and notifies [onWindowReady].
 */
@UnstableApi
class SpeechEnergyAudioProcessor : AudioProcessor {
    private var format: AudioFormat = AudioFormat.NOT_SET
    private var isFloat = false
    private var sampleRate = 48_000
    private var channelCount = 2

    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    // Lightweight single-pole voice-band filter coefficients (300Hz HP + 3400Hz LP)
    private var hpAlpha = 0.96f
    private var lpAlpha = 0.31f
    private var prevRaw = 0f
    private var hpOut = 0f
    private var lpOut = 0f

    // 50ms bin accumulator + 10ms sub-frame modulation (syllables modulate; flat BGM doesn't)
    private var binTargetSamples = 2400
    private var subFrameTargetSamples = 480
    private var binSamples = 0
    private var subSamples = 0
    private var binEnergySq = 0.0
    private var subEnergySq = 0.0
    private var prevSubRms = 0f
    private var binModulationSum = 0f
    private var binSubCount = 0

    private val collectLock = Any()
    @Volatile
    private var collecting = false
    private var windowStartMs = 0L
    private var targetBins = 1200 // 60 seconds @ 50ms
    private var bins = FloatArray(0)
    private var binIndex = 0
    private var isDriftPass = false

    @Volatile
    var onWindowReady: ((windowStartMs: Long, bins: FloatArray, isDriftCheck: Boolean) -> Unit)? = null

    fun isCollecting(): Boolean = collecting

    /** Arms collection of a [durationSec]-second voice-activity window starting at [startPosMs]. */
    fun startWindow(startPosMs: Long, durationSec: Int = 60, driftCheck: Boolean = false) {
        val count = ((durationSec * 1000L) / SubtitleSyncEngine.BIN_MS).toInt().coerceIn(240, 1800)
        synchronized(collectLock) {
            windowStartMs = startPosMs.coerceAtLeast(0L)
            targetBins = count
            bins = FloatArray(count)
            binIndex = 0
            isDriftPass = driftCheck
            resetAccumulatorsLocked()
            collecting = true
        }
    }

    fun stopCollection() {
        synchronized(collectLock) {
            collecting = false
            resetAccumulatorsLocked()
        }
    }

    private fun resetAccumulatorsLocked() {
        prevRaw = 0f
        hpOut = 0f
        lpOut = 0f
        binSamples = 0
        subSamples = 0
        binEnergySq = 0.0
        subEnergySq = 0.0
        prevSubRms = 0f
        binModulationSum = 0f
        binSubCount = 0
    }

    override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return inputAudioFormat
        }
        format = inputAudioFormat
        isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)

        // Single-pole filter coefficients for 300Hz HP and 3400Hz LP
        val dt = 1.0 / sampleRate
        val rcHp = 1.0 / (2.0 * PI * 300.0)
        hpAlpha = (rcHp / (rcHp + dt)).toFloat()
        val rcLp = 1.0 / (2.0 * PI * 3400.0)
        lpAlpha = (dt / (rcLp + dt)).toFloat()

        binTargetSamples = (sampleRate / 20).coerceAtLeast(400) // 50ms
        subFrameTargetSamples = (sampleRate / 100).coerceAtLeast(80) // 10ms
        synchronized(collectLock) { resetAccumulatorsLocked() }
        return inputAudioFormat
    }

    override fun isActive(): Boolean =
        format != AudioFormat.NOT_SET &&
            (format.encoding == C.ENCODING_PCM_16BIT || format.encoding == C.ENCODING_PCM_FLOAT)

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val remaining = inputBuffer.remaining()

        if (collecting && isActive()) {
            // Inspect a read-only duplicate without altering inputBuffer contents or audio output
            val dup = inputBuffer.duplicate().order(ByteOrder.nativeOrder())
            analyzePcm(dup)
        }

        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    private fun analyzePcm(buf: ByteBuffer) {
        val bytesPerSample = if (isFloat) 4 else 2
        val frameSize = channelCount * bytesPerSample
        if (frameSize <= 0) return
        val frameCount = buf.remaining() / frameSize
        if (frameCount <= 0) return

        var readyBins: FloatArray? = null
        var readyStart = 0L
        var readyDrift = false

        synchronized(collectLock) {
            if (!collecting) return
            val invChannels = 1f / channelCount.toFloat()
            for (f in 0 until frameCount) {
                var mono = 0f
                if (isFloat) {
                    for (c in 0 until channelCount) mono += buf.getFloat()
                } else {
                    for (c in 0 until channelCount) mono += buf.getShort() / 32768f
                }
                mono *= invChannels

                // 300Hz high-pass -> 3400Hz low-pass voice-band isolation
                hpOut = hpAlpha * (hpOut + mono - prevRaw)
                prevRaw = mono
                lpOut += lpAlpha * (hpOut - lpOut)

                val energy = (lpOut * lpOut).toDouble()
                binEnergySq += energy
                subEnergySq += energy
                binSamples++
                subSamples++

                if (subSamples >= subFrameTargetSamples) {
                    val subRms = sqrt(subEnergySq / subSamples).toFloat()
                    if (binSubCount > 0) {
                        binModulationSum += abs(subRms - prevSubRms)
                    }
                    prevSubRms = subRms
                    subEnergySq = 0.0
                    subSamples = 0
                    binSubCount++
                }

                if (binSamples >= binTargetSamples) {
                    val rms = sqrt(binEnergySq / binSamples).toFloat()
                    val avgMod = if (binSubCount > 1) binModulationSum / (binSubCount - 1) else 0f
                    // Blend energy with syllable-rate modulation to suppress steady BGM / hum
                    val score = rms * 0.65f + (avgMod * 3.0f).coerceAtMost(rms * 1.5f) * 0.35f
                    if (binIndex < bins.size) {
                        bins[binIndex++] = score
                    }
                    binEnergySq = 0.0
                    binSamples = 0
                    binModulationSum = 0f
                    binSubCount = 0

                    if (binIndex >= targetBins) {
                        collecting = false
                        readyBins = bins
                        readyStart = windowStartMs
                        readyDrift = isDriftPass
                        bins = FloatArray(0)
                        break
                    }
                }
            }
        }

        val finished = readyBins
        if (finished != null) {
            onWindowReady?.invoke(readyStart, finished, readyDrift)
        }
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer {
        val out = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return out
    }

    override fun isEnded(): Boolean =
        inputEnded && outputBuffer === AudioProcessor.EMPTY_BUFFER

    @Suppress("OVERRIDE_DEPRECATION")
    override fun flush() {
        // Seeking invalidates the current contiguous audio window; stop cleanly so caller can re-arm.
        stopCollection()
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
    }

    override fun reset() {
        flush()
        format = AudioFormat.NOT_SET
        isFloat = false
    }

    private var internalOut: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private fun replaceOutputBuffer(size: Int): ByteBuffer {
        if (internalOut.capacity() < size) {
            internalOut = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        } else {
            internalOut.clear()
        }
        outputBuffer = internalOut
        return internalOut
    }
}
