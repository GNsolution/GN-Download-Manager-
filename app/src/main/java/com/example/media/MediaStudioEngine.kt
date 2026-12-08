package com.example.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.OpenableColumns
import com.example.download.StorageExporter
import com.example.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

data class MediaTrackInfo(
    val index: Int,
    val kind: String,
    val mimeType: String,
    val width: Int? = null,
    val height: Int? = null,
    val frameRate: Int? = null,
    val sampleRate: Int? = null,
    val channelCount: Int? = null,
    val bitrateBps: Int? = null,
    val durationMs: Long = 0L
)

data class MediaInspectionResult(
    val displayName: String,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val tracks: List<MediaTrackInfo>
)

data class MediaOperationOutcome(
    val outputUri: Uri,
    val outputFileName: String,
    val summary: String
)

interface MediaProcessor {
    suspend fun inspectUri(uri: Uri): MediaInspectionResult
    suspend fun extractAudio(
        inputUri: Uri,
        outputBaseName: String,
        onProgress: (Float) -> Unit
    ): MediaOperationOutcome

    suspend fun muxVideoAndAudio(
        videoUri: Uri,
        audioUri: Uri,
        outputBaseName: String,
        onProgress: (Float) -> Unit
    ): MediaOperationOutcome
}

class AndroidMediaStudioEngine(
    private val context: Context,
    private val storageExporter: StorageExporter
) : MediaProcessor {

    override suspend fun inspectUri(uri: Uri): MediaInspectionResult = withContext(Dispatchers.IO) {
        val (name, size) = queryDisplayNameAndSize(uri)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val tracks = mutableListOf<MediaTrackInfo>()
            var maxDurationUs = 0L

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: "unknown"
                val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    fmt.getLong(MediaFormat.KEY_DURATION)
                } else 0L
                if (durationUs > maxDurationUs) maxDurationUs = durationUs

                val kind = when {
                    mime.startsWith("video/") -> "VIDEO"
                    mime.startsWith("audio/") -> "AUDIO"
                    else -> "DATA"
                }

                tracks += MediaTrackInfo(
                    index = i,
                    kind = kind,
                    mimeType = mime,
                    width = fmt.intOrNull(MediaFormat.KEY_WIDTH),
                    height = fmt.intOrNull(MediaFormat.KEY_HEIGHT),
                    frameRate = fmt.intOrNull(MediaFormat.KEY_FRAME_RATE),
                    sampleRate = fmt.intOrNull(MediaFormat.KEY_SAMPLE_RATE),
                    channelCount = fmt.intOrNull(MediaFormat.KEY_CHANNEL_COUNT),
                    bitrateBps = fmt.intOrNull(MediaFormat.KEY_BIT_RATE),
                    durationMs = durationUs / 1000L
                )
            }

            MediaInspectionResult(
                displayName = name,
                fileSizeBytes = size,
                durationMs = maxDurationUs / 1000L,
                tracks = tracks
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    override suspend fun extractAudio(
        inputUri: Uri,
        outputBaseName: String,
        onProgress: (Float) -> Unit
    ): MediaOperationOutcome = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        val tempFile = File(storageExporter.mediaStudioDir(), "tmp_audio_${System.currentTimeMillis()}.m4a")
        var muxer: MediaMuxer? = null

        try {
            extractor.setDataSource(context, inputUri, null)
            val audioTrackIndex = (0 until extractor.trackCount).firstOrNull { idx ->
                extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException("No audio track found in selected file.")

            val audioFormat = extractor.getTrackFormat(audioTrackIndex)
            val audioMime = audioFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            val durationUs = audioFormat.longOrZero(MediaFormat.KEY_DURATION)
            extractor.selectTrack(audioTrackIndex)

            if (audioMime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val outTrack = muxer.addTrack(audioFormat)
                muxer.start()

                val bufferSize = audioFormat.intOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: (256 * 1024)
                val buffer = ByteBuffer.allocate(bufferSize)
                val info = MediaCodec.BufferInfo()

                while (true) {
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                    info.flags = mapSampleFlags(extractor.sampleFlags)
                    muxer.writeSampleData(outTrack, buffer, info)
                    if (durationUs > 0L) {
                        onProgress((info.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 0.99f))
                    }
                    extractor.advance()
                }
            } else {
                // Transcode non-AAC audio (e.g. Opus/Vorbis) to AAC via MediaCodec
                transcodeAudioToAac(extractor, audioFormat, tempFile, durationUs, onProgress)
            }

            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            muxer = null

            val cleanName = "${FormatUtils.sanitizeFileName(outputBaseName.substringBeforeLast('.'))}_audio.m4a"
            val exported = storageExporter.exportStudioOutput(tempFile, cleanName, "audio/mp4")
            onProgress(1f)
            MediaOperationOutcome(
                outputUri = exported,
                outputFileName = cleanName,
                summary = "Extracted audio stream ($audioMime) to $cleanName"
            )
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            if (tempFile.exists()) tempFile.delete()
        }
    }

    override suspend fun muxVideoAndAudio(
        videoUri: Uri,
        audioUri: Uri,
        outputBaseName: String,
        onProgress: (Float) -> Unit
    ): MediaOperationOutcome = withContext(Dispatchers.IO) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        val tempFile = File(storageExporter.mediaStudioDir(), "tmp_mux_${System.currentTimeMillis()}.mp4")
        var muxer: MediaMuxer? = null

        try {
            videoExtractor.setDataSource(context, videoUri, null)
            audioExtractor.setDataSource(context, audioUri, null)

            val videoTrackIdx = (0 until videoExtractor.trackCount).firstOrNull { idx ->
                videoExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IllegalStateException("Primary input contains no video track.")

            val audioTrackIdx = (0 until audioExtractor.trackCount).firstOrNull { idx ->
                audioExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException("Secondary input contains no audio track.")

            val videoFormat = videoExtractor.getTrackFormat(videoTrackIdx)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIdx)
            videoExtractor.selectTrack(videoTrackIdx)
            audioExtractor.selectTrack(audioTrackIdx)

            val maxDurationUs = maxOf(
                videoFormat.longOrZero(MediaFormat.KEY_DURATION),
                audioFormat.longOrZero(MediaFormat.KEY_DURATION),
                1L
            )

            val videoMime = videoFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            val audioMime = audioFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            val useWebm = (videoMime.contains("vp8", true) || videoMime.contains("vp9", true)) &&
                (audioMime.contains("vorbis", true) || audioMime.contains("opus", true))
            val muxFormat = if (useWebm) {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            } else {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }

            muxer = MediaMuxer(tempFile.absolutePath, muxFormat)
            val outVideoTrack = muxer.addTrack(videoFormat)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()

            val videoBuf = ByteBuffer.allocate(videoFormat.intOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: (1024 * 1024))
            val audioBuf = ByteBuffer.allocate(audioFormat.intOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: (256 * 1024))
            val info = MediaCodec.BufferInfo()

            var videoDone = false
            var audioDone = false

            while (!videoDone || !audioDone) {
                val videoPts = if (!videoDone) videoExtractor.sampleTime else Long.MAX_VALUE
                val audioPts = if (!audioDone) audioExtractor.sampleTime else Long.MAX_VALUE

                if (!videoDone && (audioDone || videoPts <= audioPts)) {
                    val size = videoExtractor.readSampleData(videoBuf, 0)
                    if (size < 0) {
                        videoDone = true
                    } else {
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = videoPts.coerceAtLeast(0L)
                        info.flags = mapSampleFlags(videoExtractor.sampleFlags)
                        muxer.writeSampleData(outVideoTrack, videoBuf, info)
                        onProgress((info.presentationTimeUs.toFloat() / maxDurationUs.toFloat()).coerceIn(0f, 0.99f))
                        videoExtractor.advance()
                    }
                } else if (!audioDone) {
                    val size = audioExtractor.readSampleData(audioBuf, 0)
                    if (size < 0) {
                        audioDone = true
                    } else {
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = audioPts.coerceAtLeast(0L)
                        info.flags = mapSampleFlags(audioExtractor.sampleFlags)
                        muxer.writeSampleData(outAudioTrack, audioBuf, info)
                        onProgress((info.presentationTimeUs.toFloat() / maxDurationUs.toFloat()).coerceIn(0f, 0.99f))
                        audioExtractor.advance()
                    }
                }
            }

            runCatching { muxer.stop() }
            runCatching { muxer.release() }
            muxer = null

            val outExt = if (useWebm) "webm" else "mp4"
            val cleanName = "${FormatUtils.sanitizeFileName(outputBaseName.substringBeforeLast('.'))}_muxed.$outExt"
            val outMime = if (useWebm) "video/webm" else "video/mp4"
            val exported = storageExporter.exportStudioOutput(tempFile, cleanName, outMime)
            onProgress(1f)
            MediaOperationOutcome(
                outputUri = exported,
                outputFileName = cleanName,
                summary = "Muxed video + audio container to $cleanName"
            )
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private fun transcodeAudioToAac(
        extractor: MediaExtractor,
        inputFormat: MediaFormat,
        tempFile: File,
        durationUs: Long,
        onProgress: (Float) -> Unit
    ) {
        val inputMime = inputFormat.getString(MediaFormat.KEY_MIME)
            ?: throw IllegalStateException("Unknown audio MIME type")
        val sampleRate = inputFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 44100
        val channelCount = inputFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 2

        val decoder = MediaCodec.createDecoderByType(inputMime)
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val outFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }

        decoder.configure(inputFormat, null, null, 0)
        encoder.configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        decoder.start()
        encoder.start()

        val muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxTrack = -1
        var muxerStarted = false

        try {
            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawDecoderEos = false
            var sawEncoderEos = false

            while (!sawEncoderEos) {
                if (!sawInputEos) {
                    val inIdx = decoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!sawDecoderEos) {
                    val decOutIdx = decoder.dequeueOutputBuffer(decInfo, 10_000)
                    if (decOutIdx >= 0) {
                        val pcmBuf = decoder.getOutputBuffer(decOutIdx)
                        val encInIdx = encoder.dequeueInputBuffer(10_000)
                        if (encInIdx >= 0) {
                            val encInBuf = encoder.getInputBuffer(encInIdx)!!
                            if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                encoder.queueInputBuffer(encInIdx, 0, 0, decInfo.presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawDecoderEos = true
                            } else if (pcmBuf != null && decInfo.size > 0) {
                                pcmBuf.position(decInfo.offset)
                                pcmBuf.limit(decInfo.offset + decInfo.size)
                                val copyBytes = minOf(encInBuf.remaining(), decInfo.size)
                                val slice = pcmBuf.slice().apply { limit(copyBytes) }
                                encInBuf.put(slice)
                                encoder.queueInputBuffer(encInIdx, 0, copyBytes, decInfo.presentationTimeUs, 0)
                            } else {
                                encoder.queueInputBuffer(encInIdx, 0, 0, decInfo.presentationTimeUs, 0)
                            }
                        }
                        decoder.releaseOutputBuffer(decOutIdx, false)
                    }
                }

                val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 10_000)
                when {
                    encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            muxTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    encOutIdx >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(encOutIdx)
                        if (outBuf != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0 && muxerStarted) {
                            outBuf.position(encInfo.offset)
                            outBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxTrack, outBuf, encInfo)
                            if (durationUs > 0L) {
                                onProgress((encInfo.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 0.99f))
                            }
                        }
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawEncoderEos = true
                        }
                        encoder.releaseOutputBuffer(encOutIdx, false)
                    }
                }
            }
        } finally {
            runCatching { decoder.stop(); decoder.release() }
            runCatching { encoder.stop(); encoder.release() }
            runCatching { if (muxerStarted) muxer.stop(); muxer.release() }
        }
    }

    suspend fun remuxFilesToMp4(
        videoFile: File,
        audioFile: File? = null,
        outputFile: File,
        onProgress: (Float) -> Unit = {}
    ): Unit = withContext(Dispatchers.IO) {
        if (audioFile != null && audioFile.exists() && audioFile.length() > 0L) {
            muxSplitLocalFiles(videoFile, audioFile, outputFile, onProgress)
            return@withContext
        }

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(videoFile.absolutePath)
            var videoTrackSrc = -1
            var audioTrackSrc = -1
            var maxDurationUs = 1L

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                val dur = fmt.longOrZero(MediaFormat.KEY_DURATION)
                if (dur > maxDurationUs) maxDurationUs = dur
                if (videoTrackSrc == -1 && mime.startsWith("video/")) {
                    videoTrackSrc = i
                } else if (audioTrackSrc == -1 && mime.startsWith("audio/")) {
                    audioTrackSrc = i
                }
            }

            if (videoTrackSrc == -1 && audioTrackSrc != -1) {
                extractor.release()
                extractAudioToFile(videoFile, outputFile, onProgress)
                return@withContext
            }
            if (videoTrackSrc == -1) {
                throw IllegalStateException("No playable video track found in downloaded segments.")
            }

            val videoFmt = extractor.getTrackFormat(videoTrackSrc)
            val audioFmt = if (audioTrackSrc != -1) extractor.getTrackFormat(audioTrackSrc) else null
            val videoMime = videoFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            val audioMime = audioFmt?.getString(MediaFormat.KEY_MIME).orEmpty()
            val useWebm = (videoMime.contains("vp8", true) || videoMime.contains("vp9", true)) &&
                (audioFmt == null || audioMime.contains("vorbis", true) || audioMime.contains("opus", true))

            muxer = MediaMuxer(
                outputFile.absolutePath,
                if (useWebm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            extractor.selectTrack(videoTrackSrc)
            val outVideoIdx = muxer.addTrack(videoFmt)
            var outAudioIdx = -1
            if (audioTrackSrc != -1 && audioFmt != null) {
                extractor.selectTrack(audioTrackSrc)
                outAudioIdx = muxer.addTrack(audioFmt)
            }
            muxer.start()

            val bufSize = maxOf(
                videoFmt.intOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: (1024 * 1024),
                512 * 1024
            )
            val buffer = ByteBuffer.allocate(bufSize)
            val info = MediaCodec.BufferInfo()
            var lastVideoPts = -1L
            var lastAudioPts = -1L

            while (true) {
                val trackIdx = extractor.sampleTrackIndex
                if (trackIdx < 0) break
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break

                var pts = extractor.sampleTime.coerceAtLeast(0L)
                val outIdx = when (trackIdx) {
                    videoTrackSrc -> {
                        if (pts <= lastVideoPts) pts = lastVideoPts + 1L
                        lastVideoPts = pts
                        outVideoIdx
                    }
                    audioTrackSrc -> {
                        if (pts <= lastAudioPts) pts = lastAudioPts + 1L
                        lastAudioPts = pts
                        outAudioIdx
                    }
                    else -> -1
                }

                if (outIdx >= 0) {
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = pts
                    info.flags = mapSampleFlags(extractor.sampleFlags)
                    muxer.writeSampleData(outIdx, buffer, info)
                    if (maxDurationUs > 1L) {
                        onProgress((pts.toFloat() / maxDurationUs.toFloat()).coerceIn(0f, 0.99f))
                    }
                }
                extractor.advance()
            }

            runCatching { muxer.stop() }
            runCatching { muxer.release() }
            muxer = null
            onProgress(1f)
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    suspend fun extractAudioToFile(
        inputFile: File,
        outputFile: File,
        onProgress: (Float) -> Unit = {}
    ): Unit = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(inputFile.absolutePath)
            val audioTrackIdx = (0 until extractor.trackCount).firstOrNull { idx ->
                extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException("No audio track found in media file.")

            val audioFmt = extractor.getTrackFormat(audioTrackIdx)
            val audioMime = audioFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            val durationUs = audioFmt.longOrZero(MediaFormat.KEY_DURATION)
            extractor.selectTrack(audioTrackIdx)

            if (audioMime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val outTrack = muxer.addTrack(audioFmt)
                muxer.start()
                val buf = ByteBuffer.allocate(audioFmt.intOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: (256 * 1024))
                val info = MediaCodec.BufferInfo()
                var lastPts = -1L
                while (true) {
                    val sampleSize = extractor.readSampleData(buf, 0)
                    if (sampleSize < 0) break
                    var pts = extractor.sampleTime.coerceAtLeast(0L)
                    if (pts <= lastPts) pts = lastPts + 1L
                    lastPts = pts
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = pts
                    info.flags = mapSampleFlags(extractor.sampleFlags)
                    muxer.writeSampleData(outTrack, buf, info)
                    if (durationUs > 0L) {
                        onProgress((pts.toFloat() / durationUs.toFloat()).coerceIn(0f, 0.99f))
                    }
                    extractor.advance()
                }
                runCatching { muxer.stop() }
                runCatching { muxer.release() }
                muxer = null
            } else {
                transcodeAudioToAac(extractor, audioFmt, outputFile, durationUs, onProgress)
            }
            onProgress(1f)
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun muxSplitLocalFiles(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        onProgress: (Float) -> Unit
    ) {
        val videoExtractor = MediaExtractor()
        var audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var transcodedAudioFile: File? = null
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoTrackIdx = (0 until videoExtractor.trackCount).firstOrNull { idx ->
                videoExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IllegalStateException("Video stream contains no video track.")

            var audioTrackIdx = (0 until audioExtractor.trackCount).firstOrNull { idx ->
                audioExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException("Audio stream contains no audio track.")

            val videoFmt = videoExtractor.getTrackFormat(videoTrackIdx)
            var audioFmt = audioExtractor.getTrackFormat(audioTrackIdx)
            videoExtractor.selectTrack(videoTrackIdx)
            audioExtractor.selectTrack(audioTrackIdx)

            val videoMime = videoFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            var audioMime = audioFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            val isVpVideo = videoMime.contains("vp8", true) || videoMime.contains("vp9", true)
            val isWebmAudio = audioMime.contains("vorbis", true) || audioMime.contains("opus", true)
            val useWebm = isVpVideo && isWebmAudio

            if (!useWebm && !audioMime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, true) && !audioMime.contains("mp4a", true)) {
                val aacTmp = File(storageExporter.mediaStudioDir(), "tmp_aac_mux_${System.currentTimeMillis()}.m4a")
                transcodedAudioFile = aacTmp
                val durUs = audioFmt.longOrZero(MediaFormat.KEY_DURATION)
                transcodeAudioToAac(audioExtractor, audioFmt, aacTmp, durUs) { p ->
                    onProgress((p * 0.35f).coerceIn(0f, 0.35f))
                }
                runCatching { audioExtractor.release() }
                audioExtractor = MediaExtractor().apply { setDataSource(aacTmp.absolutePath) }
                audioTrackIdx = (0 until audioExtractor.trackCount).firstOrNull { idx ->
                    audioExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: throw IllegalStateException("Transcoded audio stream contains no audio track.")
                audioFmt = audioExtractor.getTrackFormat(audioTrackIdx)
                audioMime = audioFmt.getString(MediaFormat.KEY_MIME).orEmpty()
                audioExtractor.selectTrack(audioTrackIdx)
            }

            val maxDurationUs = maxOf(
                videoFmt.longOrZero(MediaFormat.KEY_DURATION),
                audioFmt.longOrZero(MediaFormat.KEY_DURATION),
                1L
            )
            val muxFormat = if (useWebm) {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            } else {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }

            muxer = MediaMuxer(outputFile.absolutePath, muxFormat)
            val outVideoTrack = muxer.addTrack(videoFmt)
            val outAudioTrack = muxer.addTrack(audioFmt)
            muxer.start()

            val videoBuf = ByteBuffer.allocate(videoFmt.intOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: (1024 * 1024))
            val audioBuf = ByteBuffer.allocate(audioFmt.intOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: (256 * 1024))
            val info = MediaCodec.BufferInfo()

            var videoDone = false
            var audioDone = false
            var lastVideoPts = -1L
            var lastAudioPts = -1L

            while (!videoDone || !audioDone) {
                val videoPtsRaw = if (!videoDone) videoExtractor.sampleTime else Long.MAX_VALUE
                val audioPtsRaw = if (!audioDone) audioExtractor.sampleTime else Long.MAX_VALUE

                if (!videoDone && (audioDone || videoPtsRaw <= audioPtsRaw)) {
                    val size = videoExtractor.readSampleData(videoBuf, 0)
                    if (size < 0) {
                        videoDone = true
                    } else {
                        var pts = videoPtsRaw.coerceAtLeast(0L)
                        if (pts <= lastVideoPts) pts = lastVideoPts + 1L
                        lastVideoPts = pts
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = pts
                        info.flags = mapSampleFlags(videoExtractor.sampleFlags)
                        muxer.writeSampleData(outVideoTrack, videoBuf, info)
                        onProgress((pts.toFloat() / maxDurationUs.toFloat()).coerceIn(0f, 0.99f))
                        videoExtractor.advance()
                    }
                } else if (!audioDone) {
                    val size = audioExtractor.readSampleData(audioBuf, 0)
                    if (size < 0) {
                        audioDone = true
                    } else {
                        var pts = audioPtsRaw.coerceAtLeast(0L)
                        if (pts <= lastAudioPts) pts = lastAudioPts + 1L
                        lastAudioPts = pts
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = pts
                        info.flags = mapSampleFlags(audioExtractor.sampleFlags)
                        muxer.writeSampleData(outAudioTrack, audioBuf, info)
                        onProgress((pts.toFloat() / maxDurationUs.toFloat()).coerceIn(0f, 0.99f))
                        audioExtractor.advance()
                    }
                }
            }

            runCatching { muxer.stop() }
            runCatching { muxer.release() }
            muxer = null
            onProgress(1f)
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
            transcodedAudioFile?.takeIf { it.exists() }?.delete()
        }
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment ?: "media_file"
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun mapSampleFlags(extractorFlags: Int): Int {
        var flags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        return flags
    }

    private fun MediaFormat.intOrNull(key: String): Int? =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

    private fun MediaFormat.longOrZero(key: String): Long =
        if (containsKey(key)) runCatching { getLong(key) }.getOrDefault(0L) else 0L
}
