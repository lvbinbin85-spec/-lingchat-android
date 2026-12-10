package com.lingchat.app

import android.app.Activity
import android.app.ActivityOptions
import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.io.IOException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object AppUpdatePolicy {
    private const val FIRST_PARTY_MANIFEST_URL =
        "https://xiaxiaoji-api-difc.onrender.com/v1/app/update-manifest"
    private const val CDN_MANIFEST_URL =
        "https://cdn.jsdelivr.net/gh/lvbinbin85-spec/-lingchat-android@update-feed/xiaxiaoji-update.json"
    private const val CDN_MIRROR_MANIFEST_URL =
        "https://fastly.jsdelivr.net/gh/lvbinbin85-spec/-lingchat-android@update-feed/xiaxiaoji-update.json"
    private const val GITHUB_RAW_MANIFEST_URL =
        "https://raw.githubusercontent.com/lvbinbin85-spec/-lingchat-android/feature/one-to-one-only/xiaxiaoji-update.json"
    private const val GITHUB_RELEASE_MANIFEST_URL =
        "https://github.com/lvbinbin85-spec/-lingchat-android/releases/latest/download/xiaxiaoji-update.json"

    // GitHub's edge/network path can fail HTTP/2 SETTINGS negotiation on some devices.
    // Pin update traffic to HTTP/1.1 so discovery and APK downloads work consistently.
    fun updaterHttpProtocols(): List<Protocol> = listOf(Protocol.HTTP_1_1)

    // Android 15 (API 35) stopped implicitly delegating the creator's
    // background-activity-launch privilege with PendingIntents. The install
    // callback is created only after the user presses Install, so explicitly
    // delegate that privilege to PackageInstaller for its confirmation flow.
    fun shouldDelegateInstallConfirmationBackgroundStart(sdkInt: Int): Boolean = sdkInt >= 35

    // Probe independent public routes. A unique query string also avoids stale CDN cache entries.
    fun manifestSourceUrls(cacheBust: Long): List<String> {
        val suffix = "?cacheBust=$cacheBust"
        return listOf(
            FIRST_PARTY_MANIFEST_URL + suffix,
            CDN_MANIFEST_URL + suffix,
            CDN_MIRROR_MANIFEST_URL + suffix,
            GITHUB_RAW_MANIFEST_URL + suffix,
            GITHUB_RELEASE_MANIFEST_URL + suffix
        )
    }

    fun isNewer(installedVersionCode: Long, candidateVersionCode: Long): Boolean =
        candidateVersionCode > installedVersionCode

    fun requiresMandatoryUpdate(installedVersionCode: Long, minSupportedVersionCode: Long): Boolean =
        minSupportedVersionCode > 0L && installedVersionCode < minSupportedVersionCode

    fun normalizeSha256(value: String): String =
        value.trim().replace(":", "").replace(" ", "").lowercase()

    fun isValidSha256(value: String): Boolean =
        normalizeSha256(value).matches(Regex("[a-f0-9]{64}"))

    fun shouldAppendPartial(existingBytes: Long, responseCode: Int): Boolean =
        existingBytes > 0L && responseCode == 206

    fun isValidRangeStart(responseCode: Int, expectedOffset: Long, actualStart: Long?): Boolean =
        responseCode != 206 || actualStart == expectedOffset

    fun resolveDeclaredTotal(
        offset: Long,
        segmentLength: Long,
        contentRangeTotal: Long?,
        manifestSize: Long
    ): Long = contentRangeTotal?.takeIf { it > 0L }
        ?: if (segmentLength >= 0L) offset + segmentLength
        else manifestSize.coerceAtLeast(0L)

    fun downloadProgressLabel(doneBytes: Long, totalBytes: Long): String {
        val doneMb = String.format(java.util.Locale.US, "%.1f", doneBytes.coerceAtLeast(0L) / 1048576.0)
        if (totalBytes <= 0L) {
            return if (doneBytes > 0L) "已接收 $doneMb MB（文件总大小未知）"
            else "正在连接下载服务器，等待接收数据"
        }
        val percent = ((doneBytes.coerceAtLeast(0L) * 100L) / totalBytes).coerceIn(0L, 100L)
        val totalMb = String.format(java.util.Locale.US, "%.1f", totalBytes / 1048576.0)
        return "下载中：$percent%（$doneMb / $totalMb MB）"
    }
}

internal data class AppRelease(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSupportedVersionCode: Long,
    val releasedAt: String,
    val notes: String,
    val apkUrl: String,
    val sha256: String,
    val signerSha256: String,
    val apkSizeBytes: Long = 0L
)

internal data class InstalledAppVersion(val versionName: String, val versionCode: Long)

internal object AppUpdateManager {
    private const val APK_MAX_BYTES = 250L * 1024L * 1024L
    private const val PREFS = "xia_xiao_ji_app_update"
    private val http = OkHttpClient.Builder()
        .protocols(AppUpdatePolicy.updaterHttpProtocols())
        // The update manifest is under 1 KB; long waits and implicit retries only
        // leave the UI spinning on networks that cannot reach a particular host.
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .followRedirects(true)
        .retryOnConnectionFailure(false)
        .build()

    @Suppress("DEPRECATION")
    fun installedVersion(context: Context): InstalledAppVersion {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return InstalledAppVersion(info.versionName.orEmpty(), code)
    }

    suspend fun checkLatest(context: Context): AppRelease? = withContext(Dispatchers.IO) {
        // Update discovery is public and independent of the signed-in app account.
        // Prefer the small raw manifest. If that host is unavailable on a device's
        // network, resolve the same manifest from the latest public release asset.
        val json = getLatestManifest()
        val release = AppRelease(
            packageName = json.getString("packageName"),
            versionName = json.getString("versionName"),
            versionCode = json.getLong("versionCode"),
            minSupportedVersionCode = json.optLong("minSupportedVersionCode", 1L),
            releasedAt = json.optString("releasedAt"),
            notes = json.optString("notes"),
            apkUrl = json.getString("apkUrl"),
            sha256 = normalizeFingerprint(json.getString("sha256")),
            signerSha256 = normalizeFingerprint(json.getString("signerSha256")),
            apkSizeBytes = json.optLong("apkSizeBytes", 0L)
        )
        require(release.packageName == context.packageName) { "更新包不属于夏小集，已拒绝更新" }
        require(release.versionCode > 0L && release.minSupportedVersionCode >= 1L &&
            release.minSupportedVersionCode <= release.versionCode && release.versionName.isNotBlank()) {
            "更新版本信息无效"
        }
        require(release.apkUrl.startsWith("https://")) { "更新下载地址不安全" }
        require(AppUpdatePolicy.isValidSha256(release.sha256)) { "更新清单缺少有效的 SHA-256" }
        require(AppUpdatePolicy.isValidSha256(release.signerSha256)) { "更新清单缺少有效的签名指纹" }
        require(release.apkSizeBytes == 0L || release.apkSizeBytes in 1L..APK_MAX_BYTES) {
            "更新清单中的安装包大小无效"
        }
        release
    }

    private suspend fun getLatestManifest(): JSONObject = coroutineScope {
        val sources = AppUpdatePolicy.manifestSourceUrls(System.currentTimeMillis())
        // Check every reachable mirror in parallel. Different CDN edges can briefly
        // serve different cached manifests, so the first response is not necessarily
        // the newest release. All devices select the highest valid versionCode.
        val outcomes = sources.map { url ->
            async(Dispatchers.IO) {
                try {
                    Result.success(getJson(url))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
        }.map { it.await() }

        val candidates = outcomes.mapNotNull { it.getOrNull() }.filter { manifest ->
            val code = manifest.optLong("versionCode", -1L)
            val minimum = manifest.optLong("minSupportedVersionCode", -1L)
            manifest.optString("packageName") == "com.lingchat.app" &&
                code > 0L && minimum in 1L..code &&
                manifest.optString("apkUrl").startsWith("https://github.com/lvbinbin85-spec/-lingchat-android/releases/download/") &&
                AppUpdatePolicy.isValidSha256(manifest.optString("sha256")) &&
                AppUpdatePolicy.isValidSha256(manifest.optString("signerSha256"))
        }
        candidates.maxByOrNull { it.optLong("versionCode") } ?: run {
            val failures = outcomes.mapNotNull { it.exceptionOrNull()?.message }.take(4)
            throw IllegalStateException(
                "无法连接夏小集公开更新源（已同时检测 ${sources.size} 条线路：${failures.joinToString("；").ifBlank { "没有取得有效更新清单" }}）",
                null
            )
        }
    }

    private suspend fun getJson(url: String): JSONObject? = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache, no-store")
            .header("Pragma", "no-cache")
            .header("User-Agent", "XiaXiaoJi-Android-Updater")
            .build()
        val call = http.newCall(request)

        // Cancelling the winning race must also cancel the underlying socket call.
        // A blocking execute() does not stop immediately when its coroutine is cancelled.
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val manifest = response.use { current ->
                        when {
                            current.code == 404 -> null
                            !current.isSuccessful ->
                                throw IllegalStateException("检查更新失败（HTTP ${current.code}）")
                            else -> {
                                val text = current.body?.string().orEmpty()
                                if (text.isBlank()) {
                                    throw IllegalStateException("更新服务器返回了空内容")
                                }
                                JSONObject(text)
                            }
                        }
                    }
                    if (continuation.isActive) continuation.resume(manifest)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    fun completedFile(context: Context, release: AppRelease): File =
        File(downloadDirectory(context), "xiaxiaoji-${release.versionCode}.apk")

    fun partialFile(context: Context, release: AppRelease): File =
        File(downloadDirectory(context), "xiaxiaoji-${release.versionCode}.apk.part")

    private fun downloadDirectory(context: Context): File =
        File(context.filesDir, "app-updates").apply {
            if (!exists() && !mkdirs()) throw IllegalStateException("无法创建更新下载目录")
        }

    fun uniqueWorkName(release: AppRelease): String =
        "xiaxiaoji-app-update-${release.versionCode}"

    fun enqueueDownload(context: Context, release: AppRelease) {
        val request = OneTimeWorkRequestBuilder<AppUpdateDownloadWorker>()
            .setInputData(
                workDataOf(
                    AppUpdateDownloadWorker.KEY_PACKAGE_NAME to release.packageName,
                    AppUpdateDownloadWorker.KEY_VERSION_NAME to release.versionName,
                    AppUpdateDownloadWorker.KEY_VERSION_CODE to release.versionCode,
                    AppUpdateDownloadWorker.KEY_MIN_SUPPORTED_VERSION_CODE to release.minSupportedVersionCode,
                    AppUpdateDownloadWorker.KEY_RELEASED_AT to release.releasedAt,
                    AppUpdateDownloadWorker.KEY_NOTES to release.notes.take(2000),
                    AppUpdateDownloadWorker.KEY_APK_URL to release.apkUrl,
                    AppUpdateDownloadWorker.KEY_SHA256 to release.sha256,
                    AppUpdateDownloadWorker.KEY_SIGNER_SHA256 to release.signerSha256,
                    AppUpdateDownloadWorker.KEY_APK_SIZE_BYTES to release.apkSizeBytes
                )
            )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("xiaxiaoji-app-update")
            .build()

        // KEEP prevents duplicate taps from creating parallel downloads.
        // WorkManager restarts a finished/failed task when the user retries;
        // the worker resumes from the retained .part file using HTTP Range.
        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(release),
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun verify(context: Context, apk: File, release: AppRelease) {
        require(apk.isFile && apk.length() > 0L) { "安装包不存在或为空" }
        require(apk.length() <= APK_MAX_BYTES) { "安装包超过安全大小限制" }
        require(sha256(apk) == release.sha256) { "安装包 SHA-256 校验失败，已阻止安装" }

        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archived = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw IllegalStateException("无法读取 APK，文件可能已损坏")
        require(archived.packageName == context.packageName) { "安装包应用标识不匹配，已阻止安装" }
        val installed = installedVersion(context)
        val archiveCode = versionCode(archived)
        require(archiveCode == release.versionCode) { "APK 内版本号与更新清单不一致" }
        require(archiveCode > installed.versionCode) { "该安装包版本不高于当前版本，已阻止安装" }

        val installedInfo = context.packageManager.getPackageInfo(context.packageName, flags)
        val installedSigners = signerFingerprints(installedInfo)
        val archiveSigners = signerFingerprints(archived)
        require(installedSigners.isNotEmpty() && archiveSigners.isNotEmpty()) { "无法读取应用签名，已阻止安装" }
        require(release.signerSha256 in archiveSigners) { "安装包签名与发布清单不一致，已阻止安装" }
        require(installedSigners.contains(release.signerSha256)) { "安装包不是由当前夏小集的发布证书签名，不能覆盖安装" }
        require(archiveSigners == installedSigners) { "安装包签名与当前安装版本不一致，已阻止安装" }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun normalizeFingerprint(value: String): String = AppUpdatePolicy.normalizeSha256(value)

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signerFingerprints(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
            else signingInfo.signingCertificateHistory
        } else {
            info.signatures
        } ?: return emptySet()
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    fun hasInstallPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun requestInstallPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    @android.annotation.SuppressLint("NewApi")
    fun install(context: Context, apk: File) {
        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(context.packageName) }
        val sessionId = packageInstaller.createSession(params)
        try {
            packageInstaller.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("xiaxiaoji-update.apk", 0L, apk.length()).use { output ->
                        input.copyTo(output, 64 * 1024)
                        session.fsync(output)
                    }
                }
                val statusIntent = Intent(context, AppUpdateInstallStatusActivity::class.java)
                    .setAction(AppUpdateInstallStatusActivity.ACTION_INSTALL_STATUS)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val callbackOptions = if (
                    AppUpdatePolicy.shouldDelegateInstallConfirmationBackgroundStart(Build.VERSION.SDK_INT)
                ) {
                    ActivityOptions.makeBasic().apply {
                        pendingIntentCreatorBackgroundActivityStartMode =
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    }.toBundle()
                } else null
                val callback = if (callbackOptions != null) {
                    PendingIntent.getActivity(context, sessionId, statusIntent, flags, callbackOptions)
                } else {
                    PendingIntent.getActivity(context, sessionId, statusIntent, flags)
                }
                session.commit(callback.intentSender)
            }
        } catch (error: Exception) {
            runCatching { packageInstaller.abandonSession(sessionId) }
            throw error
        }
    }
}

internal class AppUpdateDownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val release = try {
            AppRelease(
                packageName = inputData.getString(KEY_PACKAGE_NAME) ?: error("更新包信息不完整"),
                versionName = inputData.getString(KEY_VERSION_NAME) ?: error("更新版本信息不完整"),
                versionCode = inputData.getLong(KEY_VERSION_CODE, 0L),
                minSupportedVersionCode = inputData.getLong(KEY_MIN_SUPPORTED_VERSION_CODE, 1L),
                releasedAt = inputData.getString(KEY_RELEASED_AT).orEmpty(),
                notes = inputData.getString(KEY_NOTES).orEmpty(),
                apkUrl = inputData.getString(KEY_APK_URL) ?: error("更新下载地址缺失"),
                sha256 = inputData.getString(KEY_SHA256) ?: error("更新校验信息缺失"),
                signerSha256 = inputData.getString(KEY_SIGNER_SHA256) ?: error("更新签名信息缺失"),
                apkSizeBytes = inputData.getLong(KEY_APK_SIZE_BYTES, 0L)
            )
        } catch (error: Exception) {
            return Result.failure(workDataOf(KEY_ERROR to (error.message ?: "更新任务参数无效")))
        }

        return try {
            require(release.versionCode > 0L) { "更新版本号无效" }
            require(release.apkUrl.startsWith("https://")) { "更新下载地址不安全" }
            require(release.packageName == applicationContext.packageName) { "更新包不属于夏小集" }
            setForeground(foregroundInfo(0L, 0L))
            transferAndVerify(release)
        } catch (error: CancellationException) {
            // Preserve the .part file. WorkManager can restart the worker and resume.
            throw error
        } catch (error: IOException) {
            val receivedBytes = runCatching {
                AppUpdateManager.partialFile(applicationContext, release).length()
            }.getOrDefault(0L)
            setProgress(
                workDataOf(
                    KEY_PROGRESS_DONE to receivedBytes,
                    KEY_PROGRESS_TOTAL to release.apkSizeBytes,
                    KEY_RETRY_REASON to (error.message ?: "网络读取中断")
                )
            )
            Result.retry()
        } catch (error: Exception) {
            Result.failure(workDataOf(KEY_ERROR to (error.message ?: "更新下载失败")))
        }
    }

    private suspend fun transferAndVerify(release: AppRelease): Result = withContext(Dispatchers.IO) {
        val directory = File(applicationContext.filesDir, "app-updates").apply {
            if (!exists() && !mkdirs()) throw IOException("无法创建更新下载目录")
        }
        val partial = File(directory, "xiaxiaoji-${release.versionCode}.apk.part")
        val completed = File(directory, "xiaxiaoji-${release.versionCode}.apk")

        // Recover if the process stopped after rename but before WorkManager saved SUCCEEDED.
        if (completed.isFile) {
            val valid = runCatching { AppUpdateManager.verify(applicationContext, completed, release) }.isSuccess
            if (valid) {
                partial.delete()
                return@withContext Result.success(workDataOf(KEY_APK_PATH to completed.absolutePath))
            }
            completed.delete()
        }

        if (partial.length() > APK_MAX_BYTES) partial.delete()
        val existingBytes = partial.length()
        val requestBuilder = Request.Builder()
            .url(release.apkUrl)
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "XiaXiaoJi-Android-Updater")
        if (existingBytes > 0L) requestBuilder.header("Range", "bytes=${existingBytes}-")

        downloadHttp.newCall(requestBuilder.build()).execute().use { response ->
            if (response.code == 416) {
                val expectedTotal = response.header("Content-Range")
                    ?.substringAfterLast('/')
                    ?.toLongOrNull()
                if (existingBytes > 0L && expectedTotal == existingBytes) {
                    val valid = runCatching { AppUpdateManager.verify(applicationContext, partial, release) }.isSuccess
                    if (valid) {
                        if (completed.exists()) completed.delete()
                        if (!partial.renameTo(completed)) throw IOException("无法保存下载完成的安装包")
                        return@withContext Result.success(workDataOf(KEY_APK_PATH to completed.absolutePath))
                    }
                }
                partial.delete()
                return@withContext Result.retry()
            }

            if (response.code != 200 && response.code != 206) {
                val message = "下载服务器返回 HTTP ${response.code}"
                return@withContext if (response.code == 408 || response.code == 429 || response.code >= 500) {
                    setProgress(
                        workDataOf(
                            KEY_PROGRESS_DONE to existingBytes,
                            KEY_PROGRESS_TOTAL to release.apkSizeBytes,
                            KEY_RETRY_REASON to message
                        )
                    )
                    Result.retry()
                } else {
                    Result.failure(workDataOf(KEY_ERROR to message))
                }
            }

            val append = AppUpdatePolicy.shouldAppendPartial(existingBytes, response.code)
            if (existingBytes > 0L && response.code == 200) partial.delete()
            val offset = if (append) existingBytes else 0L
            val contentRange = response.header("Content-Range")
            val rangeStart = contentRange
                ?.substringAfter("bytes ", "")
                ?.substringBefore('-')
                ?.toLongOrNull()
            if (!AppUpdatePolicy.isValidRangeStart(response.code, offset, rangeStart)) {
                partial.delete()
                return@withContext Result.retry()
            }

            val body = response.body ?: throw IOException("下载服务器没有返回文件")
            val segmentLength = body.contentLength()
            val declaredTotal = AppUpdatePolicy.resolveDeclaredTotal(
                offset = offset,
                segmentLength = segmentLength,
                contentRangeTotal = contentRange?.substringAfterLast('/')?.toLongOrNull(),
                manifestSize = release.apkSizeBytes
            )
            if (declaredTotal > APK_MAX_BYTES || segmentLength > APK_MAX_BYTES) {
                partial.delete()
                return@withContext Result.failure(workDataOf(KEY_ERROR to "更新包超过 250MB 安全上限"))
            }

            var copied = 0L
            var lastUpdateAt = 0L
            body.byteStream().use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    try {
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            copied += count.toLong()
                            val currentSize = offset + copied
                            if (currentSize > APK_MAX_BYTES) {
                                partial.delete()
                                return@withContext Result.failure(workDataOf(KEY_ERROR to "更新包超过 250MB 安全上限"))
                            }
                            output.write(buffer, 0, count)
                            val now = System.currentTimeMillis()
                            if (now - lastUpdateAt >= 800L || (declaredTotal > 0L && currentSize >= declaredTotal)) {
                                val total = declaredTotal.coerceAtLeast(0L)
                                setProgress(workDataOf(KEY_PROGRESS_DONE to currentSize, KEY_PROGRESS_TOTAL to total))
                                setForeground(foregroundInfo(currentSize, total))
                                lastUpdateAt = now
                            }
                        }
                    } finally {
                        // Flush partial bytes even when the network read is interrupted or cancelled.
                        output.fd.sync()
                    }
                }
            }

            val finalSize = partial.length()
            if (finalSize <= 0L) throw IOException("下载文件为空")
            if (declaredTotal > 0L && finalSize != declaredTotal) {
                // Keep the received bytes. The retry will request the remaining range.
                return@withContext Result.retry()
            }

            if (completed.exists()) completed.delete()
            if (!partial.renameTo(completed)) throw IOException("无法保存下载完成的安装包")
            val verification = runCatching { AppUpdateManager.verify(applicationContext, completed, release) }
            if (verification.isFailure) {
                completed.delete()
                partial.delete()
                return@withContext Result.failure(
                    workDataOf(KEY_ERROR to (verification.exceptionOrNull()?.message ?: "安装包安全校验失败"))
                )
            }

            setProgress(workDataOf(KEY_PROGRESS_DONE to finalSize, KEY_PROGRESS_TOTAL to finalSize))
            setForeground(foregroundInfo(finalSize, finalSize))
            Result.success(workDataOf(KEY_APK_PATH to completed.absolutePath))
        }
    }

    private fun foregroundInfo(done: Long, total: Long): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(NOTIFICATION_CHANNEL_ID, "夏小集版本更新", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val launchIntent = applicationContext.packageManager
            .getLaunchIntentForPackage(applicationContext.packageName)
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                applicationContext,
                NOTIFICATION_ID,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            )
        }
        val percent = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
        val downloadedMb = String.format(java.util.Locale.US, "%.1f", done.coerceAtLeast(0L) / 1048576.0)
        val content = when {
            total > 0L -> "已下载 $percent%（$downloadedMb MB），切换应用后仍会继续"
            done > 0L -> "已接收 $downloadedMb MB，切换应用后仍会继续"
            else -> "正在连接更新服务器，等待接收数据"
        }
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("夏小集正在下载更新")
            .setContentText(content)
            .setContentIntent(pendingIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent, total <= 0L)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_PACKAGE_NAME = "package_name"
        const val KEY_VERSION_NAME = "version_name"
        const val KEY_VERSION_CODE = "version_code"
        const val KEY_MIN_SUPPORTED_VERSION_CODE = "min_supported_version_code"
        const val KEY_RELEASED_AT = "released_at"
        const val KEY_NOTES = "notes"
        const val KEY_APK_URL = "apk_url"
        const val KEY_SHA256 = "sha256"
        const val KEY_SIGNER_SHA256 = "signer_sha256"
        const val KEY_APK_SIZE_BYTES = "apk_size_bytes"
        const val KEY_RETRY_REASON = "retry_reason"
        const val KEY_PROGRESS_DONE = "progress_done"
        const val KEY_PROGRESS_TOTAL = "progress_total"
        const val KEY_APK_PATH = "apk_path"
        const val KEY_ERROR = "error"
        private const val APK_MAX_BYTES = 250L * 1024L * 1024L
        private const val NOTIFICATION_CHANNEL_ID = "xiaxiaoji_app_update"
        private const val NOTIFICATION_ID = 7326
        private val downloadHttp = OkHttpClient.Builder()
            .protocols(AppUpdatePolicy.updaterHttpProtocols())
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }
}

internal class AppUpdateInstallStatusActivity : Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        handleInstallStatus(intent)
    }

    private fun handleInstallStatus(intent: Intent) {
        val context = this
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmation = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirmation != null) {
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    // This status handler is itself launched as an Activity via the
                    // PackageInstaller callback PendingIntent, so the system dialog
                    // is opened from a foreground Activity rather than a BroadcastReceiver.
                    startActivity(confirmation)
                } catch (error: Exception) {
                    val reason = error.message?.take(120).orEmpty()
                    prefs.edit().putString(
                        KEY_LAST_INSTALL_RESULT,
                        "系统要求确认安装，但确认页面没有打开。" +
                            "请回到夏小集再次点击安装更新。" +
                            (if (reason.isBlank()) "" else "（" + reason + "）")
                    ).apply()
                }
            } else {
                prefs.edit().putString(KEY_LAST_INSTALL_RESULT, "安装器要求确认，但没有返回确认界面").apply()
            }
            finish()
            return
        }

        val result = if (status == PackageInstaller.STATUS_SUCCESS) {
            "安装成功"
        } else {
            when (status) {
                PackageInstaller.STATUS_FAILURE_ABORTED -> "你取消了安装，可以重新尝试"
                PackageInstaller.STATUS_FAILURE_BLOCKED -> "系统阻止了安装，请检查设备安装策略"
                PackageInstaller.STATUS_FAILURE_CONFLICT -> "安装冲突，请确认应用未被其他安装任务占用"
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "当前设备不兼容此安装包"
                PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效或签名校验失败"
                PackageInstaller.STATUS_FAILURE_STORAGE -> "设备存储空间不足，请清理空间后重试"
                else -> "安装失败：${message.ifBlank { "系统未提供原因" }}"
            }
        }
        prefs.edit().putString(KEY_LAST_INSTALL_RESULT, result).apply()
        if (status == PackageInstaller.STATUS_SUCCESS) {
            File(context.filesDir, "app-updates").listFiles()
                ?.filter { it.name.startsWith("xiaxiaoji-") && (it.name.endsWith(".apk") || it.name.endsWith(".apk.part")) }
                ?.forEach { it.delete() }
            File(context.filesDir, "app-updates/xiaxiaoji-update.apk").delete()
            File(context.filesDir, "app-updates/xiaxiaoji-update.apk.part").delete()
        }
        finish()
    }

    companion object {
        const val ACTION_INSTALL_STATUS = "com.lingchat.app.APP_UPDATE_INSTALL_STATUS"
        const val PREFS = "xia_xiao_ji_app_update"
        const val KEY_LAST_INSTALL_RESULT = "last_install_result"
    }
}

@Composable
internal fun AppUpdateSettingsSection() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val workManager = remember { WorkManager.getInstance(context) }
    var installed by remember { mutableStateOf(AppUpdateManager.installedVersion(context)) }
    var release by remember { mutableStateOf<AppRelease?>(null) }
    var checking by remember { mutableStateOf(false) }
    var workInfo by remember { mutableStateOf<WorkInfo?>(null) }
    var downloadedFile by remember { mutableStateOf<File?>(null) }
    var notice by remember { mutableStateOf("正在检查公开版本…") }
    var installAllowed by remember { mutableStateOf(AppUpdateManager.hasInstallPermission(context)) }
    var lastInstallResult by remember {
        mutableStateOf(
            context.getSharedPreferences(AppUpdateInstallStatusActivity.PREFS, Context.MODE_PRIVATE)
                .getString(AppUpdateInstallStatusActivity.KEY_LAST_INSTALL_RESULT, null)
        )
    }

    fun check() {
        if (checking) return
        scope.launch {
            checking = true
            notice = "正在检查夏小集公开版本…"
            try {
                // Always read PackageManager instead of trusting a value captured
                // when this Compose section was first created. The installer may
                // replace the APK while the current task and composition survive.
                val installedBeforeCheck = withContext(Dispatchers.IO) {
                    AppUpdateManager.installedVersion(context)
                }
                installed = installedBeforeCheck

                val latest = withTimeout(6_000L) { AppUpdateManager.checkLatest(context) }

                // Re-read after the network request as well: installation may have
                // completed while the manifest was being fetched.
                val actualInstalled = withContext(Dispatchers.IO) {
                    AppUpdateManager.installedVersion(context)
                }
                installed = actualInstalled
                release = latest

                val hasNewerRelease = latest != null &&
                    AppUpdatePolicy.isNewer(actualInstalled.versionCode, latest.versionCode)
                downloadedFile = if (hasNewerRelease && latest != null) {
                    withContext(Dispatchers.IO) {
                        val file = AppUpdateManager.completedFile(context, latest)
                        file.takeIf {
                            it.isFile && runCatching {
                                AppUpdateManager.verify(context, it, latest)
                            }.isSuccess
                        }
                    }
                } else {
                    null
                }

                notice = when {
                    latest == null -> "暂未找到可安装的公开正式版"
                    !hasNewerRelease -> "当前设备已是官方最新版"
                    AppUpdatePolicy.requiresMandatoryUpdate(actualInstalled.versionCode, latest.minSupportedVersionCode) -> "当前版本已停止支持，必须更新"
                    else -> "发现官方新版本，可直接在夏小集内下载和安装"
                }
            } catch (error: TimeoutCancellationException) {
                notice = "检查更新超时（6 秒），请切换网络后重试"
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notice = error.message ?: "检查更新失败，请稍后重试"
            } finally {
                checking = false
            }
        }
    }

    LaunchedEffect(Unit) {
        check()
    }

    val currentRelease = release
    LaunchedEffect(currentRelease?.versionCode) {
        workInfo = null
        val candidate = currentRelease ?: return@LaunchedEffect
        val completed = AppUpdateManager.completedFile(context, candidate)
        if (completed.isFile) {
            val valid = withContext(Dispatchers.IO) {
                runCatching { AppUpdateManager.verify(context, completed, candidate) }.isSuccess
            }
            if (valid) downloadedFile = completed else {
                completed.delete()
                downloadedFile = null
            }
        }

        val workName = AppUpdateManager.uniqueWorkName(candidate)
        while (isActive) {
            val latestWork = withContext(Dispatchers.IO) {
                workManager.getWorkInfosForUniqueWork(workName).get().firstOrNull()
            }
            workInfo = latestWork
            when (latestWork?.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val file = AppUpdateManager.completedFile(context, candidate)
                    if (file.isFile && downloadedFile?.absolutePath != file.absolutePath) {
                        val valid = withContext(Dispatchers.IO) {
                            runCatching { AppUpdateManager.verify(context, file, candidate) }.isSuccess
                        }
                        if (valid) {
                            downloadedFile = file
                            notice = "下载完成，完整性、版本和签名校验均已通过"
                        } else {
                            file.delete()
                            notice = "下载文件未通过安全校验，请重新下载"
                        }
                    }
                }
                WorkInfo.State.FAILED -> {
                    notice = latestWork.outputData.getString(AppUpdateDownloadWorker.KEY_ERROR)
                        ?: "下载失败，可继续下载；已接收的数据会优先尝试续传"
                }
                WorkInfo.State.CANCELLED -> {
                    if (downloadedFile == null && AppUpdateManager.partialFile(context, candidate).length() > 0L) {
                        notice = "下载已暂停，已下载内容已保留；再次点击可继续"
                    }
                }
                else -> Unit
            }
            delay(700L)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                installAllowed = AppUpdateManager.hasInstallPermission(context)
                lastInstallResult = context.getSharedPreferences(AppUpdateInstallStatusActivity.PREFS, Context.MODE_PRIVATE)
                    .getString(AppUpdateInstallStatusActivity.KEY_LAST_INSTALL_RESULT, null)

                val actualInstalled = runCatching {
                    AppUpdateManager.installedVersion(context)
                }.getOrNull()
                val installedVersionChanged = actualInstalled != null &&
                    actualInstalled.versionCode != installed.versionCode
                if (actualInstalled != null) installed = actualInstalled

                // Returning from PackageInstaller (or Settings) must not leave the
                // previous version's release/download state on screen.
                if (installedVersionChanged || lastInstallResult == "安装成功") {
                    release = null
                    downloadedFile = null
                    workInfo = null
                }

                // Re-check on every foreground return so this device catches the
                // newest public manifest without requiring a sign-out or reinstall.
                check()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activeDownload = workInfo?.state == WorkInfo.State.ENQUEUED ||
        workInfo?.state == WorkInfo.State.RUNNING ||
        workInfo?.state == WorkInfo.State.BLOCKED
    val doneBytes = workInfo?.progress?.getLong(AppUpdateDownloadWorker.KEY_PROGRESS_DONE, 0L) ?: 0L
    val totalBytes = workInfo?.progress?.getLong(AppUpdateDownloadWorker.KEY_PROGRESS_TOTAL, 0L) ?: 0L
    val progress = if (totalBytes > 0L) (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val retryCount = workInfo?.runAttemptCount ?: 0
    val retryReason = workInfo?.progress?.getString(AppUpdateDownloadWorker.KEY_RETRY_REASON)
    val progressLabel = AppUpdatePolicy.downloadProgressLabel(doneBytes, totalBytes)
    val retrying = workInfo?.state == WorkInfo.State.ENQUEUED && retryCount > 0

    Column(
        Modifier.fillMaxWidth()
            .background(Color(0xFF1A2025), RoundedCornerShape(18.dp))
            .padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Text("关于夏小集", color = Color(0xFFE9EEF0), fontSize = 15.sp)
        Text("当前版本  ${installed.versionName}（${installed.versionCode}）", color = Color(0xFF9AA6AD), fontSize = 12.sp)
        Text(notice, color = Color(0xFF9DE7C5), fontSize = 12.sp)
        Text("更新源为公开版本清单，不读取登录账号；所有账号和兼容设备使用同一份版本信息。", color = Color(0xFF9AA6AD), fontSize = 11.sp)

        if (checking) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.height(18.dp))
                Text("正在连接公开更新源", color = Color(0xFF9AA6AD), fontSize = 11.sp)
            }
        }

        if (currentRelease != null) {
            Text("官方最新版本  ${currentRelease.versionName}（${currentRelease.versionCode}）", color = Color(0xFFE9EEF0), fontSize = 13.sp)
            if (currentRelease.releasedAt.isNotBlank()) {
                Text("发布时间：${currentRelease.releasedAt}", color = Color(0xFF9AA6AD), fontSize = 11.sp)
            }
            if (currentRelease.versionCode > installed.versionCode) {
                Text("更新内容", color = Color(0xFF39C982), fontSize = 12.sp)
                Text(currentRelease.notes.ifBlank { "本次更新包含体验优化和问题修复。" }, color = Color(0xFFE0E6E9), fontSize = 12.sp)
                when {
                    activeDownload -> {
                        LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
                        Text(
                            when {
                                retrying -> "下载连接异常，系统正在重试第 ${retryCount} 次：${retryReason.orEmpty().take(100)}"
                                else -> "$progressLabel；切换应用不会中断"
                            },
                            color = if (retrying) Color(0xFFFFC27A) else Color(0xFF9AA6AD),
                            fontSize = 11.sp
                        )
                        Button(
                            onClick = {
                                workManager.cancelUniqueWork(AppUpdateManager.uniqueWorkName(currentRelease))
                                notice = "已请求暂停下载，已接收的数据会保留；之后可继续"
                            }
                        ) { Text("暂停下载并保留进度") }
                    }
                    downloadedFile == null -> {
                        val partialBytes = AppUpdateManager.partialFile(context, currentRelease).length()
                        if (partialBytes > 0L) {
                            Text(
                                "已保留 ${partialBytes / (1024L * 1024L)} MB 未完成数据，继续时会尝试断点续传。",
                                color = Color(0xFF9AA6AD),
                                fontSize = 11.sp
                            )
                        }
                        Button(
                            onClick = {
                                try {
                                    AppUpdateManager.enqueueDownload(context, currentRelease)
                                    notice = "下载任务已交给 Android 后台管理；退出更新页面或切换应用后仍会继续。"
                                } catch (error: Exception) {
                                    notice = error.message ?: "无法启动后台下载"
                                }
                            },
                            enabled = !checking
                        ) { Text(if (partialBytes > 0L) "继续下载" else "下载新版 APK") }
                    }
                    else -> {
                        Text("安装包已下载并通过安全校验", color = Color(0xFF9DE7C5), fontSize = 12.sp)
                        Button(
                            onClick = {
                                try {
                                    if (!AppUpdateManager.hasInstallPermission(context)) {
                                        AppUpdateManager.requestInstallPermission(context)
                                        notice = "请在系统页面允许夏小集安装应用，返回后再次点击安装"
                                    } else {
                                        AppUpdateManager.verify(context, downloadedFile!!, currentRelease)
                                        AppUpdateManager.install(context, downloadedFile!!)
                                        notice = "已交给 Android 系统安装器，请按系统提示确认"
                                    }
                                } catch (error: Exception) {
                                    notice = error.message ?: "启动安装失败，原有版本未更改"
                                }
                            }
                        ) { Text(if (installAllowed) "安装更新" else "授权并安装") }
                    }
                }
            } else {
                Text(
                    if (currentRelease.versionCode == installed.versionCode)
                        "当前设备已是官方最新版，无需重复更新。"
                    else
                        "当前设备版本高于公开更新清单，请联系官方核对安装来源。",
                    color = Color(0xFF9DE7C5),
                    fontSize = 12.sp
                )
            }
        }

        if (!lastInstallResult.isNullOrBlank()) {
            Text(lastInstallResult.orEmpty(), color = if (lastInstallResult == "安装成功") Color(0xFF9DE7C5) else Color(0xFFFFC27A), fontSize = 11.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { check() }, enabled = !checking && !activeDownload) { Text("检查更新") }
        }
        Text(
            "下载由系统后台任务执行，普通切换应用、返回桌面或关闭更新页面不会终止。若手动强制停止应用，系统会暂停任务；重新打开夏小集后可从已保存的数据继续。",
            color = Color(0xFF9AA6AD),
            fontSize = 10.sp
        )
        Spacer(Modifier.height(1.dp))
    }
}
