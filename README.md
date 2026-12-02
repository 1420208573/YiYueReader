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

### 1. 逛书与双模阅读（原网页直译 2.0 + 沉浸式精读）
- **干净内置浏览器**：默认无任何预设推广站点，内置 O(1) 域名级广告弹窗拦截与自动广告跳转拦截（可一键放行）、夜间柔光暗色模式、渲染崩溃自恢复与切后台省电暂停，完整保留各小说站点的登录 Cookie。支持从系统其他浏览器通过「分享 → 译阅」直接打开链接。
- **原网页双语直译 2.0**：不离开原网页，直接在每段外文下方以 120ms 打包 `requestAnimationFrame` 批量插入中文译文，支持**同页重复句去重免重复扣费**、**视口优先首屏先出字**、跨页防串台会话锁、无限滚动新增段落自动补译、列表与 Flex/Grid 布局保护及持久缓存秒渲染。
- **全屏沉浸精读**：一键秒开原生阅读器（目录与书名后台静默补全），支持上下滚动与 **Compose `TextMeasurer` 真实高度测量左右翻页**（全屏边缘点击精准翻页、切模式与流式翻译实时锚点不跳页）、音量键翻页、五套护眼配色（跟随系统 / 清爽浅色 / 羊皮纸 / 柔和深灰 / 纯黑 OLED）、段首空两格、弯引号美化及后台异步校验导入本地 `.ttf` / `.otf` 字体文件。
- **统一规则源通用提取 + AI 沙盒自愈**：前后端共用 `builtin_sites.json` 单一规则源，升级中日韩 2.5 倍等效字长打分、容器紧致度收缩（防误吞评论区）、日轻 `<ruby>` 智能义训保留、懒加载插画、同章多页自动拼接与 SPA 阶梯识别；冷门站点可一键触发 **「✨ AI 自动识别并优化此站提取」**，落库前自动在真实 DOM 沙盒试跑验证并支持一键回滚上一版。

### 2. 「主力 + 备用」双接口 AI 翻译引擎
- **防拒翻与防思考独白泄漏**：日常使用高性价比主力接口（如 DeepSeek）；自动拦截带段号拒翻并截断推理模型未闭合 `<think>` 思考过程；遇到内容过滤、空回复、截断或超时，自动无缝切换至「备用兜底接口」（如 OpenRouter）并校验补跑残余段落。
- **章节级单飞锁与智能预加载**：前台精读、70% 静默预加载与后台批量任务共享同一章节翻译任务，杜绝重复扣费；读到本章约 70% 时后台静默预抓取并预读/预翻下一章，点“下一章”秒看熟肉。
- **锁屏后台批量翻译**：勾选多章或整书加入后台队列，基于 Android 14/15 `dataSync` 前台通知栏服务、分段防休眠锁与独立游标断点续传，锁屏或切去其他应用时依然稳定持续翻译。
- **精细段落微调与安全全书改名**：阅读时**轻点**任意中文段落可展开核对原文原句；**长按**段落可「单独重翻本段（不打断整章翻译）」、「强制用备用接口重翻」、「手动微调译文」或「**安全版全书统一改译名**」（核对对应原文命中防误伤无关汉字、改前预览命中/跳过条数与例句、同步更新章节标题与设定集、支持一键撤销）。

### 3. 单书《世界观与人物口吻设定集》 + 新章双阶语境预读
- **单书可生长《世界观与人物口吻设定集》**：支持 AI 扫描前几章自动提炼本书【核心世界观背景 + 主要人物性格与说话口吻 + 整体行文基调】（也可随时手动编辑），每次翻译时顶在黄金系统提示词最前面；随后续章节推进自动浓缩生长（推荐 ≤ 650 字，保存与注入统一 800 字红线，离线合并严格保留核心设定不砍头）。
- **新章开翻前「双阶语境预读」**：在翻译新章节前（读到上一章 70% 时后台已静默预读并持久化入库、请求自动去重不重复扣费），AI 先通读整章提取非字面含义的**俚语、双关语、特定黑话**（如结合上下文识别 `"too blue"` 意为“精神枯竭/筋疲力竭”而非“太蓝”），你只需扫一眼勾选确认即可锁入本书专属词典（或仅本章临时生效），再启动整章精翻，彻底消灭跨段机翻感。
- **整词边界精准注入 & AI 书名汉化**：内置词典正则缓存与英文词尾变形匹配，按优先级动态注入出场角色与黑话词条，并支持综合网页结构与正文自动识别外文原书名与中文译名。

### 4. 隐私安全、流式大书导出与原子无损备份
- **硬件级密钥保险箱与防泄露**：主力与备用 API Key 全程通过 `AndroidKeyStore`（AES-256-GCM）硬件加密保存（解密偶发异常保护原密文不被清空、日志自动脱敏），图片加载严格按同主域隔离 Cookie 防跨站泄露；内置自动脱敏的本地崩溃诊断日志方便排障。
- **二楼私密书架 & 全版本防窥**：在书架页轻拉检查连载更新；**继续用力深拉**震动后松手，经系统指纹 / 面部 / 锁屏密码验证即可进入隐身的「二楼私密书架」，**退出或切后台立即自动锁回一楼**。全覆盖 Android 8~15 多任务后台防窥遮罩，通知栏、任务队列与费用账单均对私密书自动隐身脱敏。
- **全链路流式 EPUB 3.0 / TXT 打包导出**：逐章读库写入、插画逐张下载即写 ZIP 并立刻释放内存，千章图文大书零闪退；补齐标准 EPUB 3.0 规范时间戳与 XML 非法控制字符清理，带中文目录与可选「主要角色与译名对照表」扉页。
- **流式原子无损备份 & 防社死脱敏分享**：
  - **完整备份 / 恢复**：基于 `JsonWriter` / `JsonReader` 全链路流式导出导入并包裹在**单一数据库事务**内（损坏或中断自动整库回滚），换机恢复时核对原文一致无损合并，绝不冲掉已有译文。
  - **脱敏分享给书友**：仅导出公开书架书籍对应的「网站提取补丁」、「世界观设定」与「词典」，强制剥离 API Key、私密书架、私密站点补丁及未收藏临时浏览记录。
  - **R8 极致瘦身**：Release 包启用精准 R8 代码与资源压缩，安装包仅约 **2.9 MB**，并内置单元测试与正式发版签名门禁。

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
app/src/
├── main/
│   ├── assets/
│   │   ├── js/yiyue_bridge.js       # WebView 注入桥 v1.4：启发式正文提取、沙盒试跑与直译 2.0 批量渲染
│   │   └── rules/builtin_sites.json # 13+ 主流外文小说站单一规则源（前后端共用）
│   └── java/com/yiyue/reader/
│       ├── domain/
│       │   ├── model/               # 统一领域模型（书籍、章节、词典、安全改名预览/结果、设置、账单）
│       │   └── contract/            # 前后端解耦仓储接口与 AppContainer 依赖装配
│       ├── backend/
│       │   ├── db/                  # SQLite (WAL) v8 索引数据库 + 安全改名快照 + AndroidKeyStore 加密保险箱
│       │   ├── net/                 # 全局共享 OkHttp 连接池、跨站 Cookie 隔离与脱敏本地崩溃日志
│       │   ├── extractor/           # OkHttp + Jsoup 采集引擎、多语言打分、同章多页拼接与 AI 沙盒自愈
│       │   ├── translator/          # OpenAI 兼容 HTTP/SSE 流式客户端与章节级单飞双路由并发翻译引擎
│       │   ├── glossary/            # 设定集演化、预读去重持久化、安全全书改名与一键撤销
│       │   ├── exporter/            # 全链路流式标准 EPUB 3.0（含内嵌防盗链插画与译名扉页）及 TXT 导出器
│       │   ├── settings/            # 接口测速、用量账单、流式原子全量备份恢复与防社死脱敏分享
│       │   └── worker/              # Android 15 dataSync 前台通知栏锁屏批量翻译 Worker（独立游标续传）
│       └── ui/                      # Jetpack Compose 界面与 ViewModel（书架/二楼私密架、真测量分页精读、逛书、词典、设置）
└── test/                            # 核心 JVM 单元测试（站点规则、跨站隔离、脱敏日志、拒翻/思考标签、中文排版）
```

---

## ⚖️ 免责声明与开源协议

1. 本项目仅提供纯本地网页排版提取工具与用户自备大模型 API 客户端界面，**不内置、不存储、不分发任何小说作品内容或第三方 API 密钥**。用户通过内置浏览器访问的内容及调用第三方接口产生的行为由用户自行负责，请尊重原作者版权与目标站点服务条款。
2. 本项目基于 [MIT License](./LICENSE) 开源，欢迎提 Issue 反馈网页适配问题或提交 PR 共同完善。
