# 签名同步与发布说明

本项目的 Android 发布包使用仓库外的本机签名文件签名，签名文件、密码和 `keystore.properties` 均被 `.gitignore` 忽略，不会提交到 Git。

## 基准签名

当前兼容基准为 `versionCode 10` / `versionName 1.3.0`：

- 签名证书：`C=US, O=Android, CN=Android Debug`（沿用此前发布版本的 Android 调试证书）
- SHA-256：`BF:26:31:53:E7:D9:6E:E5:DC:96:B8:B2:24:A4:02:0E:B9:27:36:3B:AB:98:4D:42:97:54:A9:D9:E2:59:BC:B4`
- Key alias：`androiddebugkey`

后续版本必须使用同一张证书签名，否则已安装用户无法覆盖升级。不要重新生成一张“新密钥”并直接发布，否则只能卸载旧版后重装。

## 本地文件

以下文件只保存在本机，且已被 Git 忽略：

- `signing/videosaver-release.jks`：基准签名密钥库
- `keystore.properties`：本地 Gradle 签名配置

`keystore.properties` 示例：

```properties
storeFile=signing/videosaver-release.jks
storePassword=<你的密钥库密码>
keyAlias=androiddebugkey
keyPassword=<你的密钥密码>
```

Gradle 的查找顺序：

1. 环境变量：`VIDEOSAVER_KEYSTORE_PATH`、`VIDEOSAVER_KEYSTORE_PASSWORD`、`VIDEOSAVER_KEY_ALIAS`、`VIDEOSAVER_KEY_PASSWORD`
2. 根目录的 `keystore.properties`
3. 若签名文件不存在，则回退到本机 Android 调试密钥（仅用于方便本地构建，不保证与其他电脑签名一致）

### 在另一台电脑同步

通过密码管理器、加密笔记或加密移动存储，把以下两个文件安全复制到另一台电脑的仓库根目录：

- `signing/videosaver-release.jks`
- `keystore.properties`

不要通过公开 Git 仓库、聊天群、Issue、网盘公开链接或截图传输。复制后运行：

```powershell
.\gradlew.bat assembleRelease
```

再核对 APK 签名证书指纹是否为上面的基准 SHA-256。

## GitHub Actions 自动签名

仓库的 `.github/workflows/android-release.yml` 支持：

- 在 GitHub Actions 页面手动运行（`workflow_dispatch`）
- 推送 `v*` 标签时自动构建

工作流会用仓库 Secrets 中的密钥库和密码完成签名、校验证书指纹，并上传 APK 构建产物（Artifact）。

需要在仓库 `Settings → Secrets and variables → Actions` 中配置以下四个 Repository secrets：

| Secret 名称 | 内容 |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | `signing/videosaver-release.jks` 的 Base64 内容 |
| `ANDROID_KEYSTORE_PASSWORD` | 密钥库密码 |
| `ANDROID_KEY_ALIAS` | 密钥别名，当前为 `androiddebugkey` |
| `ANDROID_KEY_PASSWORD` | 密钥密码 |

也可以使用 GitHub CLI 配置（不会把内容写入仓库）：

```bash
base64 -w0 signing/videosaver-release.jks > keystore.b64
gh secret set ANDROID_KEYSTORE_BASE64 --repo fengshaw1/Qinghe-VideoSaver < keystore.b64
rm keystore.b64
printf '%s' '你的密钥库密码' | gh secret set ANDROID_KEYSTORE_PASSWORD --repo fengshaw1/Qinghe-VideoSaver
printf '%s' 'androiddebugkey' | gh secret set ANDROID_KEY_ALIAS --repo fengshaw1/Qinghe-VideoSaver
printf '%s' '你的密钥密码' | gh secret set ANDROID_KEY_PASSWORD --repo fengshaw1/Qinghe-VideoSaver
gh secret list --repo fengshaw1/Qinghe-VideoSaver
```

> 提示：多人协作时，建议把生产发布流程放到 GitHub Environment（例如 `release`）并设置 Required reviewers，避免任意分支/工作流修改就能使用签名密钥。

## 安全与迁移建议

- 当前证书沿用了此前版本的 Android 调试证书，目的是让已安装 `1.3.0` 的用户可以直接覆盖升级。
- 如项目未来公开发布到应用商店或需要更严格的密钥管理，建议迁移到专用发布密钥或 Play App Signing；迁移时旧版需一次性卸载重装，但可保留相册文件。
- 密钥库私钥无法从 APK 中还原，请务必备份 `signing/videosaver-release.jks` 及其密码；丢失后将无法继续为已安装用户提供覆盖升级包。
- 切勿把 `.jks`、`.keystore`、`keystore.properties` 或 Base64 后的密钥提交到 Git，也不要粘贴到公开 Issue。
