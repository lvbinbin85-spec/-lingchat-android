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
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.max

/**
 * On-device speech recognition. Audio is decoded and recognized locally.
 * The model is downloaded once on first use; audio is never sent to a server.
 */
data class OfflineAsrDownloadStatus(
    val isDownloading: Boolean = false,
    val progress: Int = 0,
    val isReady: Boolean = false,
    val error: String? = null
)

object OfflineAsrDownloadManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableStatus = MutableStateFlow(OfflineAsrDownloadStatus())
    val status: StateFlow<OfflineAsrDownloadStatus> = mutableStatus.asStateFlow()

    @Synchronized
    fun start(context: Context) {
        val appContext = context.applicationContext
        if (OfflineAsr.isModelReady(appContext)) {
            mutableStatus.value = OfflineAsrDownloadStatus(progress = 100, isReady = true)
            return
        }
        if (mutableStatus.value.isDownloading) return
        mutableStatus.value = OfflineAsrDownloadStatus(
            isDownloading = true,
            progress = OfflineAsr.currentDownloadProgress(appContext)
        )
        scope.launch {
            try {
                OfflineAsr.downloadModel(appContext) { percent ->
                    mutableStatus.value = OfflineAsrDownloadStatus(isDownloading = true, progress = percent)
                }
                mutableStatus.value = OfflineAsrDownloadStatus(progress = 100, isReady = true)
            } catch (error: Exception) {
                mutableStatus.value = OfflineAsrDownloadStatus(
                    progress = OfflineAsr.currentDownloadProgress(appContext),
                    error = error.message ?: "离线语音模型下载失败"
                )
            }
        }
    }

    fun refresh(context: Context) {
        val appContext = context.applicationContext
        if (OfflineAsr.isModelReady(appContext)) {
            mutableStatus.value = OfflineAsrDownloadStatus(progress = 100, isReady = true)
        } else if (!mutableStatus.value.isDownloading) {
            mutableStatus.value = OfflineAsrDownloadStatus(progress = OfflineAsr.currentDownloadProgress(appContext))
        }
    }
}

object OfflineAsr {
    private const val MODEL_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-paraformer-zh-2023-03-28/resolve/main/model.int8.onnx?download=true"
    private const val TOKENS_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-paraformer-zh-2023-03-28/resolve/main/tokens.txt?download=true"
    private const val MODEL_SHA256 =
        "9ada9127ca5b82320385ac12340eb8b05dee64fd45cf8cf593ec693826ec2fd7"
    private const val MODEL_MIN_BYTES = 200_000_000L
    private const val MODEL_PROGRESS_BYTES = 223_000_000L

    private fun modelDir(context: Context) = File(context.filesDir, "speech/paraformer")

    fun isModelReady(context: Context): Boolean {
        val dir = modelDir(context)
        val model = File(dir, "model.int8.onnx")
        val tokens = File(dir, "tokens.txt")
        return model.isFile && model.length() >= MODEL_MIN_BYTES &&
            tokens.isFile && tokens.length() > 50_000L
    }

    fun currentDownloadProgress(context: Context): Int {
        val dir = modelDir(context)
        val model = File(dir, "model.int8.onnx")
        val modelPart = File(dir, "model.int8.onnx.part")
        val modelTemp = File(dir, "model.int8.onnx.part.tmp")
        val tokens = File(dir, "tokens.txt")
        val tokensPart = File(dir, "tokens.txt.part")
        val tokensTemp = File(dir, "tokens.txt.part.tmp")
        if (model.isFile && model.length() >= MODEL_MIN_BYTES &&
            tokens.isFile && tokens.length() > 50_000L) return 100
        val modelBytes = when {
            modelPart.isFile -> modelPart.length()
            modelTemp.isFile -> modelTemp.length()
            else -> 0L
        }.coerceAtMost(MODEL_PROGRESS_BYTES)
        if (modelBytes < MODEL_MIN_BYTES) {
            return (modelBytes * 99L / MODEL_PROGRESS_BYTES).toInt().coerceIn(0, 98)
        }
        val tokenBytes = when {
            tokens.isFile -> tokens.length()
            tokensPart.isFile -> tokensPart.length()
            tokensTemp.isFile -> tokensTemp.length()
            else -> 0L
        }
        return (99 + (tokenBytes.coerceAtMost(60_000L) * 1L / 60_000L)).toInt().coerceIn(99, 99)
    }

    fun downloadModel(context: Context, onProgress: (Int) -> Unit = {}) {
        val dir = modelDir(context)
        if (!dir.exists() && !dir.mkdirs()) error("无法创建语音模型目录")
        val model = File(dir, "model.int8.onnx")
        val tokens = File(dir, "tokens.txt")
        if (!model.isFile || model.length() < MODEL_MIN_BYTES ||
            sha256(model) != MODEL_SHA256) {
            model.delete()
            downloadFile(MODEL_URL, File(dir, "model.int8.onnx.part"), MODEL_MIN_BYTES) { done ->
                onProgress((done * 99L / MODEL_PROGRESS_BYTES).toInt().coerceIn(0, 99))
            }.also { part ->
                if (part.length() < MODEL_MIN_BYTES || sha256(part) != MODEL_SHA256) {
                    part.delete()
                    error("语音模型校验失败，请重新下载")
                }
                if (!part.renameTo(model)) error("无法保存语音模型")
            }
        }
        if (!tokens.isFile || tokens.length() <= 50_000L) {
            tokens.delete()
            downloadFile(TOKENS_URL, File(dir, "tokens.txt.part"), 50_000L) { done ->
                onProgress(99)
            }.also { part ->
                if (part.length() <= 50_000L) {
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
        minimumBytes: Long,
        onBytes: (Long) -> Unit
    ): File {
        val temp = File(target.parentFile, target.name + ".tmp")
        var existingBytes = temp.takeIf { it.isFile }?.length() ?: 0L
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 90_000
            setRequestProperty("User-Agent", "XiaXiaoJi-Android/0.8.5")
            if (existingBytes > 0L) setRequestProperty("Range", "bytes=$existingBytes-")
        }
        try {
            val code = connection.responseCode
            val append = existingBytes > 0L && code == HttpURLConnection.HTTP_PARTIAL
            if (existingBytes > 0L && code == HttpURLConnection.HTTP_OK) {
                // The host ignored Range; restart cleanly instead of corrupting the file.
                temp.delete()
                existingBytes = 0L
            } else if (existingBytes > 0L && code == 416 && existingBytes >= minimumBytes) {
                return temp
            }
            if (code !in 200..299 && code != 416) error("语音模型下载失败（HTTP $code）")
            if (code == 416) error("下载断点已失效，请重新尝试")
            var total = existingBytes
            connection.inputStream.use { input ->
                java.io.FileOutputStream(temp, append).buffered().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        total += count
                        if (total > 500L * 1024 * 1024) error("下载文件大小异常")
                        onBytes(total)
                    }
                }
            }
            if (total < minimumBytes) {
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
                paraformer = OfflineParaformerModelConfig(
                    model = File(dir, "model.int8.onnx").absolutePath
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
