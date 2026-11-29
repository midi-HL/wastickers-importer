# Sticker Studio — F-Droid 提交资料与递交清单

> 状态：**草稿，待仓库所有者确认后才可递交。** 本文档与 fastlane 文案位于 `fdroid-prep` 分支，
> 尚未合并到 main，也尚未向 F-Droid 递交任何东西。
> 审计日期：2026-11-29，对象版本：v3.3.0（标签 `v3.3.0`，commit `d63a82fe95b9fe5cb71abe5fe54d1c466ece2eb4`）。

## 1. 应用是什么

- **名称**：Sticker Studio
- **应用 ID**：`io.github.midihl.wastickersimporter`
- **功能**：贴纸制作与导入。用图片 / GIF / 3 秒内短视频制作贴纸并编辑（裁剪、去背景、文字、涂鸦等）；
  导入 `.wastickers` 文件与 Telegram 贴纸包（通过用户自备的 Telegram Bot Token 调用 Bot API 下载转换）；
  静态包导出到 WhatsApp / WhatsApp Business / Telegram，动态包导出到 WhatsApp，或导出 `.wastickers` 文件。
- **系统要求**：Android 7.0（API 24）及以上；targetSdk 35；只申请 INTERNET 一个权限（CI 对最终 APK 做过断言校验）。
- **界面语言**：英语、简体中文。无账号、无广告。

## 2. 如何从源码构建

- 工具链：JDK 17、Gradle 8.11（wrapper 自带）、Android Gradle Plugin 8.7.3、Kotlin 2.0.21、
  Android SDK platform 35 / build-tools 35.0.0、**NDK 27.0.12077973**、CMake 3.22.1。
- 构建命令（与仓库 CI 一致）：`./gradlew assembleRelease`，需要时用
  `-PVERSION_NAME=x.y.z -PVERSION_CODE=n` 指定版本（见 §5 第 1 条注意事项）。
- 原生部分：WebP 编解码使用仓库内 vendored 的 **libwebp 1.4.0 源码**（`app/src/main/cpp/third_party/libwebp/`，
  BSD-3-Clause），构建时由 CMake 现场编译，仓库内**没有任何预编译 .aar / .jar / .so**。
- 签名：构建脚本中的 `ciRelease` 签名配置仅在环境变量提供 keystore 时才启用，仓库内不含任何私钥/keystore；
  无签名环境下产出未签名 release APK，正好由 F-Droid 使用其自有密钥签名。
  注意：F-Droid 版签名与 GitHub Releases 版签名不同，两个渠道的安装包**不能互相覆盖升级**，需在商店页说明。

## 3. 许可证

- 本项目：**GPL-3.0-only**（仓库根目录 `LICENSE` 为 GPLv3 全文）。
- 上游与第三方（详见仓库 `NOTICE`，含各 AAR 的 SHA256 记录）：
  - WhatsApp Stickers 官方示例的 ContentProvider 契约移植部分：**BSD**，全文在 `UPSTREAM-LICENSE-BSD.txt`。
    这是宽松许可证、与 GPLv3 兼容，提交时在 MR 说明里提一句「部分代码源自 WhatsApp 官方示例（BSD），
    授权文本随仓库提供」即可，不构成障碍。
  - sticker-convert：GPL-2.0-or-later，仅作概念参考与测试夹具，未复制其 Python 代码（NOTICE 有说明）。
  - FFmpeg-Kit `min` 6.0-2.LTS：**LGPL-3.0**，min 构建不含 `--enable-gpl`/`--enable-nonfree` 组件；
    以动态库形式随 AAR 分发，与 GPLv3 组合分发无冲突。
  - Lottie、APNG4Android（awebpencoder）、AndroidX、Material Components、Kotlin Coroutines：均为 Apache-2.0。
  - libwebp：BSD-3-Clause，授权文本保留在其源码目录 `COPYING`。
- 依赖来源仓库：`google()`、`mavenCentral()`，外加一个阿里云 Maven 镜像（仅 `com.arthenica` 组，见 §5 第 3 条）。

## 4. 已备齐的提交资料（本分支内容）

| 资料 | 位置 |
| --- | --- |
| fastlane 英文文案（title / 短描述 / 长描述 / 更新日志模板） | `fastlane/metadata/android/en-US/` |
| fastlane 简中文案（同上） | `fastlane/metadata/android/zh-CN/` |
| fdroiddata metadata 草稿 | `docs/fdroid/io.github.midihl.wastickersimporter.yml` |
| 本清单 | `docs/fdroid/F-Droid提交资料与递交清单.md` |

- 截图：直接引用仓库已有截图，不另存副本——
  `docs/screenshots/library.png`、`editor.png`、`text.png`、`editor-landscape.png`、`settings.png`；
  图标：`docs/assets/sticker-studio-icon.png`。
  递交前需把截图复制到 `fastlane/metadata/android/en-US/images/phoneScreenshots/`（按 1.png、2.png… 编号）、
  图标复制为 `fastlane/metadata/android/en-US/images/icon.png`（二进制文件不便经 API 推送，故留在本地递交步骤里做），
  或在 fdroiddata MR 里以 `metadata/io.github.midihl.wastickersimporter/en-US/` 目录形式提供。
- 更新日志：已备 `changelogs/default.txt`（en-US / zh-CN）。F-Droid 正式要求按 versionCode 命名的
  `changelogs/<versionCode>.txt`（≤500 字符），待 versionCode 方案定案后把 default.txt 复制改名即可。

## 5. 递交前必须先解决/确认的事项（审计发现）

1. **versionCode 没有固定值（最重要）**：现在版本名写在 `gradle.properties`（3.3.0），但 versionCode 由 CI
   用 GitHub Actions 的运行序号注入（`-PVERSION_CODE=$VERSION_CODE`，`VERSION_CODE=${{ github.run_number }}`），
   源码树里默认为 1。F-Droid 要求每个版本的 versionCode 固定且可复现。建议：
   在 `app/build.gradle.kts` 里按 `主版本*10000 + 次版本*100 + 修订号` 由 versionName 推导 versionCode
   （3.3.0 → 30300），CI 不再注入或改用同一公式；metadata 草稿已按 30300 写并用 `gradleprops` 固定，
   **定案前不要递交**。
2. **ABI splits**：构建启用了 ABI 分包（armeabi-v7a / arm64-v8a / x86 / x86_64 + universal），且各包 versionCode 相同。
   F-Droid 每个 versionCode 只分发一个 APK。需在构建配方里二选一：为 F-Droid 构建关掉 splits（只出 universal），
   或让配方只取 universal 包。建议先用本地 `fdroid build` 实测一次再定。
3. **阿里云 Maven 镜像**：`settings.gradle.kts` 为 `com.arthenica`（FFmpeg-Kit）单独声明了
   `maven.aliyun.com` 镜像。审核员可能询问原因；答复口径：该构件在 Maven Central 的分发不稳定，
   镜像提供的是同一未修改构件，SHA256 已记录在 NOTICE（`a05fe92c…`）。若审核要求去掉镜像，
   备选方案是把 ffmpeg-kit 换成可从 Central 稳定获取的版本或 vendored 源码构建——属代码改动，另行评估。
4. **应用内自更新检查**：应用会检查 GitHub Releases 并引导用户去浏览器下载 APK。
   F-Droid 政策不允许应用绕过商店自行更新；审核时很可能被要求为 F-Droid 构建关闭该功能，
   或被打上 AntiFeature 标记。建议预备方案：加一个构建开关（如 `FDROID` 构建属性）在 F-Droid 构建中
   隐藏自更新入口。属代码改动，等确认后再做。
5. **可能的 AntiFeatures**：除第 4 条外，Telegram Bot API 属于非自由网络服务，
   审核可能给 `NonFreeNet` 标记；这只是商店页上的提示标签，不影响收录，接受即可。
6. **无专有依赖（已确认）**：依赖清单中没有 Google Play Services、Firebase、广告或统计 SDK，
   没有闭源二进制；`com.google.android.material` 是开源的 Material Components（Apache-2.0），不属于专有服务框架。

## 6. 递交步骤清单（确认后执行）

- [ ] 确认 §5 第 1、2 条方案，必要时先在 main 落地 versionCode 公式与 splits 处理
- [ ] 把 `fdroid-prep` 分支的 fastlane 文案合并进 main，并打好与 versionName 一致的版本标签（如 `v3.3.0` 已存在）
- [ ] 补齐 fastlane 图片：截图 → `images/phoneScreenshots/1.png…`，图标 → `images/icon.png`；
      更新日志 `changelogs/default.txt` → `changelogs/<versionCode>.txt`
- [ ] 本地（或 CI）跑一次 `fdroid lint` + `fdroid build io.github.midihl.wastickersimporter` 验证配方可构建
- [ ] 在 https://gitlab.com/fdroid/fdroiddata 注册/登录并 fork 仓库
- [ ] 把 metadata 草稿放为 `metadata/io.github.midihl.wastickersimporter.yml`，分支名用应用 ID
- [ ] 提 Merge Request：标题如 `New app: Sticker Studio`，正文写明应用简介、许可证（含 BSD 上游说明）、
      构建要点（NDK 版本、vendored libwebp、versionCode 处理方式）
- [ ] （可选、推荐）先在 F-Droid 论坛的 Requests For Packaging 或 fdroiddata 的 RFP issue 区登记，提高可见度
- [ ] 跟进审核意见：常见为 AntiFeatures 标记、配方修正、要求关闭自更新检查；逐项回复处理
- [ ] 合并后在 F-Droid 客户端核对商店页（描述、截图、许可证显示），并在本仓库 README 加 F-Droid 徽章

## 7. 预期与免责

- F-Droid 是否收录、何时通过由其审核团队决定，本资料只保证「按现行要求备齐、可直接递交」，不承诺结果。
- 审核周期通常为数周；期间保持标签与仓库可正常克隆构建即可。
