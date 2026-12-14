package com.lingchat.app

import android.content.Context
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class NovelReaderPalette(
    val background: Color,
    val foreground: Color,
    val secondary: Color,
    val panel: Color
)

private enum class NovelReaderTheme(val label: String) {
    PAPER("纸张"),
    WARM("暖色"),
    NIGHT("夜间")
}

@Composable
internal fun NovelModuleScreen(onBack: () -> Unit) {
    var showReaderPreview by remember { mutableStateOf(false) }

    BackHandler(enabled = showReaderPreview) {
        showReaderPreview = false
    }

    if (showReaderPreview) {
        NativeNovelReaderPreviewScreen(onBack = { showReaderPreview = false })
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF111418))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "‹",
                color = Color(0xFFF2F4F5),
                fontSize = 30.sp,
                modifier = Modifier.clickable(onClick = onBack)
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text("小说", color = Color(0xFFF2F4F5), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text("夏小集原生阅读", color = Color(0xFF9AA3AB), fontSize = 11.sp)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Surface(
                color = Color(0xFF20262D),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text(
                        "打开小说，直接在夏小集阅读",
                        color = Color(0xFFF2F4F5),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "不套网页、不跳浏览器。正文会由获得授权的内容接口提供，再由夏小集自己的阅读页面呈现。",
                        color = Color(0xFFB4BDC5),
                        fontSize = 13.sp,
                        lineHeight = 21.sp
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = { showReaderPreview = true },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF35C98A),
                            contentColor = Color(0xFF082116)
                        ),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("预览原生阅读器")
                    }
                    Text(
                        "预览内容仅用于检查阅读排版，不代表已接入任何平台的小说正文。",
                        color = Color(0xFF87919A),
                        fontSize = 11.sp,
                        lineHeight = 17.sp
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            Text("正版内容接入顺序", color = Color(0xFFF2F4F5), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))

            ProviderStatusRow(
                name = "七猫免费小说",
                detail = "首个接入目标 · 需先取得版权合作及内容接口授权",
                status = "待授权",
                highlighted = true
            )
            ProviderStatusRow("番茄小说", "第二阶段接入", "待排期")
            ProviderStatusRow("起点", "后续接入", "待排期")
            ProviderStatusRow("百度", "后续接入", "待排期")
            ProviderStatusRow("盐言故事", "后续接入", "待排期")

            Spacer(Modifier.height(18.dp))
            Surface(
                color = Color(0xFF20262D),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(15.dp)) {
                    Text("当前内容状态", color = Color(0xFFF2F4F5), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "目前仓库中没有已授权的小说书目或章节数据，所以这里不会显示假书名，也不会抓取、盗链平台正文。拿到七猫的书目/章节接口和授权范围后，书籍会显示在这里，点击即可进入应用内阅读。",
                        color = Color(0xFFB4BDC5),
                        fontSize = 12.sp,
                        lineHeight = 19.sp
                    )
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun ProviderStatusRow(
    name: String,
    detail: String,
    status: String,
    highlighted: Boolean = false
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF20262D), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                name,
                color = if (highlighted) Color(0xFF82E2B4) else Color(0xFFF2F4F5),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(status, color = Color(0xFF9AA3AB), fontSize = 11.sp)
        }
        Spacer(Modifier.height(5.dp))
        Text(detail, color = Color(0xFF9AA3AB), fontSize = 11.sp, lineHeight = 17.sp)
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun NativeNovelReaderPreviewScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences("xia_xiao_ji_novel_reader", Context.MODE_PRIVATE)
    }
    var fontSize by remember {
        mutableFloatStateOf(preferences.getFloat("font_size", 18f).coerceIn(16f, 26f))
    }
    var readerTheme by remember {
        mutableStateOf(
            runCatching {
                NovelReaderTheme.valueOf(preferences.getString("theme", NovelReaderTheme.PAPER.name)!!)
            }.getOrDefault(NovelReaderTheme.PAPER)
        )
    }
    var chapterIndex by remember {
        mutableIntStateOf(preferences.getInt("preview_chapter", 0).coerceIn(0, 1))
    }
    val palette = when (readerTheme) {
        NovelReaderTheme.PAPER -> NovelReaderPalette(
            Color(0xFFF4F0E7), Color(0xFF292722), Color(0xFF777168), Color(0xFFE9E3D8)
        )
        NovelReaderTheme.WARM -> NovelReaderPalette(
            Color(0xFFF0E1C8), Color(0xFF3B3025), Color(0xFF806C55), Color(0xFFE6D4B8)
        )
        NovelReaderTheme.NIGHT -> NovelReaderPalette(
            Color(0xFF15191D), Color(0xFFDCE2E7), Color(0xFF9AA3AB), Color(0xFF242B32)
        )
    }
    val chapterTitles = listOf("阅读排版预览", "阅读设置预览")
    val paragraphs = if (chapterIndex == 0) {
        listOf(
            "这是一段专门为夏小集原生阅读器准备的排版预览文字。它不是七猫、番茄或其他平台的小说正文，只用于检查真实手机上的字号、行距、背景和滚动效果。",
            "正式接入正版内容后，书籍详情、章节目录和章节正文会通过获得授权的内容接口加载。用户点击书籍后直接进入这个原生阅读页面，整个阅读过程不会跳到浏览器或外部应用。",
            "阅读器将保留连续滚动、章节切换、字体大小调整、阅读背景切换和阅读进度记录。实际可缓存的章节范围、缓存时长以及阅读记录上报方式，以内容版权方的书面授权和接口规范为准。"
        )
    } else {
        listOf(
            "阅读设置会保存在本机。用户调整字体大小或阅读背景后，再次打开阅读器时可以恢复上次使用的显示偏好。",
            "正式章节加载后，阅读位置将按书籍和章节分别保存。目录中的章节状态、上一章和下一章的可读性，也会依据版权方实际提供的章节数据判断。",
            "这页目前只验证原生 Compose 阅读组件的交互，不会伪装成已经接入七猫，也不会展示未经许可复制的小说章节。"
        )
    }

    LaunchedEffect(fontSize, readerTheme, chapterIndex) {
        preferences.edit()
            .putFloat("font_size", fontSize)
            .putString("theme", readerTheme.name)
            .putInt("preview_chapter", chapterIndex)
            .apply()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "‹",
                color = palette.foreground,
                fontSize = 28.sp,
                modifier = Modifier.clickable(onClick = onBack)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("阅读器预览", color = palette.foreground, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("排版测试 · 非正式小说内容", color = palette.secondary, fontSize = 10.sp)
            }
            Text(
                "Aa",
                color = palette.foreground,
                fontSize = 16.sp,
                modifier = Modifier.clickable { fontSize = if (fontSize >= 26f) 16f else fontSize + 2f }
            )
        }
        Divider(color = palette.secondary.copy(alpha = 0.25f))
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 23.dp, vertical = 26.dp)
        ) {
            Text(
                "夏小集 · 原生阅读体验",
                color = palette.secondary,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(24.dp))
            Text(
                chapterTitles[chapterIndex],
                color = palette.foreground,
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(22.dp))
            paragraphs.forEach { paragraph ->
                Text(
                    paragraph,
                    color = palette.foreground,
                    fontSize = fontSize.sp,
                    lineHeight = (fontSize * 1.85f).sp,
                    modifier = Modifier.padding(bottom = 18.dp)
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "—— 正版内容接入后，此处显示实际章节正文 ——",
                color = palette.secondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(32.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.panel)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { fontSize = (fontSize - 1f).coerceAtLeast(16f) }) {
                    Text("A−", color = palette.foreground)
                }
                Text(
                    "${fontSize.toInt()}号",
                    color = palette.foreground,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
                TextButton(onClick = { fontSize = (fontSize + 1f).coerceAtMost(26f) }) {
                    Text("A+", color = palette.foreground)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                NovelReaderTheme.values().forEach { theme ->
                    TextButton(onClick = { readerTheme = theme }) {
                        Text(
                            theme.label,
                            color = if (readerTheme == theme) Color(0xFF35C98A) else palette.foreground,
                            fontSize = 12.sp
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    enabled = chapterIndex > 0,
                    onClick = { chapterIndex = (chapterIndex - 1).coerceAtLeast(0) }
                ) {
                    Text("上一节", color = palette.foreground)
                }
                TextButton(onClick = { chapterIndex = 0 }) {
                    Text("目录", color = palette.foreground)
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    enabled = chapterIndex < chapterTitles.lastIndex,
                    onClick = { chapterIndex = (chapterIndex + 1).coerceAtMost(chapterTitles.lastIndex) }
                ) {
                    Text("下一节", color = palette.foreground)
                }
            }
        }
    }
}
