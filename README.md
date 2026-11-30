# 《译阅》YiYueReader

<p align="center">
  <b>纯本地 · 无广告 · 支持双接口兜底与角色词典的 Android 外文小说 AI 翻译阅读器</b>
</p>

<p align="center">
  <a href="https://github.com/1420208573/YiYueReader/releases/latest">
    <img src="https://img.shields.io/github/v/release/1420208573/YiYueReader?label=%E6%9C%80%E6%96%B0%E5%AE%89%E8%A3%85%E5%8C%85%E4%B8%8B%E8%BD%BD&color=2ea44f&style=for-the-badge" alt="Latest Release"/>
  </a>
  <a href="https://github.com/1420208573/YiYueReader/actions/workflows/build-apk.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/1420208573/YiYueReader/build-apk.yml?branch=main&label=%E4%BA%91%E7%AB%AF%E6%9E%84%E5%BB%BA&style=for-the-badge" alt="Build Status"/>
  </a>
  <a href="./LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-blue?style=for-the-badge" alt="MIT License"/>
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%20~%2015-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8.0-15"/>
</p>

---

**《译阅》（YiYueReader）** 是一款专为阅读英文、日文等外文网络小说打造的原生态 Android 阅读与 AI 实时翻译软件（适配至最新 **Android 15**，最低支持 Android 8.0）。

软件**全程运行在你的手机本地**，零后端服务器、无任何广告与追踪，不内置任何第三方书源内容。你只需填入自己的大模型 API Key（兼容 DeepSeek、硅基流动 SiliconFlow、OpenRouter、Google Gemini、OpenAI、Kimi、智谱 GLM 及任意 OpenAI 格式中转接口），即可将任意外文小说网页秒变排版考究的中文实体书体验。

---

## 📥 直接下载安装（普通用户推荐）

无需懂代码，直接在手机浏览器点击下方链接进入 **Releases** 页面，下载最新的 `.apk` 文件安装即可：

👉 **[点此前往 Releases 下载最新版 APK 安装包](https://github.com/1420208573/YiYueReader/releases/latest)**

---

## ✨ 核心功能亮点

### 1. 逛书与双模阅读（原网页直译 + 沉浸式精读）
- **干净内置浏览器**：默认无任何预设推广站点，内置广告弹窗拦截与夜间柔光暗色模式，完整保留各小说站点的登录 Cookie。支持从系统其他浏览器通过「分享 → 译阅」直接打开链接。
- **原网页双语直译**：不离开原网页，直接在每段外文下方流式插入中文译文，支持缓存复用免重复扣费。
- **全屏沉浸精读**：一键抽离网页杂讯进入原生阅读器，支持上下滚动与自适应字号的左右翻页、音量键翻页、五套护眼配色（跟随系统 / 清爽浅色 / 羊皮纸 / 柔和深灰 / 纯黑 OLED）、段首空两格、英文直引号自动美化为中文弯引号，并支持导入手机本地 `.ttf` / `.otf` 字体文件。
- **跨全网通用提取 + AI 自动修复适配**：内置通用启发式正文、书名与上下章识别引擎（支持 AO3、RoyalRoad、ScribbleHub、FanFiction、Syosetu 成为小说家吧、Kakuyomu、Pixiv、Wattpad 等主流站点及未知独立站）；遇到冷门特殊网页结构可一键触发 **「✨ AI 自动识别并优化此站提取」** 生成持久适配补丁。

### 2. 「主力 + 备用」双接口 AI 翻译引擎
- **防拒翻自动兜底**：日常使用高性价比主力接口（如 DeepSeek）；当个别段落遇到内容过滤、空回复、截断或超时，自动无缝切换至「备用兜底接口」（如 OpenRouter）补齐残余段落，不卡章、不断流。
- **视口优先与智能预加载**：支持流式逐句实时出字、「滑到哪先翻哪」，读到本章约 70% 时后台静默预抓取并预翻下一章，点“下一章”秒看熟肉。
- **锁屏后台批量翻译**：勾选多章或整书加入后台队列，基于 Android 14/15 `dataSync` 前台通知栏服务与分段防休眠锁，锁屏或切去其他应用时依然稳定持续翻译。
- **精细段落微调**：阅读时**轻点**任意中文段落可展开核对原文原句；**长按**段落可「单独重翻本段」、「强制用备用接口重翻」、「手动微调译文」或「修改译名并同步替换全书」。

### 3. 单书《世界观与人物口吻设定集》 + 新章双阶语境预读
- **单书可生长《世界观与人物口吻设定集》**：支持 AI 扫描前几章自动提炼本书【核心世界观背景 + 主要人物性格与说话口吻 + 整体行文基调】（也可随时手动编辑），每次翻译时顶在黄金系统提示词最前面；随后续章节推进发现新核心角色或新规则时自动浓缩生长（严格控长 ≤ 650 字，省 Token 不喧宾夺主）。
- **新章开翻前「双阶语境预读」**：在翻译新章节前（读到上一章 70% 时后台已静默预读缓存），AI 先通读整章提取非字面含义的**俚语、双关语、特定黑话**（如结合上下文识别 `"too blue"` 意为“精神枯竭/筋疲力竭”而非“太蓝”），你只需扫一眼勾选确认即可锁入本书专属词典（或仅本章临时生效），再启动整章精翻，彻底消灭跨段机翻感。
- **整词边界精准注入 & AI 书名汉化**：按当前分块动态匹配出场角色与黑话词条（内置脱敏摘要回退机制，避免敏感上下文拒答），并支持综合网页结构与正文自动识别外文原书名与中文译名。

### 4. 隐私安全、电子书导出与无损备份
- **硬件级密钥保险箱**：主力与备用 API Key 全程通过 `AndroidKeyStore`（AES-256-GCM）硬件加密保存在应用私有空间，界面不回显明文。
- **二楼私密书架 & 后台防窥**：在书架页轻拉检查连载更新；**继续用力深拉**震动后松手，经系统指纹 / 面部 / 锁屏密码验证即可进入隐身的「二楼私密书架」。开启防窥后切到多任务卡片自动高斯模糊遮挡画面。
- **标准 EPUB 3.0 / TXT 打包导出**：可将已译小说打包导出为带中文目录、可选「主要角色与译名对照表」扉页、内嵌防盗链章节插画的标准 `.epub` 或 `.txt` 电子书。
- **全量无损备份 & 防社死脱敏分享**：
  - **完整备份 / 恢复**：完整打包书架、章节目录与全部已译中文段落，换机恢复时无损合并，绝不冲掉已有译文。
  - **脱敏分享给书友**：仅导出「网站提取补丁」与「非私密书籍词典」（按作品网址自动跨设备配对），强制剥离 API Key、私密书架与浏览记录。
  - **未入书架缓存清理**：一键清理逛书时临时浏览产生的未收藏缓存，书架藏书译文永久安全保留。

---

## 🚀 三步快速上手

1. **配置翻译接口**：打开底部 **「任务与设置」** → 在「主力翻译接口」选择服务商预设（或自定义 OpenAI 兼容地址），填入你的 API Key，点击 **「测速连通」** 确认正常后点 **「保存配置」**（可选同时配置备用兜底接口）。
2. **打开小说网页**：切换到 **「逛书」** 标签，输入或粘贴任意外文小说章节网址（若站点需登录或确认年龄，直接在网页中点击完成即可）。
3. **开始中文阅读**：
   - 想保留原网页样式对照看：点底部 **「直译」**；
   - 想享受纯净中文书卷排版：点底部高亮的 **「精读」**，喜欢这本书再点 **「收书架」** 即可自动追踪阅读进度（精确到段落偏移像素）与连载更新！

---

## 🛠️ 自行编译与二次开发指南

### 环境要求
- **JDK 17**
- **Android SDK 35**（`minSdk = 26`，`targetSdk = 35`）
- **Kotlin 2.2 + Jetpack Compose + Material 3**

### 方式一：Fork 仓库使用 GitHub Actions 免费云端编译（零本地环境）
1. 点击本仓库右上角 **Fork** 到你自己的 GitHub 账号下。
2. 进入你仓库的 **Actions** 页面，选择 **`Build YiYue Android APK`** → 点击 **`Run workflow`** 即可自动编译生成签名版 APK（未配置自定义签名密钥时，工作流会自动生成临时签名以便直接安装测试）。
3. **（可选）固定你自己的正式签名密钥**（便于后续覆盖升级不丢数据）：
   在你 Fork 的仓库进入 `Settings` → `Secrets and variables` → `Actions` → `New repository secret`，添加以下 4 项：
   - `SIGNING_KEYSTORE_BASE64`：你的 `.jks` 密钥库文件经过 Base64 编码后的单行文本
   - `SIGNING_STORE_PASSWORD`：密钥库密码
   - `SIGNING_KEY_ALIAS`：密钥别名（Alias）
   - `SIGNING_KEY_PASSWORD`：密钥密码

### 方式二：本地 Android Studio / 命令行编译
```bash
git clone https://github.com/1420208573/YiYueReader.git
cd YiYueReader
# 若需使用自定义签名，可在根目录创建 keystore.properties（已被 .gitignore 忽略）：
# storeFile=your-release.jks
# storePassword=xxx
# keyAlias=xxx
# keyPassword=xxx
./gradlew assembleRelease
```
生成的 APK 位于 `app/build/outputs/apk/release/`。

### 项目核心目录结构
```text
app/src/main/
├── assets/js/yiyue_bridge.js        # WebView 注入桥：网页启发式正文提取、隐藏弹窗过滤与原地双语直译渲染
└── java/com/yiyue/reader/
    ├── domain/
    │   ├── model/                   # 统一领域模型（书籍、章节、词典、设置、账单、缓存统计）
    │   └── contract/                # 前后端解耦仓储接口与 AppContainer 依赖装配
    ├── backend/
    │   ├── db/                      # SQLite (WAL) 本地大容量数据库 + AndroidKeyStore 硬件加密保险箱
    │   ├── extractor/               # OkHttp + Jsoup 采集引擎、主流站点规则、跨全网书名/目录识别与 AI 规则自愈
    │   ├── translator/              # OpenAI 兼容 HTTP/SSE 流式客户端与主力/备用双路由并发翻译引擎
    │   ├── glossary/                # 角色与专有名词 AI 扫描、脱敏名词摘要回退与全书统一替换
    │   ├── exporter/                # 标准 EPUB 3.0（含内嵌防盗链插画与译名扉页）及 TXT 导出器
    │   ├── settings/                # 接口测速、用量账单核算、无损全量备份恢复与防社死脱敏分享
    │   └── worker/                  # Android 15 dataSync 前台通知栏锁屏批量翻译 Worker
    └── ui/                          # Jetpack Compose 界面（书架/二楼私密架、沉浸阅读器、持久逛书浏览器、词典、设置）
```

---

## ⚖️ 免责声明与开源协议

1. 本项目仅提供纯本地网页排版提取工具与用户自备大模型 API 客户端界面，**不内置、不存储、不分发任何小说作品内容或第三方 API 密钥**。用户通过内置浏览器访问的内容及调用第三方接口产生的行为由用户自行负责，请尊重原作者版权与目标站点服务条款。
2. 本项目基于 [MIT License](./LICENSE) 开源，欢迎提 Issue 反馈网页适配问题或提交 PR 共同完善。
