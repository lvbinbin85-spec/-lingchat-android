package com.lingchat.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.max

/**
 * On-device speech recognition. Audio is decoded and recognized locally.
 * The model is downloaded once on first use; audio is never sent to a server.
 */
object OfflineAsr {
    private const val MODEL_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx?download=true"
    private const val TOKENS_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/tokens.txt?download=true"
    private const val MODEL_SHA256 =
        "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"
    private const val MODEL_BYTES = 239233841L
    private const val TOKENS_SHA256 =
        "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"

    private fun modelDir(context: Context) = File(context.filesDir, "speech/sensevoice")

    fun isModelReady(context: Context): Boolean {
        val dir = modelDir(context)
        val model = File(dir, "model.int8.onnx")
        val tokens = File(dir, "tokens.txt")
        return model.isFile && model.length() == MODEL_BYTES &&
            tokens.isFile && tokens.length() > 200_000L
    }

    fun downloadModel(context: Context, onProgress: (Int) -> Unit = {}) {
        val dir = modelDir(context)
        if (!dir.exists() && !dir.mkdirs()) error("无法创建语音模型目录")
        val model = File(dir, "model.int8.onnx")
        val tokens = File(dir, "tokens.txt")
        if (!model.isFile || model.length() != MODEL_BYTES ||
            sha256(model) != MODEL_SHA256) {
            model.delete()
            downloadFile(MODEL_URL, File(dir, "model.int8.onnx.part"), MODEL_BYTES) { done ->
                onProgress((done * 99L / MODEL_BYTES).toInt().coerceIn(0, 99))
            }.also { part ->
                if (part.length() != MODEL_BYTES || sha256(part) != MODEL_SHA256) {
                    part.delete()
                    error("语音模型校验失败，请重新下载")
                }
                if (!part.renameTo(model)) error("无法保存语音模型")
            }
        }
        if (!tokens.isFile || tokens.length() <= 200_000L ||
            sha256(tokens) != TOKENS_SHA256) {
            tokens.delete()
            downloadFile(TOKENS_URL, File(dir, "tokens.txt.part"), 315_894L) { done ->
                onProgress(99)
            }.also { part ->
                if (sha256(part) != TOKENS_SHA256) {
                    part.delete()
                    error("语音词表校验失败，请重新下载")
                }
                if (!part.renameTo(tokens)) error("无法保存语音词表")
            }
        }
        onProgress(100)
    }

    private fun downloadFile(
        address: String,
        target: File,
        expectedBytes: Long,
        onBytes: (Long) -> Unit
    ): File {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 90_000
            setRequestProperty("User-Agent", "XiaXiaoJi-Android/0.7")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("语音模型下载失败（HTTP $code）")
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.delete()
            var total = 0L
            connection.inputStream.use { input ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        total += count
                        if (total > expectedBytes + 1024 * 1024) error("下载文件大小异常")
                        onBytes(total)
                    }
                }
            }
            if (total < expectedBytes - 4096L) {
                temp.delete()
                error("语音模型没有下载完整，请检查网络后重试")
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            return target
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun transcribe(context: Context, audioFile: File): String {
        check(isModelReady(context)) { "离线语音模型尚未下载" }
        val (samples, sampleRate) = decodeAudio(audioFile)
        check(samples.isNotEmpty()) { "没有读取到有效语音，请重新录制或播放" }
        val dir = modelDir(context)
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = File(dir, "model.int8.onnx").absolutePath,
                    language = "zh",
                    useInverseTextNormalization = true
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = 2,
                debug = false,
                provider = "cpu"
            )
        )
        val recognizer = OfflineRecognizer(config = config)
        try {
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(samples, sampleRate)
                recognizer.decode(stream)
                return recognizer.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
        } finally {
            recognizer.release()
        }
    }

    private fun decodeAudio(file: File): Pair<FloatArray, Int> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var track = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    track = i
                    inputFormat = format
                    break
                }
            }
            check(track >= 0 && inputFormat != null) { "语音文件格式不受支持" }
            extractor.selectTrack(track)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            var outputRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var outputChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var inputDone = false
            var outputDone = false
            val mono = ArrayList<Float>(outputRate * 20)
            val info = MediaCodec.BufferInfo()

            while (!outputDone) {
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)!!
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outputIndex = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val format = codec.outputFormat
                        outputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        outputChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        val buffer = codec.getOutputBuffer(outputIndex)
                        if (buffer != null && info.size > 0) {
                            buffer.order(ByteOrder.LITTLE_ENDIAN)
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val bytesPerSample = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                            val frameBytes = bytesPerSample * max(1, outputChannels)
                            while (buffer.remaining() >= frameBytes) {
                                var sum = 0f
                                repeat(max(1, outputChannels)) {
                                    sum += if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                        buffer.float
                                    } else {
                                        buffer.short / 32768.0f
                                    }
                                }
                                mono.add(sum / max(1, outputChannels))
                            }
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            check(mono.isNotEmpty()) { "语音解码失败" }
            val source = FloatArray(mono.size) { mono[it] }
            if (outputRate == 16_000) return source to 16_000
            val targetCount = ceil(source.size * 16_000.0 / outputRate).toInt()
            val resampled = FloatArray(targetCount)
            for (i in resampled.indices) {
                val position = i * outputRate.toDouble() / 16_000.0
                val left = position.toInt().coerceIn(0, source.lastIndex)
                val right = (left + 1).coerceAtMost(source.lastIndex)
                val fraction = (position - left).toFloat()
                resampled[i] = source[left] * (1f - fraction) + source[right] * fraction
            }
            return resampled to 16_000
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }
}
