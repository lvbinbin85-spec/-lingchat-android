package com.lingchat.app

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Navy = Color(0xFF10182B)
private val Panel = Color(0xFF1B2740)
private val Accent = Color(0xFF7C8CFF)
private val Muted = Color(0xFF9EABC7)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary=Accent, background=Navy, surface=Panel, onBackground=Color.White, onSurface=Color.White)) {
                LingChatApp()
            }
        }
    }
}

private data class ChatItem(val name:String,val message:String,val time:String,val mark:String)

@Composable
private fun LingChatApp() {
    var page by remember { mutableStateOf("auth") }
    var tab by remember { mutableStateOf("消息") }
    var register by remember { mutableStateOf(false) }
    if (page == "auth") AuthScreen(register, { register = !register }, { page = "home" })
    else HomeScreen(tab, { tab = it }, { page = "auth" })
}

@Composable
private fun AuthScreen(register:Boolean, switchMode:()->Unit, enterDemo:()->Unit) {
    val context = LocalContext.current
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf("") }
    var showDialog by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color=Navy) {
        Column(Modifier.fillMaxSize().padding(horizontal=26.dp), verticalArrangement=Arrangement.Center) {
            Text("XIAO XIAO JI", color=Accent, fontSize=13.sp, fontWeight=FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Text(if(register) "创建夏小集账号" else "欢迎来到夏小集", color=Color.White, fontSize=30.sp, fontWeight=FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("不求满世界相识，只愿一颗真心相知。", color=Muted, fontSize=14.sp)
            Spacer(Modifier.height(28.dp))
            if(register) {
                Text("昵称", color=Muted, fontSize=13.sp)
                Spacer(Modifier.height(5.dp))
                OutlinedTextField(nickname,{nickname=it},Modifier.fillMaxWidth(),singleLine=true,placeholder={Text("请输入你的昵称")},shape=RoundedCornerShape(14.dp),colors=fieldColors())
                Spacer(Modifier.height(12.dp))
            }
            Text("手机号", color=Muted, fontSize=13.sp)
            Spacer(Modifier.height(5.dp))
            OutlinedTextField(phone,{phone=it.filter(Char::isDigit).take(20)},Modifier.fillMaxWidth(),singleLine=true,placeholder={Text("请输入手机号")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone),shape=RoundedCornerShape(14.dp),colors=fieldColors())
            Spacer(Modifier.height(12.dp))
            Text("短信验证码", color=Muted, fontSize=13.sp)
            Spacer(Modifier.height(5.dp))
            Row(verticalAlignment=Alignment.CenterVertically) {
                OutlinedTextField(code,{code=it.filter(Char::isDigit).take(6)},Modifier.weight(1f),singleLine=true,placeholder={Text("请输入验证码")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),shape=RoundedCornerShape(14.dp),colors=fieldColors())
                TextButton(onClick={Toast.makeText(context,"短信服务尚未接入，暂不能发送验证码",Toast.LENGTH_LONG).show()}) { Text("获取验证码",color=Accent) }
            }
            Spacer(Modifier.height(20.dp))
            Button(onClick={showDialog=true},Modifier.fillMaxWidth().height(52.dp),shape=RoundedCornerShape(14.dp)) {
                Text(if(register) "注册账号" else "登录",fontSize=16.sp,fontWeight=FontWeight.Bold)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center) {
                Text(if(register) "已有账号？" else "还没有账号？",color=Muted)
                Spacer(Modifier.width(4.dp))
                Text(if(register) "立即登录" else "立即注册",color=Accent,modifier=Modifier.clickable { switchMode() })
            }
            Spacer(Modifier.height(26.dp))
            OutlinedButton(onClick=enterDemo,Modifier.fillMaxWidth().height(50.dp),shape=RoundedCornerShape(14.dp)) { Text("先体验夏小集",color=Color.White) }
            Spacer(Modifier.height(12.dp))
            Text("当前为体验版界面。真实短信验证、账号注册与云端登录将在后续接入。",color=Color(0xFF7483A3),fontSize=11.sp,lineHeight=17.sp)
        }
    }
    if(showDialog) AlertDialog(
        onDismissRequest={showDialog=false},
        title={Text("账号服务尚未接入")},
        text={Text("登录和注册页面已经搭建完成，但真实短信验证码与云端账号系统还未连接。现在可以先进入夏小集。")},
        confirmButton={TextButton(onClick={showDialog=false;enterDemo()}){Text("进入夏小集")}},
        dismissButton={TextButton(onClick={showDialog=false}){Text("知道了")}},
        containerColor=Panel,titleContentColor=Color.White,textContentColor=Muted
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor=Accent, unfocusedBorderColor=Color(0xFF3B4966),
    focusedTextColor=Color.White, unfocusedTextColor=Color.White,
    cursorColor=Accent, focusedPlaceholderColor=Color(0xFF71809F),
    unfocusedPlaceholderColor=Color(0xFF71809F)
)

@Composable
private fun HomeScreen(tab:String,select:(String)->Unit,openAccount:()->Unit) {
    val chats=listOf(
        ChatItem("夏小集助手","你好，欢迎来到夏小集。","刚刚","灵"),
        ChatItem("产品讨论群","小林：新版本设计已更新","09:42","群"),
        ChatItem("林间晚风","晚上有空一起聊聊吗？","昨天","林"),
        ChatItem("文件传输助手","项目资料已准备好","周一","传")
    )
    Surface(Modifier.fillMaxSize(),color=Navy) {
        Column(Modifier.fillMaxSize().padding(horizontal=18.dp)) {
            Spacer(Modifier.height(18.dp))
            Text("夏小集",fontSize=30.sp,fontWeight=FontWeight.Bold,color=Color.White)
            Text("不求满世界相识，只愿一颗真心相知。",color=Muted,fontSize=13.sp)
            Spacer(Modifier.height(20.dp))
            Surface(color=Panel,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth()) {
                Text("⌕   搜索消息、联系人或内容",color=Muted,modifier=Modifier.padding(15.dp))
            }
            Spacer(Modifier.height(18.dp))
            when(tab) {
                "消息" -> {
                    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) { QuickAction("＋","发起聊天");QuickAction("群","创建群聊");QuickAction("AI","AI 助手") }
                    Spacer(Modifier.height(18.dp))
                    Text("最近消息",fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(Modifier.weight(1f)) { items(chats) { ChatRow(it) } }
                }
                "我的" -> {
                    Column(Modifier.weight(1f).fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                        Surface(color=Accent.copy(alpha=.2f),shape=CircleShape,modifier=Modifier.size(76.dp)) { Box(contentAlignment=Alignment.Center){Text("灵",color=Accent,fontSize=30.sp,fontWeight=FontWeight.Bold)} }
                        Spacer(Modifier.height(14.dp))
                        Text("夏小集体验用户",color=Color.White,fontSize=20.sp,fontWeight=FontWeight.Bold)
                        Text("账号系统正在建设中",color=Muted,fontSize=13.sp)
                        Spacer(Modifier.height(22.dp))
                        Button(onClick=openAccount){Text("登录 / 注册")}
                    }
                }
                else -> Column(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(tab,fontSize=24.sp,fontWeight=FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("功能正在建设中，敬请期待",color=Muted)
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical=12.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                listOf("消息","联系人","发现","AI","我的").forEach { item ->
                    Text(item,color=if(tab==item) Accent else Muted,fontWeight=if(tab==item) FontWeight.Bold else FontWeight.Normal,modifier=Modifier.clickable{select(item)}.padding(horizontal=4.dp))
                }
            }
        }
    }
}

@Composable
private fun RowScope.QuickAction(symbol:String,label:String) {
    Surface(color=Panel,shape=RoundedCornerShape(14.dp),modifier=Modifier.weight(1f)) {
        Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.padding(vertical=14.dp)) {
            Text(symbol,color=Accent,fontSize=20.sp,fontWeight=FontWeight.Bold)
            Text(label,color=Color.White,fontSize=12.sp)
        }
    }
}

@Composable
private fun ChatRow(chat:ChatItem) {
    Row(Modifier.fillMaxWidth().clickable{}.padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Surface(color=Accent.copy(alpha=.22f),shape=CircleShape,modifier=Modifier.size(48.dp)) {
            Box(contentAlignment=Alignment.Center){Text(chat.mark,color=Accent,fontWeight=FontWeight.Bold)}
        }
        Column(Modifier.weight(1f).padding(start=12.dp)) {
            Text(chat.name,color=Color.White,fontWeight=FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(chat.message,color=Muted,fontSize=13.sp)
        }
        Text(chat.time,color=Color(0xFF7886A5),fontSize=11.sp)
    }
}
