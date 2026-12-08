# 夏小集 Android 正式发布签名与应用内更新

## 一次性配置仓库签名密钥

在 GitHub 仓库打开：

**Settings → Secrets and variables → Actions → New repository secret**

依次创建以下四个 Repository secrets：

- `ANDROID_RELEASE_KEYSTORE_BASE64`：使用生成的 JKS 密钥文件做 Base64 后的完整单行文本
- `ANDROID_RELEASE_STORE_PASSWORD`：密钥库密码
- `ANDROID_RELEASE_KEY_ALIAS`：`xiaxiaoji-release`
- `ANDROID_RELEASE_KEY_PASSWORD`：签名条目密码

不要把 JKS、Base64 内容或密码提交到 Git 仓库、Issue、PR 评论或普通环境变量。

当前自动发布工作流在四个 secrets 不齐全时会安全跳过，不会发布临时 Debug 签名 APK。配置后可在 **Actions → Publish signed Xia Xiao Ji app updates → Run workflow** 手动启动签名发布。

## 发布规则

- 每次发布必须增加 `versionCode`。
- 所有正式 APK 都使用同一把 JKS 和同一签名证书。
- 工作流使用 Android `apksigner` 验证 APK 签名，计算 APK SHA-256，并生成 `xiaxiaoji-update.json`。
- GitHub Release 同时上传 `xiaxiaoji-release.apk` 和 `xiaxiaoji-update.json`。
- App 下载后会校验 SHA-256、包名、版本码和证书指纹；任意一项不匹配均会阻止安装。

## 从早期 Debug APK 迁移的注意事项

以前的 CI Debug APK 使用运行器临时生成的 Debug keystore。不同构建的证书指纹可能不同，因此旧 APK 不保证能被这把新的长期发布证书覆盖安装。App 更新器会严格拒绝签名不一致的覆盖安装。

首次迁移到长期发布签名版本需要单独安排安装/登录迁移，并先确认账户凭据可用。云端账户、好友与服务端消息数据保存在服务端；本地偏好、缓存和未同步内容可能随卸载丢失。不得为了升级而自动卸载用户当前版本。
