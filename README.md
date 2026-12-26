# 飞院教务 · CAFUC

![Version](https://img.shields.io/badge/version-1.0.5-2463eb) ![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84) ![Kotlin](https://img.shields.io/badge/Kotlin-Android-7F52FF)

面向中国民用航空飞行学院学生的移动端教务助手。将学校网上办事大厅的常用教务功能整合为适合手机阅读的原生界面，无需自建服务器。

## 功能介绍

| 功能 | 说明 |
| --- | --- |
| 成绩查询 | 按学期查看课程、学分、成绩与绩点，计算所选学期加权绩点及累计 GPA。 |
| 课程表 | 周课表网格：切换教学周、节次跨格显示、教室与教师、非本周灰色、重叠课程详情、横滑查看周末；保留剩余课次与校历校准。 |
| 考试安排 | 查看待考科目、时间、地点，已结束考试归入历史记录。 |
| 学业情况 | 查看已获学分、课程完成统计及各类别学分进度。 |
| 教学执行计划 | 按学期浏览计划课程、课程性质、学分及开课单位。 |
| 通知公告 | 浏览教务通知列表，在 App 内阅读正文，也可打开原网页。 |
| 空教室、培养方案 | 提供查询与展示入口，需配置对应教务页面地址后使用。 |
| 选课、报名、教学评价 | 在内置 WebView 中打开教务网页，由学生自行操作。 |

## 使用方式

1. [下载飞院教务 v1.0.5 正式版 APK](releases/v1.0.5/飞院教务-1.0.5-正式版.apk)（Android 7.0 / API 24 及以上）。
2. 打开 App，输入本人学校账号及密码。
3. 按页面提示完成学校统一身份认证；出现滑块时手动验证。
4. 进入融合门户后，点击「教务系统」右侧的「进入」。首次进入若要求再次认证，请按提示完成。
5. 进入教务系统后，App 将自动尝试读取数据。通过底部标签切换不同功能。

> **从 v1.0.4 升级时请注意：** 旧版签名私钥不可用，v1.0.5 开始改用本项目专用发布签名。两版包名相同，但 Android 不允许不同签名的 APK 直接覆盖安装。请不要为安装新版而直接卸载旧 App；先另行备份你需要保留的本地资料，并确认可重新登录学校系统、重新查询数据。已有独立课表测试版可继续与旧版并存使用。旧版历史 APK 在 [v1.0.4](releases/v1.0.4/飞院教务-1.0.4-正式版.apk)。此后的正式版更新均应复用同一个 v1.0.5 发布签名。

如某个查询页未能加载，可在「更多 → 功能页地址」配置实际地址，或打开教务网页版查看。课表和考试的默认查询地址仍有待实际页面验证。

## 本地存储与隐私

- 账号密码通过 AES-256-GCM 加密，密钥由 Android Keystore 管理。
- 使用学校 HTTPS 门户及 VPN 网关维持登录会话，无自建服务端或云端账号同步。
- 查询结果在手机本地缓存，断网时可查看上次保存的数据及更新时间。
- 支持修改账号、退出登录及清除保存的登录信息。
- 验证码由用户手动完成；选课、报名等提交操作仍在学校原网页内进行。

## 技术与源码

- Kotlin、单 Activity、原生 Android 界面。
- WebView 处理学校认证、Cookie 和页面读取，JavaScript 提取数据后交给原生界面展示。
- 无第三方运行时依赖。
- 使用 JDK 17、Android SDK 34、Gradle 8.9，可通过 Android Studio 打开工程或执行 `gradle assembleDebug`。
- [下载 v1.0.5 完整源码 ZIP](releases/v1.0.5/飞院教务-1.0.5-正式版源码.zip) · [文件 SHA-256 校验值](releases/v1.0.5/SHA256SUMS.txt)。
- 编译正式版：在 JDK 17、SDK 34、Gradle 8.9 环境执行 `gradle :app:assembleRelease`，得到未签名的 `app/build/outputs/apk/release/app-release-unsigned.apk`。正式包为 `com.tooxtox.cafuc`，版本 1.0.5（versionCode 16），关闭调试。
- 独立开发测试包：`gradle :app:assembleWeektest`，包名 `com.tooxtox.cafuc.weektest`，虚构课表资源只属于测试源集，不会进入正式包。
- 发布签名：正式版使用项目专用 RSA-3072 证书，Gradle 不读取密钥或密码。发布者在原 Windows 账号下运行以下命令，密码由 Windows DPAPI 在本机解密、仅临时传给 Android 签名工具：

  ```powershell
  gradle :app:assembleRelease
  .\scripts\Sign-Release.ps1 -UnsignedApk .\app\build\outputs\apk\release\app-release-unsigned.apk -OutputApk .\out\飞院教务-1.0.5-正式版.apk -SdkRoot $env:ANDROID_HOME
  ```

  签名脚本会验证 APK 对齐与证书 SHA-256 指纹，指纹不一致时拒绝发布。专用签名材料保存在发布者 Windows 本地账号的专用目录，**不包含在仓库或源码 ZIP**。不要为后续正式版重新生成密钥；保留原密钥和对应 Windows 用户的 DPAPI 凭据。初始化脚本仅给全新项目签名使用，不能替代现有更新密钥。公开证书指纹：

  `cc588cdbebf9b23e96e92e70ed7f46cca8101ee2a8704c390a2aa364d9660197`

- 新版节次时间：1–8 节分别为 08:30–09:15、09:25–10:10、10:20–11:05、11:15–12:00、14:30–15:25、15:35–16:20、16:30–17:15、17:25–18:00。9–12 节保留原有默认。本机手动节次设置优先；在课表「时间 / 校历」中可编辑或恢复最新默认。
- 测试：`tests/TimetableTest.kt`、`tests/ClockTest.kt`、`node tests/portal.test.js`、`node tests/classroom.test.js`。

## 说明

本项目为个人开发的非官方教务助手，与中国民用航空飞行学院官方无隶属关系。仅用于本人账号的正常教务查询；具体结果以学校官方教务系统为准。学校页面或认证流程发生变化时，部分功能可能需要更新。

遇到问题欢迎在 Issues 中反馈，请勿上传学号、密码、认证 Cookie 或含个人成绩的截图。
