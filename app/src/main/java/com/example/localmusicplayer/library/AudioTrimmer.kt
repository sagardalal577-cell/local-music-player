package com.example.localmusicplayer.library

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.WorkerThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.min

enum class TrimOutputFormat {
    M4A_AAC,
    MP3,
}

data class AudioTrimResult(
    val uri: Uri,
    val outputFormat: TrimOutputFormat,
    val actualStartMs: Long,
    val actualEndMs: Long,
)

class AudioTrimmer(context: Context) {
    private val appContext = context.applicationContext

    suspend fun trim(
        track: MusicTrack,
        startMs: Long,
        endMs: Long,
        outputFormat: TrimOutputFormat,
    ): AudioTrimResult = withContext(Dispatchers.IO) {
        require(startMs >= 0L && endMs > startMs) {
            "The trim range must have a non-negative start and end after the start."
        }
        require(track.durationMs <= 0L || endMs <= track.durationMs) {
            "The trim range must end within the song duration."
        }

        val sourceMime = findAudioTrackFormat(track.uri).getString(MediaFormat.KEY_MIME)
            ?: throw IOException("The source audio track has no MIME type.")
        if (outputFormat == TrimOutputFormat.MP3 && sourceMime != MediaFormat.MIMETYPE_AUDIO_MPEG) {
            throw IllegalArgumentException("MP3 output is available only when the source is MP3.")
        }

        val destination = createDestination(track, outputFormat)
        var completed = false
        var temporaryPcm: File? = null
        try {
            val range = when (outputFormat) {
                TrimOutputFormat.MP3 -> copyMp3Frames(
                    sourceUri = track.uri,
                    startUs = startMs * 1_000L,
                    endUs = endMs * 1_000L,
                    destination = destination,
                )
                TrimOutputFormat.M4A_AAC -> {
                    temporaryPcm = File.createTempFile("audio-trim-", ".pcm", appContext.cacheDir)
                    val pcmInfo = decodeRangeToPcm(
                        sourceUri = track.uri,
                        startUs = startMs * 1_000L,
                        endUs = endMs * 1_000L,
                        temporaryFile = temporaryPcm,
                    )
                    encodePcmToM4a(temporaryPcm, pcmInfo, destination)
                    ActualRange(pcmInfo.actualStartUs, pcmInfo.actualEndUs)
                }
            }
            publishDestination(destination)
            completed = true
            AudioTrimResult(
                uri = destination.uri,
                outputFormat = outputFormat,
                actualStartMs = range.startUs / 1_000L,
                actualEndMs = range.endUs / 1_000L,
            )
        } finally {
            val pcmFile = temporaryPcm
            if (pcmFile != null && pcmFile.exists() && !pcmFile.delete()) {
                Log.e(TAG, "Unable to remove temporary PCM file: ${pcmFile.absolutePath}")
            }
            if (!completed) deleteDestination(destination)
        }
    }

    @WorkerThread
    private fun copyMp3Frames(
        sourceUri: Uri,
        startUs: Long,
        endUs: Long,
        destination: TrimDestination,
    ): ActualRange {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(appContext, sourceUri, null)
            val trackIndex = findAudioTrackIndex(extractor)
            val format = extractor.getTrackFormat(trackIndex)
            require(format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_MPEG) {
                "The source track is not MP3."
            }
            extractor.selectTrack(trackIndex)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val sampleBuffer = ByteBuffer.allocate(MAX_COMPRESSED_SAMPLE_BYTES)
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            if (sampleRate <= 0) throw IOException("The MP3 sample rate is invalid.")
            val samplesPerFrame = if (sampleRate < MPEG1_SAMPLE_RATE_MIN) {
                MPEG2_LAYER3_SAMPLES_PER_FRAME
            } else {
                MPEG1_LAYER3_SAMPLES_PER_FRAME
            }
            val frameDurationUs = samplesPerFrame * 1_000_000L / sampleRate
            val output = openOutputStream(destination)
            output.use { stream ->
                var actualStartUs = -1L
                var actualEndUs = -1L
                var lastFrameTimeUs = -1L
                while (true) {
                    val sampleTimeUs = extractor.sampleTime
                    if (sampleTimeUs < 0L) break
                    if (sampleTimeUs >= endUs) {
                        actualEndUs = sampleTimeUs
                        break
                    }
                    if (
                        sampleTimeUs >= startUs ||
                        sampleTimeUs + frameDurationUs > startUs
                    ) {
                        sampleBuffer.clear()
                        val sampleSize = extractor.readSampleData(sampleBuffer, 0)
                        if (sampleSize <= 0) {
                            throw IOException("Unable to read an MP3 frame.")
                        }
                        stream.write(sampleBuffer.array(), 0, sampleSize)
                        if (actualStartUs < 0L) actualStartUs = sampleTimeUs
                        lastFrameTimeUs = sampleTimeUs
                    }
                    if (!extractor.advance()) break
                }
                if (actualStartUs < 0L || lastFrameTimeUs < 0L) {
                    throw IOException("The selected range contains no complete MP3 frames.")
                }
                if (actualEndUs <= lastFrameTimeUs) {
                    actualEndUs = lastFrameTimeUs + frameDurationUs
                }
                return ActualRange(actualStartUs, actualEndUs)
            }
        } finally {
            extractor.release()
        }
    }

    @WorkerThread
    private fun decodeRangeToPcm(
        sourceUri: Uri,
        startUs: Long,
        endUs: Long,
        temporaryFile: File,
    ): PcmInfo {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(appContext, sourceUri, null)
            val trackIndex = findAudioTrackIndex(extractor)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            extractor.selectTrack(trackIndex)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("The source audio track has no MIME type.")
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var inputEnded = false
            var outputEnded = false
            var firstIncludedFrameUs = -1L
            var lastIncludedFrameEndUs = -1L
            var includedFrameCount = 0L
            val bufferInfo = MediaCodec.BufferInfo()

            FileOutputStream(temporaryFile).use { pcmOutput ->
                while (!outputEnded) {
                    if (!inputEnded) {
                        val inputIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inputIndex >= 0) {
                            val inputBuffer = decoder.getInputBuffer(inputIndex)
                                ?: throw IOException("Decoder returned no input buffer.")
                            inputBuffer.clear()
                            val sampleTimeUs = extractor.sampleTime
                            val sampleSize = if (sampleTimeUs >= 0L && sampleTimeUs < endUs) {
                                extractor.readSampleData(inputBuffer, 0)
                            } else {
                                -1
                            }
                            if (sampleSize <= 0) {
                                decoder.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputEnded = true
                            } else {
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
                                val written = writePcm16Range(
                                    outputBuffer = outputBuffer,
                                    offset = bufferInfo.offset,
                                    size = bufferInfo.size,
                                    presentationTimeUs = bufferInfo.presentationTimeUs,
                                    startUs = startUs,
                                    endUs = endUs,
                                    sampleRate = sampleRate,
                                    channelCount = channelCount,
                                    pcmEncoding = pcmEncoding,
                                    output = pcmOutput,
                                )
                                if (written.frameCount > 0L) {
                                    if (firstIncludedFrameUs < 0L) {
                                        firstIncludedFrameUs = written.firstFrameTimeUs
                                    }
                                    lastIncludedFrameEndUs = written.endFrameTimeUs
                                    includedFrameCount += written.frameCount
                                }
                            }
                            outputEnded =
                                bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }

            if (includedFrameCount == 0L) {
                throw IOException("The selected range contains no decodable audio frames.")
            }
            return PcmInfo(
                sampleRate = sampleRate,
                channelCount = channelCount,
                frameCount = includedFrameCount,
                actualStartUs = firstIncludedFrameUs,
                actualEndUs = lastIncludedFrameEndUs,
            )
        } finally {
            try {
                decoder?.release()
            } finally {
                extractor.release()
            }
        }
    }

    private fun writePcm16Range(
        outputBuffer: ByteBuffer,
        offset: Int,
        size: Int,
        presentationTimeUs: Long,
        startUs: Long,
        endUs: Long,
        sampleRate: Int,
        channelCount: Int,
        pcmEncoding: Int,
        output: OutputStream,
    ): PcmBlock {
        require(sampleRate > 0 && channelCount > 0) { "Decoded audio has invalid channel metadata." }
        val bytesPerSample = bytesPerSample(pcmEncoding)
        val bytesPerFrame = bytesPerSample * channelCount
        val frameCount = size / bytesPerFrame
        val source = outputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val converted = ByteArray(frameCount * channelCount * PCM_16_BIT_BYTES)
        var convertedOffset = 0
        var firstFrameUs = -1L
        var lastFrameEndUs = -1L
        var writtenFrameCount = 0L

        for (frame in 0 until frameCount) {
            val timestampUs = presentationTimeUs + frame * 1_000_000L / sampleRate
            if (timestampUs < startUs || timestampUs >= endUs) continue
            if (firstFrameUs < 0L) firstFrameUs = timestampUs
            repeat(channelCount) { channel ->
                val sampleOffset = offset + frame * bytesPerFrame + channel * bytesPerSample
                val sample = readPcmSample(source, sampleOffset, pcmEncoding)
                val pcm16 = (sample.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                converted[convertedOffset++] = pcm16.toByte()
                converted[convertedOffset++] = (pcm16 shr 8).toByte()
            }
            writtenFrameCount++
            lastFrameEndUs = timestampUs + 1_000_000L / sampleRate
        }
        if (writtenFrameCount > 0L) {
            output.write(converted, 0, convertedOffset)
        }
        return PcmBlock(writtenFrameCount, firstFrameUs, lastFrameEndUs)
    }

    @WorkerThread
    private fun encodePcmToM4a(
        pcmFile: File,
        pcmInfo: PcmInfo,
        destination: TrimDestination,
    ) {
        val encoderFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            pcmInfo.sampleRate,
            pcmInfo.channelCount,
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, if (pcmInfo.channelCount == 1) 128_000 else 192_000)
            setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, ENCODER_INPUT_BUFFER_BYTES)
        }
        val codecName = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .findEncoderForFormat(encoderFormat)
            ?: throw IOException("This device has no AAC encoder for the source audio format.")
        val expectedPcmBytes =
            pcmInfo.frameCount * pcmInfo.channelCount * PCM_16_BIT_BYTES
        if (pcmFile.length() != expectedPcmBytes) {
            throw IOException("The temporary PCM data is incomplete.")
        }
        val encoder = MediaCodec.createByCodecName(codecName)
        val muxerTarget = try {
            createMuxer(destination)
        } catch (exception: IOException) {
            encoder.release()
            throw exception
        } catch (exception: RuntimeException) {
            encoder.release()
            throw exception
        }
        var muxerStarted = false
        var succeeded = false
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            BufferedInputStream(FileInputStream(pcmFile)).use { pcmInput ->
                val bytesPerFrame = pcmInfo.channelCount * PCM_16_BIT_BYTES
                var inputEnded = false
                var outputEnded = false
                var framesQueued = 0L
                var remainingBytes = pcmFile.length()
                var muxerTrackIndex = -1

                while (!outputEnded) {
                    if (!inputEnded) {
                        val inputIndex = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inputIndex >= 0) {
                            val inputBuffer = encoder.getInputBuffer(inputIndex)
                                ?: throw IOException("AAC encoder returned no input buffer.")
                            inputBuffer.clear()
                            if (remainingBytes == 0L) {
                                val endPresentationTimeUs =
                                    framesQueued * 1_000_000L / pcmInfo.sampleRate
                                encoder.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    endPresentationTimeUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputEnded = true
                            } else {
                                val capacity = inputBuffer.remaining()
                                val byteCount = min(capacity.toLong(), remainingBytes)
                                    .toInt()
                                    .let { it - it % bytesPerFrame }
                                if (byteCount == 0) {
                                    throw IOException("AAC encoder input buffer is too small.")
                                }
                                val pcmBytes = ByteArray(byteCount)
                                readFully(pcmInput, pcmBytes)
                                inputBuffer.put(pcmBytes)
                                val presentationTimeUs =
                                    framesQueued * 1_000_000L / pcmInfo.sampleRate
                                encoder.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    byteCount,
                                    presentationTimeUs,
                                    0,
                                )
                                framesQueued += byteCount / bytesPerFrame
                                remainingBytes -= byteCount
                            }
                        }
                    }

                    val outputIndex = encoder.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                    when {
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxerStarted) throw IOException("AAC encoder changed format after starting the muxer.")
                            muxerTrackIndex = muxerTarget.muxer.addTrack(encoder.outputFormat)
                            muxerTarget.muxer.start()
                            muxerStarted = true
                        }
                        outputIndex >= 0 -> {
                            if (bufferInfo.size > 0) {
                                if (!muxerStarted || muxerTrackIndex < 0) {
                                    throw IOException("AAC encoder produced samples before its output format.")
                                }
                                val outputBuffer = encoder.getOutputBuffer(outputIndex)
                                    ?: throw IOException("AAC encoder returned no output buffer.")
                                outputBuffer.position(bufferInfo.offset)
                                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                    muxerTarget.muxer.writeSampleData(
                                        muxerTrackIndex,
                                        outputBuffer,
                                        bufferInfo,
                                    )
                                }
                            }
                            outputEnded =
                                bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            encoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
                if (!muxerStarted) throw IOException("AAC encoder produced no output format.")
            }
            succeeded = true
        } finally {
            try {
                encoder.release()
            } finally {
                try {
                    if (muxerStarted && succeeded) muxerTarget.muxer.stop()
                } finally {
                    try {
                        muxerTarget.muxer.release()
                    } finally {
                        muxerTarget.descriptor?.close()
                    }
                }
            }
        }
    }

    private fun findAudioTrackFormat(uri: Uri): MediaFormat {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(appContext, uri, null)
            return extractor.getTrackFormat(findAudioTrackIndex(extractor))
        } finally {
            extractor.release()
        }
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
            if (mime?.startsWith("audio/") == true) return index
        }
        throw IOException("No audio track was found.")
    }

    private fun createDestination(track: MusicTrack, format: TrimOutputFormat): TrimDestination {
        val extension = when (format) {
            TrimOutputFormat.M4A_AAC -> "m4a"
            TrimOutputFormat.MP3 -> "mp3"
        }
        val mimeType = when (format) {
            TrimOutputFormat.M4A_AAC -> "audio/mp4"
            TrimOutputFormat.MP3 -> "audio/mpeg"
        }
        val safeTitle = track.title
            .replace(INVALID_FILE_NAME_CHARS, "_")
            .trim()
            .trim('.')
            .ifBlank { "audio" }
        val displayName = "${safeTitle}_trim_${UUID.randomUUID()}.$extension"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                put(
                    MediaStore.Audio.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MUSIC}/LocalMusicPlayer/Trims",
                )
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = appContext.contentResolver.insert(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                values,
            ) ?: throw IOException("Unable to create the trimmed audio file in MediaStore.")
            return TrimDestination(uri, file = null, isPendingMediaStoreItem = true)
        }

        val directory = appContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
            ?: File(appContext.filesDir, Environment.DIRECTORY_MUSIC)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Unable to create the app music output directory.")
        }
        val file = File(directory, displayName)
        return TrimDestination(Uri.fromFile(file), file, isPendingMediaStoreItem = false)
    }

    private fun openOutputStream(destination: TrimDestination): OutputStream =
        destination.file?.let(::FileOutputStream)
            ?: appContext.contentResolver.openOutputStream(destination.uri, "w")
            ?: throw IOException("Unable to open the trimmed audio output.")

    private fun createMuxer(destination: TrimDestination): MuxerTarget {
        if (destination.file != null) {
            return MuxerTarget(
                muxer = MediaMuxer(
                    destination.file.absolutePath,
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                ),
                descriptor = null,
            )
        }
        val descriptor = appContext.contentResolver.openFileDescriptor(destination.uri, "rw")
            ?: throw IOException("Unable to open the trimmed audio output descriptor.")
        return try {
            MuxerTarget(
                muxer = MediaMuxer(
                    descriptor.fileDescriptor,
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                ),
                descriptor = descriptor,
            )
        } catch (exception: IOException) {
            descriptor.close()
            throw exception
        } catch (exception: RuntimeException) {
            descriptor.close()
            throw exception
        }
    }

    private fun publishDestination(destination: TrimDestination) {
        if (!destination.isPendingMediaStoreItem) return
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.IS_PENDING, 0)
        }
        if (appContext.contentResolver.update(destination.uri, values, null, null) != 1) {
            throw IOException("Unable to publish the trimmed audio file.")
        }
    }

    private fun deleteDestination(destination: TrimDestination) {
        if (destination.file != null) {
            if (destination.file.exists() && !destination.file.delete()) {
                Log.e(TAG, "Unable to remove incomplete trim file: ${destination.file}")
            }
        } else if (appContext.contentResolver.delete(destination.uri, null, null) == 0) {
            Log.e(TAG, "Unable to remove incomplete MediaStore trim: ${destination.uri}")
        }
    }

    private fun bytesPerSample(pcmEncoding: Int): Int =
        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            else -> throw IOException("Unsupported decoded PCM encoding: $pcmEncoding")
        }

    private fun readPcmSample(buffer: ByteBuffer, offset: Int, pcmEncoding: Int): Double =
        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_8BIT ->
                ((buffer.get(offset).toInt() and 0xff) - 128) / 128.0
            AudioFormat.ENCODING_PCM_16BIT ->
                buffer.getShort(offset).toDouble() / Short.MAX_VALUE
            AudioFormat.ENCODING_PCM_FLOAT ->
                buffer.getFloat(offset).toDouble()
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                var value = (buffer.get(offset).toInt() and 0xff) or
                    ((buffer.get(offset + 1).toInt() and 0xff) shl 8) or
                    ((buffer.get(offset + 2).toInt() and 0xff) shl 16)
                if (value and 0x800000 != 0) value = value or -0x1000000
                value.toDouble() / 8_388_608.0
            }
            AudioFormat.ENCODING_PCM_32BIT ->
                buffer.getInt(offset).toDouble() / Int.MAX_VALUE
            else -> throw IOException("Unsupported decoded PCM encoding: $pcmEncoding")
        }

    private fun readFully(input: InputStream, target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read < 0) throw IOException("Temporary PCM file ended unexpectedly.")
            offset += read
        }
    }

    private data class TrimDestination(
        val uri: Uri,
        val file: File?,
        val isPendingMediaStoreItem: Boolean,
    )

    private data class MuxerTarget(
        val muxer: MediaMuxer,
        val descriptor: android.os.ParcelFileDescriptor?,
    )

    private data class ActualRange(val startUs: Long, val endUs: Long)

    private data class PcmInfo(
        val sampleRate: Int,
        val channelCount: Int,
        val frameCount: Long,
        val actualStartUs: Long,
        val actualEndUs: Long,
    )

    private data class PcmBlock(
        val frameCount: Long,
        val firstFrameTimeUs: Long,
        val endFrameTimeUs: Long,
    )

    private companion object {
        const val TAG = "AudioTrimmer"
        const val CODEC_TIMEOUT_US = 10_000L
        const val MAX_COMPRESSED_SAMPLE_BYTES = 2 * 1024 * 1024
        const val PCM_16_BIT_BYTES = 2
        const val ENCODER_INPUT_BUFFER_BYTES = 16 * 1024
        const val MPEG1_SAMPLE_RATE_MIN = 32_000
        const val MPEG1_LAYER3_SAMPLES_PER_FRAME = 1_152L
        const val MPEG2_LAYER3_SAMPLES_PER_FRAME = 576L
        val INVALID_FILE_NAME_CHARS = Regex("""[\p{Cntrl}\\/:*?"<>|]""")
    }
}
