package com.lingchat.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Navy = Color(0xFF10182B)
private val Panel = Color(0xFF1B2740)
private val Accent = Color(0xFF7C8CFF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Accent,
                background = Navy,
                surface = Panel,
                onBackground = Color.White,
                onSurface = Color.White
            )) {
                LingChatApp()
            }
        }
    }
}

private data class ChatItem(val name: String, val message: String, val time: String, val mark: String)

@Composable
private fun LingChatApp() {
    var selectedTab by remember { mutableStateOf("消息") }
    val chats = listOf(
        ChatItem("灵聊助手", "你好，欢迎来到灵聊。", "刚刚", "灵"),
        ChatItem("产品讨论群", "小林：新版本设计已更新", "09:42", "群"),
        ChatItem("林间晚风", "晚上有空一起聊聊吗？", "昨天", "林"),
        ChatItem("文件传输助手", "项目资料已准备好", "周一", "传")
    )
    Surface(modifier = Modifier.fillMaxSize(), color = Navy) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            Spacer(Modifier.size(18.dp))
            Text("灵聊", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text("让每一次连接，都更有温度", color = Color(0xFF9EABC7), fontSize = 13.sp)
            Spacer(Modifier.size(20.dp))
            Surface(color = Panel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Text("⌕   搜索消息、联系人或内容", color = Color(0xFF9EABC7), modifier = Modifier.padding(15.dp))
            }
            Spacer(Modifier.size(18.dp))
            if (selectedTab == "消息") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    QuickAction("＋", "发起聊天")
                    QuickAction("群", "创建群聊")
                    QuickAction("AI", "AI 助手")
                }
                Spacer(Modifier.size(18.dp))
                Text("最近消息", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.size(8.dp))
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(chats) { chat ->
                        ChatRow(chat)
                    }
                }
            } else {
                Column(modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(selectedTab, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.size(8.dp))
                    Text("功能正在建设中，敬请期待", color = Color(0xFF9EABC7))
                }
            }
            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("消息", "联系人", "发现", "AI", "我的").forEach { tab ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { selectedTab = tab }.padding(horizontal = 4.dp)) {
                        Text(tab, color = if (selectedTab == tab) Accent else Color(0xFF9EABC7), fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.QuickAction(symbol: String, label: String) {
    Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 14.dp)) {
            Text(symbol, color = Accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(label, color = Color.White, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ChatRow(chat: ChatItem) {
    Row(modifier = Modifier.fillMaxWidth().clickable { }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(color = Accent.copy(alpha = 0.22f), shape = CircleShape, modifier = Modifier.size(48.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(chat.mark, color = Accent, fontWeight = FontWeight.Bold)
            }
        }
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            Text(chat.name, color = Color.White, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.size(4.dp))
            Text(chat.message, color = Color(0xFF9EABC7), fontSize = 13.sp)
        }
        Text(chat.time, color = Color(0xFF7886A5), fontSize = 11.sp)
    }
}
