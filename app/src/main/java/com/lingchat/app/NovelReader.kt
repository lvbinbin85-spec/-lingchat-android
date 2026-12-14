package com.lingchat.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.HtmlCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.UUID
import java.util.zip.ZipInputStream

private data class LocalNovelMeta(
    val id: String,
    val title: String,
    val author: String,
    val format: String,
    val chapterCount: Int,
    val lastChapterIndex: Int,
    val lastScrollOffset: Int,
    val importedAt: Long
)

private data class LocalNovelChapter(val title: String, val content: String)
private data class LocalNovelDocument(val meta: LocalNovelMeta, val chapters: List<LocalNovelChapter>)

private data class OnlineNovelBook(
    val id: String,
    val title: String,
    val author: String,
    val description: String,
    val coverUrl: String?,
    val chapterCount: Int,
    val sourceName: String,
    val categories: List<String>,
    val attributionText: String = ""
)

private data class OnlineNovelChapter(
    val id: String,
    val chapterNumber: Int,
    val title: String,
    val isFree: Boolean
)

private data class OnlineNovelChapterContent(
    val id: String,
    val bookId: String,
    val chapterNumber: Int,
    val title: String,
    val content: String,
    val sourceUrl: String = "",
    val licenseReference: String = "",
    val attributionText: String = ""
)

private object LocalNovelLibrary {
    private const val MAX_FILE_BYTES = 50 * 1024 * 1024
    private const val MAX_EXPANDED_BYTES = 80 * 1024 * 1024
    private const val MAX_EPUB_ENTRIES = 5000

    private fun root(context: Context): File =
        File(context.filesDir, "novel-library").apply { mkdirs() }

    fun list(context: Context): List<LocalNovelMeta> {
        return root(context).listFiles()?.mapNotNull { folder ->
            runCatching { readMeta(folder) }.getOrNull()
        }?.sortedByDescending { it.importedAt } ?: emptyList()
    }

    fun import(context: Context, uri: Uri): LocalNovelMeta {
        val displayName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?: uri.lastPathSegment?.substringAfterLast('/') ?: "导入小说"
        val extension = displayName.substringAfterLast('.', "").lowercase()
        if (extension !in setOf("txt", "epub")) {
            throw IllegalArgumentException("目前支持 TXT 和 EPUB 文件。")
        }
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_FILE_BYTES) throw IllegalArgumentException("文件超过 50 MB，请选择较小的文件。")
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        } ?: throw IllegalStateException("无法读取所选文件。")

        val parsed = if (extension == "txt") parseTxt(bytes) else parseEpub(bytes)
        if (parsed.second.isEmpty()) throw IllegalArgumentException("没有识别到可阅读的正文内容。")
        val id = UUID.randomUUID().toString()
        val folder = File(root(context), id).apply { mkdirs() }
        val meta = LocalNovelMeta(
            id = id,
            title = parsed.first.first.ifBlank { displayName.substringBeforeLast('.') },
            author = parsed.first.second,
            format = extension.uppercase(),
            chapterCount = parsed.second.size,
            lastChapterIndex = 0,
            lastScrollOffset = 0,
            importedAt = System.currentTimeMillis()
        )
        try {
            writeMeta(folder, meta)
            val chapters = JSONArray()
            parsed.second.forEach { chapter ->
                chapters.put(JSONObject().put("title", chapter.title).put("content", chapter.content))
            }
            File(folder, "chapters.json").writeText(chapters.toString(), Charsets.UTF_8)
        } catch (error: Exception) {
            folder.deleteRecursively()
            throw error
        }
        return meta
    }

    fun open(context: Context, id: String): LocalNovelDocument {
        require(id.matches(Regex("[a-fA-F0-9-]{36}"))) { "书籍编号无效。" }
        val folder = File(root(context), id)
        val meta = readMeta(folder)
        val raw = File(folder, "chapters.json").readText(Charsets.UTF_8)
        val array = JSONArray(raw)
        val chapters = (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            LocalNovelChapter(item.optString("title", "第${index + 1}章"), item.optString("content", ""))
        }
        return LocalNovelDocument(meta, chapters)
    }

    fun saveProgress(context: Context, id: String, chapterIndex: Int, scrollOffset: Int) {
        val folder = File(root(context), id)
        val current = readMeta(folder)
        writeMeta(folder, current.copy(
            lastChapterIndex = chapterIndex.coerceIn(0, maxOf(0, current.chapterCount - 1)),
            lastScrollOffset = scrollOffset.coerceAtLeast(0)
        ))
    }

    fun remove(context: Context, id: String) {
        if (!id.matches(Regex("[a-fA-F0-9-]{36}"))) return
        File(root(context), id).deleteRecursively()
    }

    private fun readMeta(folder: File): LocalNovelMeta {
        val json = JSONObject(File(folder, "meta.json").readText(Charsets.UTF_8))
        return LocalNovelMeta(
            id = json.getString("id"),
            title = json.getString("title"),
            author = json.optString("author", ""),
            format = json.getString("format"),
            chapterCount = json.getInt("chapterCount"),
            lastChapterIndex = json.optInt("lastChapterIndex", 0),
            lastScrollOffset = json.optInt("lastScrollOffset", 0),
            importedAt = json.optLong("importedAt", 0)
        )
    }

    private fun writeMeta(folder: File, meta: LocalNovelMeta) {
        val json = JSONObject()
            .put("id", meta.id)
            .put("title", meta.title)
            .put("author", meta.author)
            .put("format", meta.format)
            .put("chapterCount", meta.chapterCount)
            .put("lastChapterIndex", meta.lastChapterIndex)
            .put("lastScrollOffset", meta.lastScrollOffset)
            .put("importedAt", meta.importedAt)
        File(folder, "meta.json").writeText(json.toString(), Charsets.UTF_8)
    }

    private fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (utf8.count { it == '\uFFFD' } > 3) {
            String(bytes, Charset.forName("GB18030"))
        } else utf8
    }

    private fun parseTxt(bytes: ByteArray): Pair<Pair<String, String>, List<LocalNovelChapter>> {
        val text = decodeText(bytes).replace("\r\n", "\n").replace('\r', '\n')
        val heading = Regex(
            "(?m)^\\s*(第[0-9零〇一二三四五六七八九十百千万两]+[章节回卷集部篇][^\\n]*|序章|楔子|引子|前言|尾声|终章|后记)\\s*$"
        )
        val matches = heading.findAll(text).toList()
        if (matches.isEmpty()) {
            return Pair(Pair("", ""), splitLongText(text, "正文"))
        }
        val chapters = mutableListOf<LocalNovelChapter>()
        val intro = text.substring(0, matches.first().range.first).trim()
        if (intro.isNotBlank()) chapters += splitLongText(intro, "前言")
        matches.forEachIndexed { index, match ->
            val bodyStart = match.range.last + 1
            val bodyEnd = if (index == matches.lastIndex) text.length else matches[index + 1].range.first
            val content = text.substring(bodyStart, bodyEnd).trim()
            if (content.isNotBlank()) chapters += LocalNovelChapter(match.value.trim(), content)
        }
        return Pair(Pair("", ""), chapters)
    }

    private fun splitLongText(text: String, title: String): List<LocalNovelChapter> {
        val clean = text.trim()
        if (clean.isBlank()) return emptyList()
        if (clean.length <= 30000) return listOf(LocalNovelChapter(title, clean))
        return clean.chunked(24000).mapIndexed { index, content ->
            LocalNovelChapter(if (title == "正文") "正文（${index + 1}）" else "$title（${index + 1}）", content)
        }
    }

    private fun parseEpub(bytes: ByteArray): Pair<Pair<String, String>, List<LocalNovelChapter>> {
        val files = linkedMapOf<String, String>()
        var expanded = 0
        var entries = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries++
                if (entries > MAX_EPUB_ENTRIES) throw IllegalArgumentException("EPUB 文件包含过多目录项。")
                val name = normalizePath(entry.name)
                if (!entry.isDirectory && name != null &&
                    (name.endsWith(".xml", true) || name.endsWith(".opf", true) ||
                     name.endsWith(".xhtml", true) || name.endsWith(".html", true) || name.endsWith(".htm", true))
                ) {
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        expanded += count
                        if (expanded > MAX_EXPANDED_BYTES) throw IllegalArgumentException("EPUB 解压后超过 80 MB。")
                        output.write(buffer, 0, count)
                    }
                    files[name] = String(output.toByteArray(), Charsets.UTF_8)
                }
                zip.closeEntry()
            }
        }
        val container = files["META-INF/container.xml"]
            ?: throw IllegalArgumentException("这不是有效的 EPUB 文件：缺少 container.xml。")
        val opfPath = Regex("full-path\\s*=\\s*[\\\"']([^\\\"']+)[\\\"']", RegexOption.IGNORE_CASE)
            .find(container)?.groupValues?.getOrNull(1)
            ?.let { normalizePath(it) }
            ?: throw IllegalArgumentException("无法读取 EPUB 目录。")
        val opf = files[opfPath] ?: throw IllegalArgumentException("EPUB 书籍目录文件缺失。")
        val title = Regex("<dc:title[^>]*>(.*?)</dc:title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(opf)?.groupValues?.getOrNull(1)?.let(::stripMarkup)?.trim().orEmpty()
        val author = Regex("<dc:creator[^>]*>(.*?)</dc:creator>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(opf)?.groupValues?.getOrNull(1)?.let(::stripMarkup)?.trim().orEmpty()
        val manifest = mutableMapOf<String, String>()
        Regex("<item\\b([^>]+)>", RegexOption.IGNORE_CASE).findAll(opf).forEach { match ->
            val attrs = parseXmlAttributes(match.groupValues[1])
            val id = attrs["id"]
            val href = attrs["href"]
            val media = attrs["media-type"].orEmpty()
            if (!id.isNullOrBlank() && !href.isNullOrBlank() &&
                (media.contains("xhtml") || media.contains("html") || href.endsWith(".html", true) || href.endsWith(".xhtml", true))
            ) {
                manifest[id] = resolveRelativePath(opfPath.substringBeforeLast('/', ""), href)
            }
        }
        val spine = Regex("<itemref\\b([^>]+)>", RegexOption.IGNORE_CASE).findAll(opf)
            .mapNotNull { parseXmlAttributes(it.groupValues[1])["idref"] }
            .toList()
        val chapters = mutableListOf<LocalNovelChapter>()
        spine.forEachIndexed { index, id ->
            val path = manifest[id] ?: return@forEachIndexed
            val html = files[path] ?: return@forEachIndexed
            val chapterTitle = Regex("<h[1-3][^>]*>(.*?)</h[1-3]>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(html)?.groupValues?.getOrNull(1)?.let(::stripMarkup)?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(html)?.groupValues?.getOrNull(1)?.let(::stripMarkup)?.trim()
                ?: "第${index + 1}章"
            val content = HtmlCompat.fromHtml(
                html.replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), " "),
                HtmlCompat.FROM_HTML_MODE_LEGACY
            ).toString().replace('\u00A0', ' ').replace(Regex("[ \\t]+\\n"), "\n").trim()
            if (content.isNotBlank()) chapters += LocalNovelChapter(chapterTitle, content)
        }
        if (chapters.isEmpty()) throw IllegalArgumentException("EPUB 中没有找到可阅读的正文章节。")
        return Pair(Pair(title, author), chapters)
    }

    private fun parseXmlAttributes(raw: String): Map<String, String> {
        val regex = Regex("([A-Za-z0-9:_-]+)\\s*=\\s*[\\\"']([^\\\"']*)[\\\"']")
        return regex.findAll(raw).associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun stripMarkup(value: String): String =
        HtmlCompat.fromHtml(value, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()

    private fun normalizePath(raw: String): String? {
        if (raw.startsWith("/") || raw.contains('\u0000')) return null
        val stack = mutableListOf<String>()
        raw.replace('\\', '/').split('/').forEach { part ->
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) else return null
                else -> stack += part
            }
        }
        return stack.joinToString("/")
    }

    private fun resolveRelativePath(base: String, href: String): String {
        val path = href.substringBefore('#').substringBefore('?')
        val combined = if (base.isBlank()) path else "$base/$path"
        return normalizePath(combined) ?: throw IllegalArgumentException("EPUB 中包含无效文件路径。")
    }
}

private object NovelReaderPreferences {
    private const val FILE = "novel_reader_preferences"

    fun fontSize(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt("font_size", 18).coerceIn(14, 30)

    fun nightMode(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("night_mode", false)

    fun setFontSize(context: Context, value: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt("font_size", value.coerceIn(14, 30)).apply()
    }

    fun setNightMode(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("night_mode", value).apply()
    }
}

private object NovelCatalogApi {
    private const val BASE_URL = "https://xiaxiaoji-api-difc.onrender.com"

    suspend fun get(path: String, token: String): JSONObject = withContext(Dispatchers.IO) {
        request(path, token, "GET", null)
    }

    suspend fun put(path: String, token: String, payload: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        request(path, token, "PUT", payload)
    }

    suspend fun post(path: String, token: String, payload: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        request(path, token, "POST", payload)
    }

    suspend fun delete(path: String, token: String): JSONObject = withContext(Dispatchers.IO) {
        request(path, token, "DELETE", null)
    }

    private fun request(path: String, token: String, method: String, payload: JSONObject?): JSONObject {
        val connection = URL(BASE_URL + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 12000
            connection.readTimeout = 20000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (payload != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw IllegalStateException("在线书库请求失败（HTTP $status）")
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }
}

@Composable
internal fun NovelModuleScreen(accessToken: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var localBooks by remember { mutableStateOf(LocalNovelLibrary.list(context)) }
    var onlineBooks by remember { mutableStateOf<List<OnlineNovelBook>>(emptyList()) }
    var onlineShelfBooks by remember { mutableStateOf<List<OnlineNovelBook>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var loadingOnline by remember { mutableStateOf(false) }
    var onlineError by remember { mutableStateOf<String?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var busyImport by remember { mutableStateOf(false) }
    var selectedLocal by remember { mutableStateOf<LocalNovelDocument?>(null) }
    var selectedOnline by remember { mutableStateOf<OnlineNovelBook?>(null) }
    var onlineChapters by remember { mutableStateOf<List<OnlineNovelChapter>>(emptyList()) }
    var selectedOnlineContent by remember { mutableStateOf<OnlineNovelChapterContent?>(null) }
    var chapterLoading by remember { mutableStateOf(false) }
    var onlineProgress by remember { mutableStateOf<JSONObject?>(null) }
    var showDirectory by remember { mutableStateOf(false) }
    var selectedOnlineChapterIndex by remember { mutableIntStateOf(0) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busyImport = true
            importError = null
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) { LocalNovelLibrary.import(context, uri) }
                    localBooks = LocalNovelLibrary.list(context)
                    selectedLocal = withContext(Dispatchers.IO) { LocalNovelLibrary.open(context, imported.id) }
                } catch (error: Exception) {
                    importError = error.message ?: "导入失败，请检查文件格式。"
                } finally {
                    busyImport = false
                }
            }
        }
    }

    BackHandler(enabled = selectedLocal != null || selectedOnlineContent != null || selectedOnline != null) {
        when {
            selectedLocal != null -> selectedLocal = null
            selectedOnlineContent != null -> selectedOnlineContent = null
            selectedOnline != null -> {
                selectedOnline = null
                onlineChapters = emptyList()
            }
        }
    }

    LaunchedEffect(accessToken) {
        runCatching {
            val result = NovelCatalogApi.get("/v1/novels/shelf", accessToken)
            val array = result.optJSONArray("shelf") ?: JSONArray()
            onlineShelfBooks = (0 until array.length()).mapNotNull { index ->
                val item = array.getJSONObject(index).optJSONObject("book") ?: return@mapNotNull null
                OnlineNovelBook(
                    id = item.getString("id"),
                    title = item.optString("title", "未命名作品"),
                    author = item.optString("author", ""),
                    description = "",
                    coverUrl = item.optString("coverUrl").takeIf { it.isNotBlank() && it != "null" },
                    chapterCount = item.optInt("totalChapters", 0),
                    sourceName = item.optJSONObject("source")?.optString("displayName").orEmpty(),
                    categories = emptyList()
                )
            }
        }
    }

    LaunchedEffect(accessToken, query) {
        delay(350)
        loadingOnline = true
        onlineError = null
        try {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val result = NovelCatalogApi.get("/v1/novels?q=$encoded&page=1&pageSize=30", accessToken)
            val array = result.optJSONArray("books") ?: JSONArray()
            onlineBooks = (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                OnlineNovelBook(
                    id = item.getString("id"),
                    title = item.optString("title", "未命名作品"),
                    author = item.optString("author", ""),
                    description = item.optString("description", ""),
                    coverUrl = item.optString("coverUrl").takeIf { it.isNotBlank() && it != "null" },
                    chapterCount = item.optInt("totalChapters", 0),
                    sourceName = item.optJSONObject("source")?.optString("displayName").orEmpty(),
                    categories = item.optJSONArray("categories")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                    attributionText = item.optString("attributionText", "")
                )
            }
        } catch (error: Exception) {
            onlineError = error.message ?: "在线书库暂时无法连接。"
            onlineBooks = emptyList()
        } finally {
            loadingOnline = false
        }
    }

    if (selectedLocal != null) {
        NativeLocalNovelReader(
            document = selectedLocal!!,
            onBack = { selectedLocal = null },
            onProgress = { chapterIndex, offset ->
                val bookId = selectedLocal?.meta?.id
                if (bookId != null) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { LocalNovelLibrary.saveProgress(context, bookId, chapterIndex, offset) }
                    }
                }
            }
        )
        return
    }

    if (selectedOnlineContent != null && selectedOnline != null) {
        NativeOnlineNovelReader(
            book = selectedOnline!!,
            chapters = onlineChapters,
            initialChapterIndex = selectedOnlineChapterIndex,
            current = selectedOnlineContent!!,
            onBack = { selectedOnlineContent = null },
            onSelectChapter = { index ->
                val chapter = onlineChapters.getOrNull(index) ?: return@NativeOnlineNovelReader
                chapterLoading = true
                scope.launch {
                    try {
                        val result = NovelCatalogApi.get("/v1/novels/chapters/${chapter.id}", accessToken)
                        val body = result.optJSONObject("chapter") ?: throw IllegalStateException("章节内容为空。")
                        selectedOnlineContent = OnlineNovelChapterContent(
                            body.getString("id"), body.getString("bookId"),
                            body.optInt("chapterNumber", chapter.chapterNumber),
                            body.optString("title", chapter.title),
                            body.optString("content", ""),
                            body.optString("sourceUrl", ""),
                            body.optString("licenseReference", ""),
                            body.optString("attributionText", "")
                        )
                        selectedOnlineChapterIndex = index
                    } catch (error: Exception) {
                        onlineError = error.message ?: "章节暂时无法打开。"
                    } finally {
                        chapterLoading = false
                    }
                }
            },
            onProgress = { chapterIndex, percent, offset ->
                scope.launch {
                    val chapter = onlineChapters.getOrNull(chapterIndex) ?: return@launch
                    runCatching {
                        NovelCatalogApi.put(
                            "/v1/novels/progress",
                            accessToken,
                            JSONObject().put("bookId", selectedOnline!!.id)
                                .put("chapterId", chapter.id)
                                .put("progressPercent", percent)
                                .put("scrollOffset", offset)
                        )
                    }
                }
            }
        )
        return
    }

    if (selectedOnline != null) {
        Column(Modifier.fillMaxSize().background(Color(0xFF111418))) {
            ReaderHeader(title = selectedOnline!!.title, subtitle = selectedOnline!!.sourceName, onBack = {
                selectedOnline = null
                onlineChapters = emptyList()
            })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp)) {
                Text(selectedOnline!!.author.ifBlank { "作者信息暂缺" }, color = Color(0xFF9AA3AB), fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val currentBookId = selectedOnline!!.id
                        scope.launch {
                            runCatching {
                                NovelCatalogApi.post("/v1/novels/shelf", accessToken, JSONObject().put("bookId", currentBookId))
                                val shelf = NovelCatalogApi.get("/v1/novels/shelf", accessToken).optJSONArray("shelf") ?: JSONArray()
                                onlineShelfBooks = (0 until shelf.length()).mapNotNull { index ->
                                    val item = shelf.getJSONObject(index).optJSONObject("book") ?: return@mapNotNull null
                                    OnlineNovelBook(
                                        item.getString("id"), item.optString("title"), item.optString("author"),
                                        "", item.optString("coverUrl").takeIf { it.isNotBlank() && it != "null" },
                                        item.optInt("totalChapters"), item.optJSONObject("source")?.optString("displayName").orEmpty(), emptyList()
                                    )
                                }
                            }.onFailure { onlineError = it.message ?: "加入书架失败。" }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF35C98A), contentColor = Color(0xFF082116))
                ) { Text(if (onlineShelfBooks.any { it.id == selectedOnline!!.id }) "已加入书架" else "加入我的书架") }
                Spacer(Modifier.height(12.dp))
                Text(selectedOnline!!.description.ifBlank { "暂无作品简介。" }, color = Color(0xFFD7DDE2), fontSize = 14.sp, lineHeight = 23.sp)
                Spacer(Modifier.height(18.dp))
                Text("章节目录", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                onlineChapters.forEachIndexed { index, chapter ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            selectedOnlineChapterIndex = index
                            chapterLoading = true
                            scope.launch {
                                try {
                                    val result = NovelCatalogApi.get("/v1/novels/chapters/${chapter.id}", accessToken)
                                    val body = result.optJSONObject("chapter") ?: throw IllegalStateException("章节内容为空。")
                                    selectedOnlineContent = OnlineNovelChapterContent(
                                        body.getString("id"), body.getString("bookId"),
                                        body.optInt("chapterNumber", chapter.chapterNumber),
                                        body.optString("title", chapter.title),
                                        body.optString("content", ""),
                                        body.optString("sourceUrl", ""),
                                        body.optString("licenseReference", ""),
                                        body.optString("attributionText", "")
                                    )
                                    val progress = NovelCatalogApi.get("/v1/novels/progress?bookId=${selectedOnline!!.id}", accessToken)
                                    onlineProgress = progress.optJSONObject("progress")
                                } catch (error: Exception) {
                                    onlineError = error.message ?: "章节暂时无法打开。"
                                } finally { chapterLoading = false }
                            }
                        }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${chapter.chapterNumber}. ${chapter.title}", color = Color(0xFFE8ECEF), modifier = Modifier.weight(1f), fontSize = 14.sp)
                        Text(if (chapter.isFree) "免费" else "授权", color = Color(0xFF83DDB0), fontSize = 11.sp)
                    }
                    Divider(color = Color(0xFF303840))
                }
            }
            if (chapterLoading) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(12.dp))
            onlineError?.let { Text(it, color = Color(0xFFFF9B8F), modifier = Modifier.padding(12.dp), fontSize = 12.sp) }
        }
        return
    }

    val filteredLocal = localBooks.filter {
        query.isBlank() || it.title.contains(query, true) || it.author.contains(query, true)
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF111418))) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("‹", color = Color.White, fontSize = 30.sp, modifier = Modifier.clickable(onClick = onBack))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("小说中心", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text("统一书库 · 原生阅读", color = Color(0xFF9AA3AB), fontSize = 11.sp)
            }
            Text("导入", color = Color(0xFF83DDB0), fontSize = 14.sp, modifier = Modifier.clickable {
                picker.launch(arrayOf("*/*"))
            })
        }

        Surface(
            color = Color(0xFF20262D),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("⌕", color = Color(0xFF9AA3AB), fontSize = 18.sp)
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 14.sp),
                    decorationBox = { inner ->
                        if (query.isBlank()) Text("搜索书名、作者或关键词", color = Color(0xFF7F8992), fontSize = 13.sp)
                        inner()
                    },
                    modifier = Modifier.weight(1f)
                )
                if (query.isNotBlank()) Text("清除", color = Color(0xFF83DDB0), modifier = Modifier.clickable { query = "" }, fontSize = 12.sp)
            }
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("全部在线作品", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (loadingOnline) CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
            }
            Spacer(Modifier.height(10.dp))
            when {
                onlineBooks.isNotEmpty() -> onlineBooks.forEach { book ->
                    NovelBookRow(
                        title = book.title,
                        subtitle = listOf(book.author, book.sourceName, "${book.chapterCount} 章").filter { it.isNotBlank() }.joinToString(" · "),
                        description = book.description,
                        onClick = {
                            selectedOnline = book
                            onlineError = null
                            scope.launch {
                                try {
                                    val result = NovelCatalogApi.get("/v1/novels/${book.id}/chapters", accessToken)
                                    val array = result.optJSONArray("chapters") ?: JSONArray()
                                    onlineChapters = (0 until array.length()).map { i ->
                                        val c = array.getJSONObject(i)
                                        OnlineNovelChapter(c.getString("id"), c.optInt("chapterNumber"), c.optString("title"), c.optBoolean("isFree", true))
                                    }
                                } catch (error: Exception) {
                                    onlineError = error.message ?: "目录暂时无法加载。"
                                }
                            }
                        }
                    )
                }
                loadingOnline -> Text("正在读取已授权的在线书库…", color = Color(0xFF9AA3AB), fontSize = 12.sp)
                else -> Column(
                    Modifier.fillMaxWidth().background(Color(0xFF20262D), RoundedCornerShape(12.dp)).padding(15.dp)
                ) {
                    Text("在线书库正在扩充", color = Color(0xFFE8ECEF), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (onlineError == null)
                            "目前还没有已获授权并发布的在线作品。后续接入的开放授权书库和正式合作内容都会自动汇总到这里，不再按平台分区。"
                        else "暂时无法连接在线目录。你仍可以导入本机 TXT 或 EPUB 文件继续阅读。",
                        color = Color(0xFF9AA3AB), fontSize = 12.sp, lineHeight = 19.sp
                    )
                    onlineError?.let { Text(it, color = Color(0xFFFF9B8F), fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp)) }
                }
            }

            if (onlineShelfBooks.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))
                Text("我的在线书架", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                onlineShelfBooks.forEach { book ->
                    NovelBookRow(
                        title = book.title,
                        subtitle = listOf(book.author, book.sourceName, "${book.chapterCount} 章").filter { it.isNotBlank() }.joinToString(" · "),
                        description = "已收藏到夏小集书架",
                        onClick = {
                            selectedOnline = book
                            scope.launch {
                                runCatching {
                                    val result = NovelCatalogApi.get("/v1/novels/${book.id}/chapters", accessToken)
                                    val array = result.optJSONArray("chapters") ?: JSONArray()
                                    onlineChapters = (0 until array.length()).map { i ->
                                        val c = array.getJSONObject(i)
                                        OnlineNovelChapter(c.getString("id"), c.optInt("chapterNumber"), c.optString("title"), c.optBoolean("isFree", true))
                                    }
                                }.onFailure { onlineError = it.message ?: "目录暂时无法加载。" }
                            }
                        }
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("我的本机书架", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("${localBooks.size} 本本机书籍", color = Color(0xFF9AA3AB), fontSize = 11.sp)
            }
            Spacer(Modifier.height(10.dp))
            when {
                filteredLocal.isNotEmpty() -> filteredLocal.forEach { book ->
                    NovelBookRow(
                        title = book.title,
                        subtitle = listOf(book.author.ifBlank { "本地文件" }, book.format, "${book.chapterCount} 章").joinToString(" · "),
                        description = if (book.lastChapterIndex > 0) "上次读到第 ${book.lastChapterIndex + 1} 章" else "已导入 · 尚未开始",
                        onClick = {
                            scope.launch {
                                runCatching { withContext(Dispatchers.IO) { LocalNovelLibrary.open(context, book.id) } }
                                    .onSuccess { selectedLocal = it }
                                    .onFailure { importError = it.message ?: "无法打开这本书。" }
                            }
                        }
                    )
                }
                else -> Column(
                    Modifier.fillMaxWidth().background(Color(0xFF20262D), RoundedCornerShape(12.dp)).padding(15.dp)
                ) {
                    Text("书架还是空的", color = Color(0xFFE8ECEF), fontSize = 14.sp)
                    Spacer(Modifier.height(5.dp))
                    Text("导入你合法取得的 TXT 或 EPUB 文件，小说会保存在本机，并直接使用夏小集原生阅读器打开。", color = Color(0xFF9AA3AB), fontSize = 12.sp, lineHeight = 19.sp)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { picker.launch(arrayOf("*/*")) }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF35C98A), contentColor = Color(0xFF082116))) {
                        Text("导入一本小说")
                    }
                }
            }
            if (busyImport) Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                Text("正在解析并导入…", color = Color(0xFF9AA3AB), modifier = Modifier.padding(start = 8.dp), fontSize = 12.sp)
            }
            importError?.let {
                Text(it, color = Color(0xFFFF9B8F), fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun NovelBookRow(title: String, subtitle: String, description: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(bottom = 9.dp)
            .background(Color(0xFF20262D), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick).padding(14.dp)
    ) {
        Text(title, color = Color(0xFFF2F4F5), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(5.dp))
        Text(subtitle, color = Color(0xFF8F9AA3), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (description.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            Text(description.take(100), color = Color(0xFFADB6BE), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ReaderHeader(title: String, subtitle: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(Color(0xFF171D22)).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("‹", color = Color.White, fontSize = 28.sp, modifier = Modifier.clickable(onClick = onBack))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Color(0xFF9AA3AB), fontSize = 10.sp)
        }
    }
}

@Composable
private fun NativeLocalNovelReader(document: LocalNovelDocument, onBack: () -> Unit, onProgress: (Int, Int) -> Unit) {
    val context = LocalContext.current
    var chapterIndex by remember(document.meta.id) { mutableIntStateOf(document.meta.lastChapterIndex.coerceIn(0, document.chapters.lastIndex)) }
    var showDirectory by remember { mutableStateOf(false) }
    var fontSize by remember { mutableIntStateOf(NovelReaderPreferences.fontSize(context)) }
    var nightMode by remember { mutableStateOf(NovelReaderPreferences.nightMode(context)) }
    val scroll = rememberScrollState(document.meta.lastScrollOffset)

    LaunchedEffect(chapterIndex) {
        if (chapterIndex != document.meta.lastChapterIndex) scroll.scrollTo(0)
    }
    val foreground = if (nightMode) Color(0xFFDCE2E7) else Color(0xFF292722)
    val background = if (nightMode) Color(0xFF15191D) else Color(0xFFF4F0E7)
    val chapter = document.chapters[chapterIndex]

    LaunchedEffect(chapterIndex, scroll.value) {
        delay(700)
        onProgress(chapterIndex, scroll.value)
    }

    if (showDirectory) {
        AlertDialog(
            onDismissRequest = { showDirectory = false },
            title = { Text("章节目录") },
            text = {
                LazyColumn {
                    items(document.chapters.size) { index ->
                        TextButton(onClick = { chapterIndex = index; showDirectory = false }) {
                            Text("${index + 1}. ${document.chapters[index].title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDirectory = false }) { Text("关闭") } }
        )
    }

    Column(Modifier.fillMaxSize().background(background)) {
        ReaderHeader(document.meta.title, "本地 ${document.meta.format} · 第 ${chapterIndex + 1}/${document.chapters.size} 章", onBack)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 23.dp, vertical = 22.dp)) {
            Text(chapter.title, color = foreground, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(20.dp))
            Text(chapter.content, color = foreground, fontSize = fontSize.sp, lineHeight = (fontSize * 1.85f).sp)
            Spacer(Modifier.height(34.dp))
        }
        Column(Modifier.fillMaxWidth().background(if (nightMode) Color(0xFF242B32) else Color(0xFFE9E3D8)).padding(horizontal = 12.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { fontSize = (fontSize - 1).coerceAtLeast(14); NovelReaderPreferences.setFontSize(context, fontSize) }) { Text("A−") }
                Text("${fontSize}号", color = foreground, fontSize = 12.sp)
                TextButton(onClick = { fontSize = (fontSize + 1).coerceAtMost(30); NovelReaderPreferences.setFontSize(context, fontSize) }) { Text("A+") }
                TextButton(onClick = { nightMode = !nightMode; NovelReaderPreferences.setNightMode(context, nightMode) }) { Text(if (nightMode) "日间" else "夜间") }
                TextButton(onClick = { showDirectory = true }) { Text("目录") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(enabled = chapterIndex > 0, onClick = { chapterIndex--; }) { Text("上一章") }
                TextButton(enabled = chapterIndex < document.chapters.lastIndex, onClick = { chapterIndex++ }) { Text("下一章") }
            }
        }
    }
}

@Composable
private fun NativeOnlineNovelReader(
    book: OnlineNovelBook,
    chapters: List<OnlineNovelChapter>,
    initialChapterIndex: Int,
    current: OnlineNovelChapterContent,
    onBack: () -> Unit,
    onSelectChapter: (Int) -> Unit,
    onProgress: (Int, Float, Int) -> Unit
) {
    val context = LocalContext.current
    var chapterIndex by remember(book.id) { mutableIntStateOf(initialChapterIndex.coerceIn(0, maxOf(0, chapters.lastIndex))) }
    var fontSize by remember { mutableIntStateOf(NovelReaderPreferences.fontSize(context)) }
    var nightMode by remember { mutableStateOf(NovelReaderPreferences.nightMode(context)) }
    var showDirectory by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    LaunchedEffect(current.id) { scroll.scrollTo(0) }
    val foreground = if (nightMode) Color(0xFFDCE2E7) else Color(0xFF292722)
    val background = if (nightMode) Color(0xFF15191D) else Color(0xFFF4F0E7)

    LaunchedEffect(scroll.value, current.id) {
        delay(800)
        val percent = if (scroll.maxValue == 0) 0f else scroll.value.toFloat() / scroll.maxValue * 100f
        onProgress(chapterIndex, percent, scroll.value)
    }
    if (showDirectory) {
        AlertDialog(
            onDismissRequest = { showDirectory = false },
            title = { Text("章节目录") },
            text = {
                LazyColumn {
                    items(chapters.size) { index ->
                        TextButton(onClick = { chapterIndex = index; showDirectory = false; onSelectChapter(index) }) {
                            Text("${chapters[index].chapterNumber}. ${chapters[index].title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDirectory = false }) { Text("关闭") } }
        )
    }
    Column(Modifier.fillMaxSize().background(background)) {
        ReaderHeader(book.title, "正版在线内容 · ${current.chapterNumber}/${book.chapterCount.coerceAtLeast(chapters.size)} 章", onBack)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 23.dp, vertical = 22.dp)) {
            Text(current.title, color = foreground, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(20.dp))
            Text(current.content, color = foreground, fontSize = fontSize.sp, lineHeight = (fontSize * 1.85f).sp)
            if (current.attributionText.isNotBlank()) {
                Spacer(Modifier.height(24.dp))
                Surface(color = if (nightMode) Color(0xFF242B32) else Color(0xFFE9E3D8), shape = RoundedCornerShape(10.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("来源与版权说明", color = foreground, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(5.dp))
                        Text(current.attributionText, color = foreground.copy(alpha = 0.82f), fontSize = 11.sp, lineHeight = 17.sp)
                        if (current.sourceUrl.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(current.sourceUrl, color = foreground.copy(alpha = 0.65f), fontSize = 10.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(34.dp))
        }
        Column(Modifier.fillMaxWidth().background(if (nightMode) Color(0xFF242B32) else Color(0xFFE9E3D8)).padding(horizontal = 12.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { fontSize = (fontSize - 1).coerceAtLeast(14); NovelReaderPreferences.setFontSize(context, fontSize) }) { Text("A−") }
                Text("${fontSize}号", color = foreground, fontSize = 12.sp)
                TextButton(onClick = { fontSize = (fontSize + 1).coerceAtMost(30); NovelReaderPreferences.setFontSize(context, fontSize) }) { Text("A+") }
                TextButton(onClick = { nightMode = !nightMode; NovelReaderPreferences.setNightMode(context, nightMode) }) { Text(if (nightMode) "日间" else "夜间") }
                TextButton(onClick = { showDirectory = true }) { Text("目录") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(enabled = chapterIndex > 0, onClick = { val next = chapterIndex - 1; chapterIndex = next; onSelectChapter(next) }) { Text("上一章") }
                TextButton(enabled = chapterIndex < chapters.lastIndex, onClick = { val next = chapterIndex + 1; chapterIndex = next; onSelectChapter(next) }) { Text("下一章") }
            }
        }
    }
}
