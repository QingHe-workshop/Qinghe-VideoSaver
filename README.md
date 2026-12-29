<p align="center">
  <img src="docs/touch-icon.png" width="88" height="88" alt="青禾视频下载助手图标">
</p>

<h1 align="center">青禾视频下载助手 · VideoSaver</h1>

<p align="center">
  <a href="https://github.com/fengshaw1/Qinghe-VideoSaver/releases/download/v1.3.0/VideoSaver-v1.3.0.apk">下载 v1.3.0 APK</a> ·
  <a href="https://fengshaw1.github.io/Qinghe-VideoSaver/">使用说明</a> ·
  <a href="https://github.com/fengshaw1/Qinghe-VideoSaver/releases">所有版本</a>
</p>

一款轻量的 Android 下载工具，支持保存抖音和小红书公开作品中的视频与图文图片。使用 Kotlin、Jetpack Compose 和 Material 3 开发，支持 Android 10 及以上版本，无需登录。

## 特性

- 批量解析分享链接或整段文案，也支持从系统分享菜单发送到应用
- 视频自动保存到 `Movies/Douyin/` 或 `Movies/Xiaohongshu/`
- 图文作品可逐张选择，保存到 `Pictures/Douyin/` 或 `Pictures/Xiaohongshu/`
- 内置本地任务队列，支持取消、重试和断点续传
- 无广告、无第三方统计，仅申请 `INTERNET` 权限

## 下载与升级

- 下载 [VideoSaver-v1.3.0.apk](https://github.com/fengshaw1/Qinghe-VideoSaver/releases/download/v1.3.0/VideoSaver-v1.3.0.apk)，要求 Android 10（API 29）及以上。
- 已安装 v1.2.0 或 v1.2.1 的用户可直接升级到 v1.3.0，队列和选图记录会保留。
- v1.1.5 及更早版本签名不同，需卸载旧版后再安装。相册中已保存的文件不会受影响。

## 使用

1. 复制抖音或小红书的分享链接/文案，打开应用并粘贴。
2. 点击「开始下载」，视频会自动保存；图文作品会先显示缩略图，可勾选后保存。
3. 下载期间请保持应用在前台。应用没有前台服务，切到后台后任务可能被系统暂停。

## 从源码构建

需要 JDK 17、Android SDK Platform 35 和 Gradle Wrapper。通过 `ANDROID_HOME` 或 `local.properties` 中的 `sdk.dir` 指定 SDK 路径。

```powershell
.\gradlew.bat testDebugUnitTest testReleaseUnitTest lintDebug lintRelease assembleRelease
```

APK 输出到 `app/build/outputs/apk/release/app-release.apk`。签名配置、发布流程和安全注意事项见 [docs/SIGNING.md](docs/SIGNING.md)。

## 说明

- 本项目为非官方工具，仅用于保存你有权使用的公开作品，请遵守平台规则和版权要求。
- 解析依赖平台公开页面，页面改版或访问受限时可能失效；清晰度和水印以源站返回为准。
- 图文仅支持静态图片，暂不支持纯文字作品和实况视频。
