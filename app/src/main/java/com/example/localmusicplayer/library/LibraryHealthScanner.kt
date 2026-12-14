package com.example.localmusicplayer.library

import android.app.PendingIntent
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

enum class LibraryHealthIssueType {
    ZERO_BYTE,
    CORRUPT,
    TRUNCATED,
}

data class LibraryHealthIssue(
    val track: MusicTrack,
    val type: LibraryHealthIssueType,
    val details: String,
)

data class DuplicateSongGroup(
    val tracks: List<MusicTrack>,
    val keepTrackId: String,
    val preselectedDeleteTrackIds: List<String>,
    val matchedByExactFrameHash: Boolean,
)

data class LibraryHealthReport(
    val scannedCount: Int,
    val duplicateGroups: List<DuplicateSongGroup>,
    val issues: List<LibraryHealthIssue>,
)

class LibraryHealthScanner(context: Context) {
    private val appContext = context.applicationContext

    suspend fun scan(tracks: List<MusicTrack>): LibraryHealthReport =
        withContext(Dispatchers.IO) {
            scanOnIo(tracks)
        }

    @RequiresApi(Build.VERSION_CODES.R)
    fun createDeleteRequest(uris: Collection<Uri>): PendingIntent {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "MediaStore delete requests require Android 11 or later."
        }
        val contentUris = uris.distinct().also { values ->
            require(values.isNotEmpty()) { "At least one item is required." }
            require(values.all { it.scheme == "content" }) {
                "MediaStore delete requests require content URIs."
            }
        }
        return MediaStore.createDeleteRequest(appContext.contentResolver, contentUris)
    }

    private fun scanOnIo(tracks: List<MusicTrack>): LibraryHealthReport {
        val fingerprints = mutableListOf<AudioFingerprint>()
        val issues = mutableListOf<LibraryHealthIssue>()

        tracks.forEach { track ->
            try {
                if (track.sizeBytes == 0L || hasZeroBytes(track.uri)) {
                    issues += LibraryHealthIssue(
                        track = track,
                        type = LibraryHealthIssueType.ZERO_BYTE,
                        details = "The audio file is empty.",
                    )
                    return@forEach
                }
                val fingerprint = fingerprint(track)
                if (fingerprint.truncated) {
                    issues += LibraryHealthIssue(
                        track = track,
                        type = LibraryHealthIssueType.TRUNCATED,
                        details = "The readable audio ends well before its declared duration.",
                    )
                }
                fingerprints += fingerprint
            } catch (exception: IOException) {
                issues += LibraryHealthIssue(
                    track,
                    LibraryHealthIssueType.CORRUPT,
                    exception.message ?: "The audio file could not be decoded.",
                )
            } catch (exception: IllegalArgumentException) {
                issues += LibraryHealthIssue(
                    track,
                    LibraryHealthIssueType.CORRUPT,
                    exception.message ?: "The audio file is not valid.",
                )
            } catch (exception: MediaCodec.CodecException) {
                issues += LibraryHealthIssue(
                    track,
                    LibraryHealthIssueType.CORRUPT,
                    exception.diagnosticInfo ?: "The audio decoder rejected the file.",
                )
            } catch (exception: IllegalStateException) {
                issues += LibraryHealthIssue(
                    track,
                    LibraryHealthIssueType.CORRUPT,
                    exception.message ?: "The audio file could not be decoded.",
                )
            } catch (exception: SecurityException) {
                issues += LibraryHealthIssue(
                    track,
                    LibraryHealthIssueType.CORRUPT,
                    exception.message ?: "Access to the audio file was denied.",
                )
            }
        }

        return LibraryHealthReport(
            scannedCount = tracks.size,
            duplicateGroups = findDuplicates(fingerprints),
            issues = issues,
        )
    }

    private fun hasZeroBytes(uri: Uri): Boolean {
        val descriptor = appContext.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Unable to open audio URI: $uri")
        return descriptor.use { it.statSize == 0L }
    }

    private fun fingerprint(track: MusicTrack): AudioFingerprint {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(appContext, track.uri, null)
            val audioTrackIndex = findAudioTrack(extractor)
            val format = extractor.getTrackFormat(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Audio track has no MIME type.")
            val formatDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else {
                track.durationMs * 1_000L
            }
            val frameHash = hashInteriorFrames(track.uri, formatDurationUs)
            val decoded = decodeEnergy(extractor, audioTrackIndex, format, formatDurationUs)
            val declaredDurationUs = formatDurationUs.takeIf { it > 0L }
                ?: track.durationMs * 1_000L
            val truncated = declaredDurationUs > 0L &&
                decoded.lastSampleTimeUs + truncationToleranceUs(declaredDurationUs) < declaredDurationUs
            if (decoded.frameCount == 0L) {
                throw IOException("No audio frames could be decoded.")
            }
            val mediaFormatBitrate = if (format.containsKey(MediaFormat.KEY_BIT_RATE)) {
                format.getInteger(MediaFormat.KEY_BIT_RATE).toLong()
            } else {
                0L
            }
            return AudioFingerprint(
                track = track,
                durationMs = declaredDurationUs / 1_000L,
                frameHash = frameHash,
                normalizedWindowEnergy = decoded.normalizedWindowEnergy,
                truncated = truncated,
                bitrateBps = mediaFormatBitrate.takeIf { it > 0L } ?: track.bitrateBps,
            )
        } finally {
            extractor.release()
        }
    }

    private fun hashInteriorFrames(uri: Uri, durationUs: Long): String {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(appContext, uri, null)
            val audioTrackIndex = findAudioTrack(extractor)
            extractor.selectTrack(audioTrackIndex)
            val digest = MessageDigest.getInstance("SHA-256")
            val sampleBuffer = ByteBuffer.allocate(MAX_COMPRESSED_SAMPLE_BYTES)
            INTERIOR_SAMPLE_FRACTIONS.forEach { fraction ->
                val targetTimeUs = (durationUs * fraction).toLong().coerceAtLeast(0L)
                extractor.seekTo(targetTimeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                sampleBuffer.clear()
                val sampleSize = extractor.readSampleData(sampleBuffer, 0)
                digest.update(fraction.toString().toByteArray(Charsets.UTF_8))
                if (sampleSize > 0) {
                    digest.update(sampleBuffer.array(), 0, sampleSize)
                }
            }
            return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        } finally {
            extractor.release()
        }
    }

    private fun decodeEnergy(
        extractor: MediaExtractor,
        audioTrackIndex: Int,
        inputFormat: MediaFormat,
        durationUs: Long,
    ): DecodedEnergy {
        extractor.selectTrack(audioTrackIndex)
        extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        val mime = inputFormat.getString(MediaFormat.KEY_MIME)
            ?: throw IOException("Audio track has no MIME type.")
        val decoder = MediaCodec.createDecoderByType(mime)
        val stats = Array(WINDOW_COUNT) { EnergyAccumulator() }
        val bufferInfo = MediaCodec.BufferInfo()
        var inputEnded = false
        var outputEnded = false
        var lastSampleTimeUs = 0L
        var decodedFrameCount = 0L
        var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

        try {
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()
            while (!outputEnded) {
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                            ?: throw IOException("Decoder returned no input buffer.")
                        inputBuffer.clear()
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inputIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputEnded = true
                        } else {
                            val sampleTimeUs = extractor.sampleTime
                            lastSampleTimeUs = sampleTimeUs
                            decoder.queueInputBuffer(inputIndex, 0, sampleSize, sampleTimeUs, 0)
                            extractor.advance()
                        }
                    }
                }

                val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = decoder.outputFormat
                        sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channelCount = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outputIndex >= 0 -> {
                        if (bufferInfo.size > 0) {
                            val outputBuffer = decoder.getOutputBuffer(outputIndex)
                                ?: throw IOException("Decoder returned no output buffer.")
                            decodedFrameCount += accumulateEnergy(
                                outputBuffer = outputBuffer,
                                offset = bufferInfo.offset,
                                size = bufferInfo.size,
                                presentationTimeUs = bufferInfo.presentationTimeUs,
                                sampleRate = sampleRate,
                                channelCount = channelCount,
                                pcmEncoding = pcmEncoding,
                                durationUs = durationUs,
                                accumulators = stats,
                            )
                        }
                        outputEnded = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        decoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
        } finally {
            decoder.release()
        }

        val energies = stats.map(EnergyAccumulator::rootMeanSquare)
        val maximumEnergy = energies.maxOrNull() ?: 0.0
        val normalized = if (maximumEnergy == 0.0) {
            List(WINDOW_COUNT) { 0.0 }
        } else {
            energies.map { it / maximumEnergy }
        }
        return DecodedEnergy(lastSampleTimeUs, decodedFrameCount, normalized)
    }

    private fun accumulateEnergy(
        outputBuffer: ByteBuffer,
        offset: Int,
        size: Int,
        presentationTimeUs: Long,
        sampleRate: Int,
        channelCount: Int,
        pcmEncoding: Int,
        durationUs: Long,
        accumulators: Array<EnergyAccumulator>,
    ): Long {
        require(sampleRate > 0 && channelCount > 0) { "Decoded audio has invalid channel metadata." }
        val bytesPerSample = when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_32BIT -> 4
            else -> throw IOException("Unsupported decoded PCM encoding: $pcmEncoding")
        }
        val bytesPerFrame = bytesPerSample * channelCount
        val frameCount = size / bytesPerFrame
        val buffer = outputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until frameCount) {
            var monoSample = 0.0
            val frameOffset = offset + frame * bytesPerFrame
            repeat(channelCount) { channel ->
                val sampleOffset = frameOffset + channel * bytesPerSample
                val sample = when (pcmEncoding) {
                    AudioFormat.ENCODING_PCM_8BIT ->
                        ((buffer.get(sampleOffset).toInt() and 0xff) - 128) / 128.0
                    AudioFormat.ENCODING_PCM_FLOAT -> buffer.getFloat(sampleOffset).toDouble()
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                        var value = (buffer.get(sampleOffset).toInt() and 0xff) or
                            ((buffer.get(sampleOffset + 1).toInt() and 0xff) shl 8) or
                            ((buffer.get(sampleOffset + 2).toInt() and 0xff) shl 16)
                        if (value and 0x800000 != 0) value = value or -0x1000000
                        value.toDouble() / 8_388_608.0
                    }
                    AudioFormat.ENCODING_PCM_32BIT ->
                        buffer.getInt(sampleOffset).toDouble() / Int.MAX_VALUE
                    else -> buffer.getShort(sampleOffset).toDouble() / Short.MAX_VALUE
                }
                monoSample += sample
            }
            monoSample /= channelCount
            val timestampUs = presentationTimeUs + frame * 1_000_000L / sampleRate
            val window = ((timestampUs.coerceAtLeast(0L) * WINDOW_COUNT) /
                durationUs.coerceAtLeast(1L))
                .toInt()
                .coerceIn(0, WINDOW_COUNT - 1)
            accumulators[window].add(monoSample)
        }
        return frameCount.toLong()
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int {
        for (trackIndex in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(trackIndex).getString(MediaFormat.KEY_MIME)
            if (mime?.startsWith("audio/") == true) return trackIndex
        }
        throw IOException("No audio track was found.")
    }

    private fun findDuplicates(fingerprints: List<AudioFingerprint>): List<DuplicateSongGroup> {
        val parent = IntArray(fingerprints.size) { it }
        val exactMatches = mutableSetOf<Pair<Int, Int>>()

        fun root(index: Int): Int {
            var current = index
            while (parent[current] != current) {
                parent[current] = parent[parent[current]]
                current = parent[current]
            }
            return current
        }

        fun union(left: Int, right: Int) {
            val leftRoot = root(left)
            val rightRoot = root(right)
            if (leftRoot != rightRoot) parent[rightRoot] = leftRoot
        }

        for (left in fingerprints.indices) {
            for (right in left + 1 until fingerprints.size) {
                val first = fingerprints[left]
                val second = fingerprints[right]
                if (!durationsMatch(first.durationMs, second.durationMs)) continue
                val exact = first.frameHash == second.frameHash
                if (exact || energiesMatch(first.normalizedWindowEnergy, second.normalizedWindowEnergy)) {
                    union(left, right)
                    if (exact) exactMatches += left to right
                }
            }
        }

        return fingerprints.indices
            .groupBy(::root)
            .values
            .filter { it.size > 1 }
            .map { indices ->
                val hasExactMatch = indices.drop(1).any { index ->
                    indices.takeWhile { it != index }.any { previous ->
                        (previous to index) in exactMatches || (index to previous) in exactMatches
                    }
                }
                val ranked = indices
                    .map { fingerprints[it] }
                    .sortedWith(FINGERPRINT_QUALITY_COMPARATOR.reversed())
                val best = ranked.first()
                val lowerQualityTracks = ranked
                    .drop(1)
                    .filter { FINGERPRINT_QUALITY_COMPARATOR.compare(it, best) < 0 }
                    .map { it.track }
                DuplicateSongGroup(
                    tracks = ranked.map { it.track },
                    keepTrackId = best.track.id,
                    preselectedDeleteTrackIds = lowerQualityTracks.map { it.id },
                    matchedByExactFrameHash = hasExactMatch,
                )
            }
    }

    private fun durationsMatch(firstMs: Long, secondMs: Long): Boolean {
        val difference = abs(firstMs - secondMs)
        val tolerance = max(
            MIN_DURATION_TOLERANCE_MS.toDouble(),
            max(firstMs, secondMs).toDouble() * DURATION_TOLERANCE_RATIO,
        ).toLong()
        return difference <= tolerance
    }

    private fun energiesMatch(first: List<Double>, second: List<Double>): Boolean =
        first.size == WINDOW_COUNT &&
            second.size == WINDOW_COUNT &&
            first.any { it > 0.0 } &&
            second.any { it > 0.0 } &&
            first.indices.all { index -> abs(first[index] - second[index]) <= ENERGY_TOLERANCE }

    private fun truncationToleranceUs(durationUs: Long): Long =
        max(MIN_TRUNCATION_TOLERANCE_US, (durationUs * TRUNCATION_TOLERANCE_RATIO).toLong())

    private data class AudioFingerprint(
        val track: MusicTrack,
        val durationMs: Long,
        val frameHash: String,
        val normalizedWindowEnergy: List<Double>,
        val truncated: Boolean,
        val bitrateBps: Long,
    )

    private data class DecodedEnergy(
        val lastSampleTimeUs: Long,
        val frameCount: Long,
        val normalizedWindowEnergy: List<Double>,
    )

    private class EnergyAccumulator {
        private var sumSquares = 0.0
        private var count = 0L

        fun add(sample: Double) {
            sumSquares += sample * sample
            count++
        }

        fun rootMeanSquare(): Double =
            if (count == 0L) 0.0 else sqrt(sumSquares / count)
    }

    private companion object {
        const val CODEC_TIMEOUT_US = 10_000L
        const val MAX_COMPRESSED_SAMPLE_BYTES = 2 * 1024 * 1024
        const val WINDOW_COUNT = 5
        const val ENERGY_TOLERANCE = 0.08
        const val MIN_DURATION_TOLERANCE_MS = 1_500L
        const val DURATION_TOLERANCE_RATIO = 0.015
        const val MIN_TRUNCATION_TOLERANCE_US = 2_000_000L
        const val TRUNCATION_TOLERANCE_RATIO = 0.03
        val INTERIOR_SAMPLE_FRACTIONS = listOf(0.25, 0.5, 0.75)
        val FINGERPRINT_QUALITY_COMPARATOR =
            compareBy<AudioFingerprint> { isLossless(it.track) }
                .thenBy { it.bitrateBps }
                .thenBy { it.track.sizeBytes }

        fun isLossless(track: MusicTrack): Boolean {
            val mimeType = track.mimeType.lowercase()
            val displayName = track.displayName.lowercase()
            return mimeType.contains("flac") ||
                mimeType.contains("wav") ||
                displayName.endsWith(".flac") ||
                displayName.endsWith(".wav")
        }
    }
}
