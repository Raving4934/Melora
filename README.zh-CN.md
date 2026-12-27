<div align="center">

<img src="apps/web/public/favicon.svg" alt="Melora Logo" width="88" height="88" />

# 乐屿 · Melora

自托管音乐流媒体服务与独立 Android 本地音乐播放器

[![Android](https://img.shields.io/badge/Android-v0.3.3-3567e8?style=flat-square)](https://github.com/Raving4934/Melora/releases/tag/android-v0.3.3)
[![Web / NAS](https://img.shields.io/badge/Web%20%2F%20NAS-v0.1.7-3567e8?style=flat-square)](https://github.com/Raving4934/Melora/releases/tag/v0.1.7)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/Raving4934/Melora/releases)
[![Platform](https://img.shields.io/badge/Platform-Android%20%7C%20Web%20%7C%20Docker%20%7C%20fnOS-blue?style=flat-square)](packaging/fpk)
[![Architecture](https://img.shields.io/badge/Design-Neutral%20Architecture-059669?style=flat-square)](DISCLAIMER.md)
[![React](https://img.shields.io/badge/React-19-61DAFB?style=flat-square&logo=react&logoColor=black)](apps/web)
[![Go](https://img.shields.io/badge/Go-1.27-00ADD8?style=flat-square&logo=go&logoColor=white)](apps/server)
[![License](https://img.shields.io/badge/License-Non--Commercial-blue?style=flat-square)](LICENSE)

<p align="center">
  <a href="README.md">English Documentation</a>
  ·
  <a href="LICENSE">开源许可证</a>
  ·
  <a href="DISCLAIMER.md">免责声明与技术中立</a>
</p>

</div>

---

## 📖 项目简介

**乐屿（Melora）** 是一套面向个人与家庭的音乐播放与媒体管理系统。项目包含两个独立的组成部分：

- **Android 客户端**：原生应用，可直接作为本地音乐播放器使用，支持完全离线播放；
- **Web / NAS 服务端**：基于 Go 与 React，便于在私有 NAS（如飞牛 fnOS）或服务器上搭建自托管音乐流媒体服务。

### 基本设计原则

1. **不包含版权媒体与内置解析**：本仓库公开的源代码及发布包不含任何受版权保护的音频文件，也不内置针对任何商业音乐平台的抓取或破解逻辑；
2. **两端彼此独立**：Android 客户端完全独立运行，无需搭建服务端；
3. **支持标准扩展**：提供受限的 JavaScript 沙箱环境，支持用户按需导入兼容 LX 规范的第三方音源扩展脚本。

---

## 📱 界面预览

<p align="center">
  <img src="assets/screenshots/preview-screens.jpg" alt="主要界面与功能概览" width="100%" />
</p>

<p align="center">
  <img src="assets/screenshots/preview-player.jpg" alt="播放界面与逐字时序歌词" width="100%" />
</p>

---

## 🌟 主要功能

### 📱 Android 客户端
- **本地播放**：MP3、FLAC、AAC、Vorbis、Opus 等沿用 Media3 和系统解码器。可定位的本地文件另支持 APE、ALAC、WMA、DSF 和 DFF，DSD 转为 PCM 播放。扩展解码仅用于本地音频，不接管网络流。
- **本地音乐管理**：支持扫描手机本地音频文件、过滤短音频与提示音，读取歌曲标签和内嵌封面。
- **内嵌歌词**：支持在 MP3、FLAC、常规 M4A/MP4、单流 Ogg Vorbis/Opus、APE（APEv2）、标准 RIFF/WAV、WMA（ASF）和 DSF 中读写 LRC 和 TTML。播放页确认写入后，当前曲目会等到切歌或清空队列再写入。分片 MP4、串接或多流 Ogg、RF64 和 DFF 暂不支持写入。
- **CUE 分轨**：把 `.cue` 和它的 `FILE` 行指向的音频放在同一目录，授权该目录后重新扫描。每个 `TRACK … AUDIO` 的 `INDEX 01` 是起点，最后一轨播到该文件结束。各轨可独立入队和收藏，整轨歌词按时间切分。分轨共用原音频，无法单独删除源文件或写入歌词。请保留原始音频和 CUE 文件。
- **播放与界面**：基于 Jetpack Compose 开发，支持封面/黑胶播放页、双语滚动歌词、桌面浮窗歌词，以及系统通知栏和锁屏媒体控制；
- **原生时序歌词**：全屏与 mini 共用渲染器，支持增强 LRC、Apple/AMLL 风格 TTML 的逐词填充、翻译/音译、对唱元数据及背景人声，按页面设置统一对齐。全屏采用中性黑白灰字内填充，手动浏览后约 3 秒恢复弹性跟随。普通 LRC 默认按行高亮，可在播放设置中开启模拟逐字。
- **本地歌词来源**：自动模式为 `歌曲.flac` 依次查找同目录的同名 TTML、YRC、QRC、KRC、LRC，再尝试内嵌歌词和在线匹配。YRC、QRC、KRC 支持明文时序，遇到加密文件会跳过。系统媒体库可能无权读取文本文件，建议在本地音乐设置中授权歌曲所在文件夹，增删外挂歌词后重新扫描。手选「内嵌」或「匹配逐字」优先于自动模式。
- **音源与搜索**：支持导入自定义扩展脚本（兼容 LX 规范），在本地 QuickJS 沙箱中执行；支持多源并发搜索与流式结果展示。

### 🖥️ Web / NAS 服务端
- **轻量后端**：基于 Go 开发，资源占用低，内置服务端请求安全检查（防 SSRF）；
- **现代化前端**：基于 React 19 + TypeScript 开发，适配桌面端大屏与移动端浏览器；
- **多种部署方式**：提供飞牛私有云 (fnOS) 的 `.fpk` 安装包，以及标准的 Docker / Docker Compose 部署方案；
- **独立扩展沙箱**：在独立工作进程中运行用户导入的音源扩展脚本，供家庭内网或远程串流使用。

---

## 📊 双端形态对比

| 对比项 | 📱 Android 客户端 | 🖥️ Web / NAS 服务端 |
| :--- | :--- | :--- |
| **支持环境** | Android 8.0+（仅 `arm64-v8a`） | Linux / 飞牛 fnOS / Docker 等私有云环境 |
| **技术栈** | Kotlin + Jetpack Compose + Media3 | Go + SQLite + React 19 + TypeScript |
| **运行依赖** | **完全独立**（本地安装即用，无需服务器） | **私有部署**（部署后通过浏览器访问） |
| **音频引擎** | Android Media3 原生媒体框架 | 浏览器 Web Audio / HTML5 Audio |
| **标签与元数据** | 读取与解析本地音频内嵌标签及封面 | 导出音频时写入 ID3v2 / Vorbis 元数据 |
| **扩展运行环境** | 本地集成 QuickJS 沙箱 | 服务端独立 Worker 子进程沙箱 |

---

## 📌 音源配置与使用说明

1. **无音源时的功能**：
   - 未导入任何音源时，仍可正常使用本地播放、查看歌单元数据与排行榜等基础功能；
   - 在线试听与下载需要进入 **设置 → 自定义源** 手动导入并启用第三方脚本。
2. **中立性与版权边界**：
   - 本项目不提供、不维护、不打包任何特定商业平台的音源解析脚本；
   - 运行时展示的远程封面、歌词或用户下载的文件均由用户配置的脚本或外部服务返回，不代表发行包内置了曲库。
3. **音质显示说明**：
   - 音质标识（如 HR、SQ、HQ、128K）基于脚本返回与实际音频流情况展示；标称 HR 不代表所有音轨均为真正的 24-bit 高解析音频。
4. **演示模式说明**：
   - 演示模式需显式配置环境变量 `MELORA_DEMO_MODE=1` 开启，未配置音源不会自动切换为演示模式。
5. **发布通道与升级说明**：
   - Android 与 Web/NAS 使用独立版本标签；当前 Android 基准为 `android-v0.3.3`，Web/NAS 基准为 `v0.1.7`；
   - Android 正式签名保持不变，`versionCode` 已升至 `33`。可直接覆盖安装新版 APK，无需卸载或清空数据。

---

## 🚀 快速上手

### 📱 Android 客户端

1. **下载安装**：前往 [GitHub Releases](https://github.com/Raving4934/Melora/releases) 下载 `melora-android-v0.3.3-arm64-v8a.apk` 并安装。
2. **播放本地音乐**：打开应用进入“本地歌曲”，授予存储权限或点击“扫描媒体库”，即可直接离线播放。
3. **导入音源扩展**：如需在线功能，可在 **设置 → 自定义源** 中导入兼容 LX 规范的 `.js` 脚本。

---

### 🖥️ Web / NAS 服务端部署

#### 方案 A：飞牛私有云 (fnOS) 一键安装（推荐）

1. 前往 [GitHub Releases](https://github.com/Raving4934/Melora/releases) 下载对应架构的安装包：
   - x86-64 设备：`melora-0.1.7-linux-amd64.fpk`
   - ARM64 设备：`melora-0.1.7-linux-arm64.fpk`
2. 打开飞牛桌面端，进入 **应用中心** → **手动安装**，上传 `.fpk` 文件完成安装。
3. 在飞牛的**应用设置 → 可访问文件**中为乐屿添加音乐目录。读取权限支持浏览、播放和下载副本，从 NAS 删除歌曲需要写入权限。若乐屿尚未显示新授权的目录，在飞牛应用中心重启乐屿即可。
4. 打开乐屿的**设置 → 本地音乐**，开启本地音乐并从已授权目录中选择音乐文件夹。可分别排除时长小于 60 秒或体积小于 1 MiB 的音频。关闭本地音乐会隐藏侧栏的**本地歌曲**入口，歌曲文件会保留。升级时仍有权限访问的旧目录会自动迁移。
5. 如需服务器下载，在飞牛为乐屿授予下载目录的写入权限，再在乐屿的**设置 → 下载**中选择保存目录。

飞牛版仅限管理员使用，管理员共用已有曲库和记录。fnOS 1.2.0401 及以上的桌面宿主、飞牛 App 1.34.0 及以上支持在乐屿的音乐目录选择器中打开**飞牛应用设置**。在「可访问文件」中授权后，回到选择器刷新列表。自动外观跟随飞牛主题。App 1.36.0 起，乐屿使用自己的顶栏，右上角保留飞牛菜单。旧版和独立浏览器仍可按上面的步骤选择目录。

在飞牛文件管理器中用乐屿打开歌曲时，文件必须在当前授权曲库内并符合扫描条件。若系统限制自动播放，点一次播放即可。歌曲菜单中的文件详情由飞牛显示。

##### 飞牛手机 App 内的已知问题

在飞牛手机 App 内打开乐屿 FPK 版时，部分设备可能出现以下问题。目前尚无可靠的解决方案。

1. **屏幕自动旋转**　即使已关闭手机系统的自动旋转，乐屿页面仍可能随手机方向切换横竖屏。
2. **后台停播**　在类原生 Android 及部分其他系统上，将飞牛 App 切到后台后，播放可能在几十秒后停止。回到前台时，播放可能自动恢复。
3. **深色播放页边缘缺失**　在深色模式下打开播放页时，页面边缘可能缺少少量像素，露出细窄的空白边。

#### 方案 B：Docker Compose 部署

适用于群晖、威联通、TrueNAS、Unraid 或通用 Linux 服务器：

```bash
# 1. 复制环境变量示例文件
cp deploy/.env.example .env

# 2. 编辑 .env 设置管理员密码（建议 8 位以上）
# MELORA_ADMIN_PASSWORD=your_secure_password

# 3. 拉取镜像并启动服务
docker compose pull
docker compose up -d
```

服务默认监听 `127.0.0.1:3780`。生产环境建议通过 Nginx、Caddy 等反向代理配置 HTTPS。

默认使用浏览器下载。使用支持服务器下载的镜像时，先在宿主机创建供容器用户（UID `10001`）写入的专用目录，再取消 `docker-compose.yml` 中 `/srv/melora-downloads:/downloads` 挂载和 `MELORA_DOWNLOAD_ROOT: /downloads` 的注释。重新执行 `docker compose up -d` 后，在乐屿设置中选择**服务器下载**，并选定保存目录。

使用本地音乐时，取消 `docker-compose.yml` 中 `MELORA_MUSIC_ROOT: /music` 和单独的 `/music` 绑定挂载注释，把示例宿主机路径 `/srv/melora-music` 改为 UID `10001` 可读取的已有目录，然后执行 `docker compose up -d`。可在乐屿的**设置 → 本地音乐**管理目录和过滤条件。只读（`ro`）挂载支持浏览、播放和下载到浏览器。需要从宿主机删除歌曲文件时，可将 `read_only` 设置为 `false` 使用读写（`rw`）挂载，并给 UID `10001` 授予文件所在目录的写入权限。

### Web 与飞牛版的数据保存

访问同一台乐屿服务器的浏览器共享收藏、歌单、播放队列和每本有声书的最近断点，无需配置 WebDAV。升级后请先在原浏览器或飞牛 App 里联网打开一次乐屿，让已有的歌手、专辑收藏和听书断点写入资料库，再清理站点数据。

主题、封面样式、音质徽标、歌词字号和排版、启动后自动播放、音量及音频传输方式由各浏览器独立保存。默认首页、逐字歌词和模拟逐字等功能开关随资料库共享。

通过普通公网链接导入音源后，可以在同一服务器的其他浏览器中检查更新。旧链接需先在原浏览器点一次 **检查更新**，验证版本相同或确认安装新版后才会保存到服务器。带查询参数的链接只在当前页面使用。

### 导入和更新在线歌单

在 **我的列表 → 导入在线歌单** 粘贴酷我、酷狗、网易云音乐、QQ 音乐或咪咕音乐的公开歌单链接或分享文字，也可以直接从在线歌单详情导入。先预览，再保存到自己的歌单。已导入过同一来源时，可更新已有歌单或另存为副本。每张歌单最多 10,000 首，导入仅保存歌曲信息。

在歌单详情点 **从原歌单更新** 可先核对增减。更新保留手动添加的歌曲，不会重新加入手动移除的歌曲。平台仅返回部分内容时，乐屿会提示，并保留已有歌曲和顺序。**设置 → 同步与备份 → 自动更新在线歌单** 默认关闭。开启后，服务器约每 24 小时检查一次，浏览器无需保持打开。

### 用 WebDAV 与安卓同步记录

在 Web 的 **设置 → 同步与备份 → WebDAV 同步** 中，填写与安卓相同的服务器根地址、账号和子文件夹（默认 `Melora`）。保存后打开 **同步我的记录**。乐屿会自动使用子文件夹下的 `records/`，无需在地址里再填一次。

飞牛和网络部署请使用服务器能访问的公网 HTTPS WebDAV 地址。只有独立服务绑定回环地址并从本机访问时，才可使用局域网地址。测试连接会检查根目录是否可读，实际同步还需要在所选子文件夹下创建和写入 `records/` 的权限。

服务运行期间，关闭网页后仍会同步收藏、歌单、最近播放和听书断点。服务器启动或开启同步时立即检查，平时约每两分钟一次，本地记录变化后约 15 秒同步。关闭开关后仍可点 **立即同步**。删除整张歌单不会删除安卓端的歌单，音频文件不参与同步。对于已同步过且来源相同的导入歌单，成员和顺序变动可双向同步。双方同时改动时会保留各自的版本。

如果旧网页只在本地删过歌曲收藏或歌单，云端仍保留的条目可能在首次合并时重新出现。

---

## 🛡️ 安全机制与沙箱边界

为了降低第三方脚本的安全风险，乐屿在客户端与服务端均提供了限制运行环境：

- **系统权限隔离**：脚本无法直接访问宿主操作系统的文件系统、环境变量、命令行终端或原生 Socket；
- **网络访问受限**：脚本仅能通过宿主提供的 HTTP 桥发起请求。Web/NAS 服务端对目标地址和重定向进行安全检查，拦截针对本地局域网（SSRF）的非法请求；
- **执行边界提示**：Web/NAS 的脚本在受限子进程中执行；Android 端的网络桥对请求耗时与响应大小做了上限限制。请务必仅导入来源可信的脚本。

---

## 📁 仓库目录结构

```
.
├── android/                 # Android 客户端源码 (Kotlin + Jetpack Compose)
│   ├── app/                 # 应用主工程 (界面、播放逻辑、Media3 适配)
│   └── quickjs-android/     # QuickJS 原生 C++ 绑定模块
├── apps/
│   ├── server/              # 服务端源码 (Go)
│   └── web/                 # Web 前端源码 (React 19 + TypeScript + Vite)
├── packaging/
│   └── fpk/                 # 飞牛私有云 (fnOS) 打包配置与资源
├── deploy/                  # Docker 与 Docker Compose 部署配置文件
└── docs/                    # 详细架构与规范技术文档
```

---

## 🛠️ 从源码构建

### Web 与服务端构建

构建工具链：Node.js 26.15.1、Go 1.27.5。Go 模块保留最低 1.26 要求，`go.mod` 已声明推荐工具链。

```bash
# 编译前端
npm ci
npm run build

# 编译 Go 服务端 (位于 apps/server)
cd apps/server
go build -o melora-server ./cmd/melora
```

### Android 客户端构建

- 在 Linux x86-64 上使用 JDK 17 和 `android/app/build.gradle.kts` 指定的 Android SDK、NDK。播放 DSP 使用 Rust 1.88 及以上版本，执行 `rustup target add aarch64-linux-android`，x86_64 调试包另需 `x86_64-linux-android`。构建扩展解码库需要 Bash、curl、GNU Make、XZ、GNU coreutils 和 flock。首次构建会下载并校验 FFmpeg 源码，离线预置和重编步骤见[音频库说明](android/tools/audio/README.md)。
- 编译 Debug 版本：
  ```bash
  cd android
  ./gradlew :app:assembleDebug
  ```
  > **说明**：Debug 与 Release 版本使用不同的包名以方便并存测试。正式打包签名通过环境变量（`MELORA_KEYSTORE_PATH`、`MELORA_KEYSTORE_PASSWORD`、`MELORA_KEY_ALIAS`、`MELORA_KEY_PASSWORD`）注入，请勿在仓库中硬编码或提交密钥文件。

---

## 💖 致谢与开源参考

- [lyswhut/lx-music-desktop](https://github.com/lyswhut/lx-music-desktop)：本项目的部分目录数据结构与音源扩展协议兼容自落雪音乐（基于 Apache-2.0 许可证开源），感谢原作者及社区的探索与贡献。
- <a href="https://linux.do" target="_blank"><img src="https://cdn3.ldstatic.com/original/4X/d/1/4/d146c68151340881c884d95e0da4acdf369258c6.png" alt="LINUX.DO" height="24" /></a>：一个友好的技术社区。

---

## ⚖️ 技术中立与免责声明

1. **学习与个人用途**：本项目为技术探索与个人媒体管理开源项目，定位为通用的音频播放工具与私有流媒体服务；
2. **不含版权内容**：公开代码仓库与预编译发布包均不包含、不托管、不分发任何受版权保护的音乐音频、歌词及商业素材；
3. **非商业许可约束**：本仓库遵循专用非商业开源许可证（[LICENSE](LICENSE)）。严禁将本项目用于任何商业牟利、付费打包或捆绑商业破解源；
4. **权利保护与处理**：若任何版权方认为本项目内容存在侵权情形，请查阅完整声明并联系我们，我们将在核实后及时响应处理；
5. 完整法律条款与权责边界请参阅根目录下的 **[DISCLAIMER.md](DISCLAIMER.md)**。

---

<div align="center">
  <sub>Made with passion for music lovers.</sub>
</div>
