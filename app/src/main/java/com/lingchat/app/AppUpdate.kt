package com.lingchat.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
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
import androidx.compose.material3.Surface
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal object AppUpdatePolicy {
    fun isNewer(installedVersionCode: Long, candidateVersionCode: Long): Boolean =
        candidateVersionCode > installedVersionCode

    fun requiresMandatoryUpdate(installedVersionCode: Long, minSupportedVersionCode: Long): Boolean =
        minSupportedVersionCode > 0L && installedVersionCode < minSupportedVersionCode

    fun normalizeSha256(value: String): String =
        value.trim().replace(":", "").replace(" ", "").lowercase()

    fun isValidSha256(value: String): Boolean =
        normalizeSha256(value).matches(Regex("[a-f0-9]{64}"))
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
    val signerSha256: String
)

internal data class InstalledAppVersion(val versionName: String, val versionCode: Long)

internal object AppUpdateManager {
    private const val MANIFEST_URL = "https://raw.githubusercontent.com/lvbinbin85-spec/-lingchat-android/feature/one-to-one-only/xiaxiaoji-update.json"
    private const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/lvbinbin85-spec/-lingchat-android/releases/latest"
    private const val PUBLIC_RELEASE_PAGE_URL = "https://github.com/lvbinbin85-spec/-lingchat-android/releases/latest"
    private const val APK_MAX_BYTES = 250L * 1024L * 1024L
    private const val PREFS = "xia_xiao_ji_app_update"
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .followRedirects(true)
        .retryOnConnectionFailure(true)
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
        val json = getLatestManifest() ?: return@withContext null
        val release = AppRelease(
            packageName = json.getString("packageName"),
            versionName = json.getString("versionName"),
            versionCode = json.getLong("versionCode"),
            minSupportedVersionCode = json.optLong("minSupportedVersionCode", 1L),
            releasedAt = json.optString("releasedAt"),
            notes = json.optString("notes"),
            apkUrl = json.getString("apkUrl"),
            sha256 = normalizeFingerprint(json.getString("sha256")),
            signerSha256 = normalizeFingerprint(json.getString("signerSha256"))
        )
        require(release.packageName == context.packageName) { "更新包不属于夏小集，已拒绝更新" }
        require(release.versionCode > 0L && release.minSupportedVersionCode >= 1L &&
            release.minSupportedVersionCode <= release.versionCode && release.versionName.isNotBlank()) {
            "更新版本信息无效"
        }
        require(release.apkUrl.startsWith("https://")) { "更新下载地址不安全" }
        require(AppUpdatePolicy.isValidSha256(release.sha256)) { "更新清单缺少有效的 SHA-256" }
        require(AppUpdatePolicy.isValidSha256(release.signerSha256)) { "更新清单缺少有效的签名指纹" }
        release
    }

    private fun getLatestManifest(): JSONObject? {
        var lastError: Exception? = null
        val cacheBust = System.currentTimeMillis()

        try {
            getJson("$MANIFEST_URL?cacheBust=$cacheBust")?.let { return it }
            lastError = IllegalStateException("主更新清单暂不可用（HTTP 404）")
        } catch (error: Exception) {
            lastError = error
        }

        try {
            val releaseInfo = getJson("$LATEST_RELEASE_API_URL?cacheBust=$cacheBust")
                ?: throw IllegalStateException("没有找到公开正式版")
            val assets = releaseInfo.optJSONArray("assets")
                ?: throw IllegalStateException("正式版没有公开安装包清单")
            var manifestUrl: String? = null
            for (index in 0 until assets.length()) {
                val asset = assets.optJSONObject(index) ?: continue
                if (asset.optString("name") == "xiaxiaoji-update.json") {
                    manifestUrl = asset.optString("browser_download_url")
                        .takeIf { it.startsWith("https://") }
                    break
                }
            }
            val fallbackUrl = manifestUrl
                ?: throw IllegalStateException("正式版缺少公开更新清单文件")
            return getJson("$fallbackUrl?cacheBust=$cacheBust")
                ?: throw IllegalStateException("正式版更新清单下载失败（HTTP 404）")
        } catch (error: Exception) {
            lastError = error
        }

        throw IllegalStateException(
            "无法连接夏小集公开更新源，请检查网络后重试（${lastError?.message ?: "未知错误"}）",
            lastError
        )
    }

    private fun getJson(url: String): JSONObject? {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache, no-store")
            .header("Pragma", "no-cache")
            .header("User-Agent", "XiaXiaoJi-Android-Updater")
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw IllegalStateException("检查更新失败（HTTP ${response.code}）")
            val text = response.body?.string().orEmpty()
            if (text.isBlank()) throw IllegalStateException("更新服务器返回了空内容")
            return JSONObject(text)
        }
    }

    suspend fun download(
        context: Context,
        release: AppRelease,
        onProgress: (Long, Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val directory = File(context.filesDir, "app-updates").apply {
            if (!exists() && !mkdirs()) throw IllegalStateException("无法创建更新下载目录")
        }
        val partial = File(directory, "xiaxiaoji-update.apk.part")
        val finalFile = File(directory, "xiaxiaoji-update.apk")
        partial.delete()
        finalFile.delete()

        try {
            val request = Request.Builder()
                .url(release.apkUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "XiaXiaoJi-Android-Updater")
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException("下载失败（HTTP ${response.code}）")
                val body = response.body ?: throw IllegalStateException("下载服务器没有返回文件")
                val total = body.contentLength()
                if (total > APK_MAX_BYTES) throw IllegalStateException("更新包超过 250MB 安全上限")
                var copied = 0L
                body.byteStream().use { input ->
                    FileOutputStream(partial).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            copied += count.toLong()
                            if (copied > APK_MAX_BYTES) throw IllegalStateException("更新包超过 250MB 安全上限")
                            output.write(buffer, 0, count)
                            withContext(Dispatchers.Main) { onProgress(copied, total) }
                        }
                        output.fd.sync()
                    }
                }
                if (copied <= 0L || (total > 0L && copied != total)) {
                    throw IllegalStateException("下载文件不完整，请重新下载")
                }
            }
            if (!partial.renameTo(finalFile)) throw IllegalStateException("无法保存下载完成的安装包")
            verify(context, finalFile, release)
            finalFile
        } catch (error: Exception) {
            partial.delete()
            finalFile.delete()
            if (error is CancellationException) throw error
            throw error
        }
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
                val statusIntent = Intent(context, AppUpdateInstallStatusReceiver::class.java)
                    .setAction(AppUpdateInstallStatusReceiver.ACTION_INSTALL_STATUS)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val callback = PendingIntent.getBroadcast(context, sessionId, statusIntent, flags)
                session.commit(callback.intentSender)
            }
        } catch (error: Exception) {
            runCatching { packageInstaller.abandonSession(sessionId) }
            throw error
        }
    }
}

internal class AppUpdateInstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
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
                context.startActivity(confirmation)
            } else {
                prefs.edit().putString(KEY_LAST_INSTALL_RESULT, "安装器要求确认，但没有返回确认界面").apply()
            }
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
            File(context.filesDir, "app-updates/xiaxiaoji-update.apk").delete()
            File(context.filesDir, "app-updates/xiaxiaoji-update.apk.part").delete()
        }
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
    val installed = remember { AppUpdateManager.installedVersion(context) }
    var release by remember { mutableStateOf<AppRelease?>(null) }
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var downloadedFile by remember { mutableStateOf<File?>(null) }
    var notice by remember { mutableStateOf("正在检查最新版本…") }
    var installAllowed by remember { mutableStateOf(AppUpdateManager.hasInstallPermission(context)) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var lastInstallResult by remember {
        mutableStateOf(context.getSharedPreferences(AppUpdateInstallStatusReceiver.PREFS, Context.MODE_PRIVATE)
            .getString(AppUpdateInstallStatusReceiver.KEY_LAST_INSTALL_RESULT, null))
    }

    fun check() {
        scope.launch {
            checking = true
            notice = "正在检查最新版本…"
            try {
                release = AppUpdateManager.checkLatest(context)
                val latest = release
                notice = when {
                    latest == null -> "尚未发布可安全安装的正式更新包"
                    !AppUpdatePolicy.isNewer(installed.versionCode, latest.versionCode) -> "当前已是最新版本"
                    AppUpdatePolicy.requiresMandatoryUpdate(installed.versionCode, latest.minSupportedVersionCode) -> "当前版本已停止支持，必须更新"
                    else -> "发现新版本，可以下载更新"
                }
            } catch (error: Exception) {
                release = null
                notice = error.message ?: "检查更新失败，请稍后重试"
            } finally {
                checking = false
            }
        }
    }

    LaunchedEffect(Unit) {
        File(context.filesDir, "app-updates/xiaxiaoji-update.apk.part").delete()
        check()
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                installAllowed = AppUpdateManager.hasInstallPermission(context)
                lastInstallResult = context.getSharedPreferences(AppUpdateInstallStatusReceiver.PREFS, Context.MODE_PRIVATE)
                    .getString(AppUpdateInstallStatusReceiver.KEY_LAST_INSTALL_RESULT, null)
                if (lastInstallResult == "安装成功") downloadedFile = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val currentRelease = release
    Column(
        Modifier.fillMaxWidth()
            .background(Color(0xFF1A2025), RoundedCornerShape(18.dp))
            .padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Text("关于夏小集", color = Color(0xFFE9EEF0), fontSize = 15.sp)
        Text("当前版本  ${installed.versionName}（${installed.versionCode}）", color = Color(0xFF9AA6AD), fontSize = 12.sp)
        Text(notice, color = Color(0xFF9DE7C5), fontSize = 12.sp)
        Text("更新检查按本机安装版本号统一判断，不按登录账号区分。", color = Color(0xFF9AA6AD), fontSize = 11.sp)
        if (checking) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.height(18.dp))
                Text("正在连接版本服务器", color = Color(0xFF9AA6AD), fontSize = 11.sp)
            }
        }
        if (currentRelease != null) {
            Text("官方最新版本  ${currentRelease.versionName}（${currentRelease.versionCode}）", color = Color(0xFFE9EEF0), fontSize = 13.sp)
            if (currentRelease.releasedAt.isNotBlank()) {
                Text("发布时间：${currentRelease.releasedAt}", color = Color(0xFF9AA6AD), fontSize = 11.sp)
            }
            if (currentRelease.versionCode > installed.versionCode) {
                Text("更新内容", color = Color(0xFF39C982), fontSize = 12.sp)
                Text(currentRelease.notes.ifBlank { "本次更新暂无说明" }, color = Color(0xFFE0E6E9), fontSize = 12.sp)
                if (downloading) {
                    LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
                    Text(if (progress > 0f) "下载进度：${(progress * 100).toInt()}%" else "正在连接下载服务器…", color = Color(0xFF9AA6AD), fontSize = 11.sp)
                    Button(onClick = { downloadJob?.cancel() }) { Text("取消下载") }
                } else if (downloadedFile == null) {
                    Button(
                        onClick = {
                            downloadJob = scope.launch {
                                downloading = true
                                progress = 0f
                                try {
                                    downloadedFile = AppUpdateManager.download(context, currentRelease) { done, total ->
                                        progress = if (total > 0L) done.toFloat() / total.toFloat() else 0f
                                    }
                                    notice = "下载完成，完整性、版本和签名校验通过"
                                    lastInstallResult = null
                                } catch (error: CancellationException) {
                                    notice = "下载已取消，可以重新下载"
                                } catch (error: Exception) {
                                    notice = error.message ?: "下载失败，请重试"
                                } finally {
                                    downloading = false
                                    progress = 0f
                                }
                            }
                        }
                    ) { Text("下载新版 APK") }
                } else {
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
            } else {
                Text(
                    if (currentRelease.versionCode == installed.versionCode)
                        "当前设备已是官方最新版，无需重复更新。此检查不区分登录账号。"
                    else
                        "当前设备版本高于公开更新清单，请联系官方核对安装来源。",
                    color = Color(0xFF9DE7C5),
                    fontSize = 12.sp
                )
            }
            Button(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PUBLIC_RELEASE_PAGE_URL)))
                    }.onFailure {
                        notice = "无法打开官方下载页：${it.message ?: "请稍后重试"}"
                    }
                },
                enabled = !downloading
            ) { Text("查看所有设备通用的官方下载页") }
        }
        if (!lastInstallResult.isNullOrBlank()) {
            Text(lastInstallResult.orEmpty(), color = if (lastInstallResult == "安装成功") Color(0xFF9DE7C5) else Color(0xFFFFC27A), fontSize = 11.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { check() }, enabled = !checking && !downloading) { Text("检查更新") }
        }
        Spacer(Modifier.height(1.dp))
    }
}
