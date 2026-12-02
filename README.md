# 灵聊（LingChat）Android

灵聊是一款面向 Android 的聊天与社交应用，产品方向为即时通讯、社交动态和 AI 助手。

## 当前版本
- Android 原生客户端起步工程
- Kotlin + Jetpack Compose + Material 3
- 深色科技风首页与五个底部导航入口
- GitHub Actions 自动构建 Debug APK

## 云端构建
每次向 main 分支推送代码会自动触发 Android APK 构建，也可以在 GitHub 仓库的 Actions 页面手动运行。
构建成功后，在对应工作流运行记录底部的 Artifacts 区域下载 lingchat-debug-apk。

## 重要说明
当前版本是可编译的 UI 起步工程，聊天、登录、AI、语音视频、推送和支付尚未连接真实服务。
