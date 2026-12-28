<div align="center">

<img src="apps/web/public/favicon.svg" alt="Melora Logo" width="88" height="88" />

# 乐屿 · Melora

用 Android 播放本地音乐、收听有声书，或把音乐库放到 NAS 上，用浏览器播放。

[![Android](https://img.shields.io/badge/Android-v0.3.3-3567e8?style=flat-square)](https://github.com/Raving4934/Melora/releases/tag/android-v0.3.3)
[![Web / NAS](https://img.shields.io/badge/Web%20%2F%20NAS-v0.1.7-3567e8?style=flat-square)](https://github.com/Raving4934/Melora/releases/tag/v0.1.7)
[![License](https://img.shields.io/badge/License-Non--Commercial-blue?style=flat-square)](LICENSE)

[English](README.md) · [Android](#android) · [Hi-Fi](#hi-fi-与音频输出) · [飞牛](#飞牛-fnos) · [Docker](#docker-compose) · [WebDAV](#用-webdav-与安卓同步记录) · [源码构建](#从源码构建) · [更新记录](CHANGELOG.md)

</div>

## 选择版本

| 使用场景 | 下载与安装 | 运行环境 |
| --- | --- | --- |
| 在手机或平板上播放本地音乐 | [Android 0.3.3](https://github.com/Raving4934/Melora/releases/tag/android-v0.3.3) | Android 8.0 及以上，ARM64 |
| 在飞牛应用中心安装 | [Web / NAS 0.1.7 · FPK](https://github.com/Raving4934/Melora/releases/tag/v0.1.7) | fnOS，x86-64 或 ARM64 |
| 自行部署网页播放器 | [Web / NAS 0.1.7 · Docker](#docker-compose) | Linux 主机，Docker Compose |

两端独立安装、分别发布。**Android 离线播放无需服务器或音源脚本。** 同时使用两端时，可通过 WebDAV 同步收藏、歌单、最近播放和听书进度。音频文件保留在各自设备上。

## 界面预览

Android 主要页面与播放器。截图仅供参考，功能以对应版本为准。

<p align="center">
  <img src="assets/screenshots/preview-screens.jpg" alt="搜索、排行、发现、歌单、听书、本地歌曲、我的列表与设置" width="100%" />
</p>

<p align="center">
  <img src="assets/screenshots/preview-player.jpg" alt="播放界面与逐字时序歌词" width="100%" />
</p>

## Android

1. 下载并安装 `melora-android-v0.3.3-arm64-v8a.apk`。使用相同签名的旧版可直接升级。
2. 打开 **设置 → 本地歌曲**，点 **开始扫描** 并按提示授权。也可以只授权指定的音乐文件夹。扫描完成后到 **本地歌曲** 播放。
3. 如需在线播放或下载歌曲，在 **设置 → 自定义源** 导入并启用可信的 LX 兼容 `.js` 脚本。

### 曲库与播放

- **本地曲库**　扫描时可过滤短音频，识别封面和 CUE 分轨。从歌曲菜单进入 **编辑歌曲信息**，可修改标签、封面和歌词。自动信息补全默认关闭。开启后，补全结果默认只保存到曲库，写回文件需另行授权。
- **搜索与收藏**　可同时搜索多个平台，结果陆续显示。支持收藏单曲、专辑、歌手和有声书，也可以导入在线歌单。
- **分享歌曲**　在歌曲菜单中调用系统分享。本地歌曲分享音频文件，受支持的在线歌曲分享原平台链接。
- **播放与听书**　支持沉浸播放、桌面歌词、锁屏控制和听书断点续播。竖屏可切换到底部导航，横屏和宽屏保留侧栏。
- **封面样式**　长按播放页封面，可选择方形、圆形、黑胶，或随音乐律动的「流体光晕」「液态星球」。
- **逐字歌词**　全屏与迷你歌词支持增强 LRC 和 Apple / AMLL 风格 TTML，可显示翻译、音译、对唱和背景人声。普通 LRC 默认按行高亮，可在播放设置中开启模拟逐字。
- **长亮护屏**　开启保持屏幕唤醒后，仅全屏播放页保持常亮。默认静置 3 分钟后渐暗并隐藏状态栏，轻触恢复。墨水屏模式下不启用护屏。

<details>
<summary>支持的音频格式、CUE 分轨与歌词读写</summary>

支持 MP3、AAC、FLAC、Vorbis、Opus 等格式。可定位的本地文件还支持 APE、ALAC、WMA、DSF 和 DFF。DSD 默认转为 PCM 播放。

- **CUE 分轨**　把 `.cue` 和它的 `FILE` 行指向的音频放在同一目录，授权该目录后重新扫描。每个 `TRACK … AUDIO` 的 `INDEX 01` 是起点，最后一轨播到该文件结束。各轨可独立入队和收藏，整轨歌词按时间切分。分轨共用原音频，无法单独删除源文件或写入歌词。请保留原始音频和 CUE 文件。
- **本地歌词来源**　自动模式依次查找同目录的同名 TTML、YRC、QRC、KRC、LRC，再尝试内嵌歌词和在线匹配。YRC、QRC、KRC 支持明文时序，遇到加密文件会跳过。系统媒体库可能无权读取文本文件，建议在 **设置 → 本地歌曲** 授权歌曲所在文件夹，增删外挂歌词后重新扫描。手选「内嵌」或「匹配逐字」优先于自动模式。
- **内嵌歌词**　支持在 MP3、FLAC、常规 M4A/MP4、单流 Ogg Vorbis/Opus、APE（APEv2）、标准 RIFF/WAV、WMA（ASF）和 DSF 中读写 LRC 和 TTML。播放页确认写入后，当前曲目会等到切歌或清空队列再写入。分片 MP4、串接或多流 Ogg、RF64 和 DFF 暂不支持写入。

</details>

### 续播、定位与缓存

- **播放恢复**　网络中断或播放地址失效时，播放器尝试从原进度恢复播放。开启自动换源后，还可尝试其他音源。
- **长音频定位**　在 Android 8.1 及以上播放 30 分钟或更长的本地 MP3 时，乐屿会在确认文件未变更后复用定位索引。首次远距离拖动仍可能需要扫描。
- **磁盘缓存**　音频、封面、歌词和页面数据共用总额度。其他类型未用完的空间可供音频使用。

### Hi-Fi 与音频输出

在全屏播放器中打开 **信息 → 播放音质**，可查看音频信号链，包括音源格式、音频处理、提交给系统或 USB 的格式和播放设备。

HR、SQ 等徽标表示音源档位。想知道耳机收到的格式，还要看输出方式。比如蓝牙传输可能再次编码，Android 提供编码信息时可在信号链中查看。

| 想做什么 | 操作与限制 |
| --- | --- |
| 调整音色 | 打开 **声学调音**，选择音色预设、调节十段手动均衡器或开启现场大厅。 |
| 通过系统连接 USB DAC | Android 14 及以上可在支持的设备上请求首选 USB 格式。系统接受首选格式后仍可能混音，可在信号链中确认是否进入「USB 位完美模式」。 |
| 启用 USB 独占直出 | 在信号链中授权兼容的 DAC。独占输出绕过系统混音，音效、变速或软件音量仍可能改变采样数据。 |
| 播放原生 DSD 或 DoP | 需要独占 USB、兼容的双声道曲目和 DAC。每次连接仅确认 DAC 明确支持的 DSD 规格。变速、开启音效或软件衰减时会回退到 PCM。 |

## Web / NAS

浏览器通过 HTML5 Audio 播放，曲库由服务器管理。飞牛与 Docker 任选一种部署。网页演示模式需显式设置 `MELORA_DEMO_MODE=1`，未配置音源时不会自动开启。

### 飞牛 fnOS

1. 从 [Web / NAS 0.1.7](https://github.com/Raving4934/Melora/releases/tag/v0.1.7) 下载与处理器匹配的安装包。
   - x86-64 选 `melora-0.1.7-linux-amd64.fpk`
   - ARM64 选 `melora-0.1.7-linux-arm64.fpk`
2. 打开飞牛桌面端，进入 **应用中心** → **手动安装**，上传 `.fpk` 文件完成安装。
3. 在飞牛的**应用设置 → 可访问文件**中为乐屿添加音乐目录。读取权限支持浏览、播放和下载副本，从 NAS 删除歌曲需要写入权限。若乐屿尚未显示新授权的目录，在飞牛应用中心重启乐屿即可。
4. 打开乐屿的**设置 → 本地音乐**，开启本地音乐并从已授权目录中选择音乐文件夹。可分别排除时长小于 60 秒或体积小于 1 MiB 的音频。关闭本地音乐会隐藏侧栏的**本地歌曲**入口，歌曲文件会保留。升级时仍有权限访问的旧目录会自动迁移。
5. 如需服务器下载，在飞牛为乐屿授予下载目录的写入权限，再在乐屿的**设置 → 下载**中选择保存目录。

飞牛版仅限管理员使用，管理员共用已有曲库和记录。fnOS 1.2.0401 及以上的桌面宿主、飞牛 App 1.34.0 及以上支持在乐屿的音乐目录选择器中打开**飞牛应用设置**。在「可访问文件」中授权后，回到选择器刷新列表。自动外观跟随飞牛主题。App 1.36.0 起，乐屿使用自己的顶栏，右上角保留飞牛菜单。旧版和独立浏览器仍可按上面的步骤选择目录。

在飞牛文件管理器中用乐屿打开歌曲时，文件必须在当前授权曲库内并符合扫描条件。若系统限制自动播放，点一次播放即可。歌曲菜单中的文件详情由飞牛显示。

<details>
<summary>飞牛手机 App 内的已知问题</summary>

在飞牛手机 App 内打开乐屿 FPK 版时，部分设备可能出现以下问题。目前尚无可靠的解决方案。

1. **屏幕自动旋转**　即使已关闭手机系统的自动旋转，乐屿页面仍可能随手机方向切换横竖屏。
2. **后台停播**　在类原生 Android 及部分其他系统上，将飞牛 App 切到后台后，播放可能在几十秒后停止。回到前台时，播放可能自动恢复。
3. **深色播放页边缘缺失**　在深色模式下打开播放页时，页面边缘可能缺少少量像素，露出细窄的空白边。

</details>

### Docker Compose

从 [Web / NAS 0.1.7](https://github.com/Raving4934/Melora/releases/tag/v0.1.7) 下载 `docker-compose.yml` 和 `melora.env.example` 到同一目录，将后者复制为 `.env`。若已检出源码，在仓库根目录执行 `cp deploy/.env.example .env` 即可。升级时保留原有 `.env`，检查 `MELORA_IMAGE_TAG` 是否为 `0.1.7`。

在 `.env` 中设置 `MELORA_ADMIN_PASSWORD`（至少 8 位，建议使用 16 位以上随机密码），然后在 Compose 文件所在目录启动服务。

```bash
docker compose pull
docker compose up -d
```

默认配置使用 Linux 主机网络，服务仅监听 `127.0.0.1:3780`。要从其他设备访问，请在同一主机配置 HTTPS 反向代理。可参考 [Nginx 示例](deploy/nginx.conf)，替换域名和证书路径后，用浏览器访问配置好的 HTTPS 域名。

默认使用浏览器下载。使用支持服务器下载的镜像时，先在宿主机创建供容器用户（UID `10001`）写入的专用目录，再取消 `docker-compose.yml` 中 `/srv/melora-downloads:/downloads` 挂载和 `MELORA_DOWNLOAD_ROOT: /downloads` 的注释。重新执行 `docker compose up -d` 后，在乐屿设置中选择**服务器下载**，并选定保存目录。

使用本地音乐时，取消 `docker-compose.yml` 中 `MELORA_MUSIC_ROOT: /music` 和单独的 `/music` 绑定挂载注释，把示例宿主机路径 `/srv/melora-music` 改为 UID `10001` 可读取的已有目录，然后执行 `docker compose up -d`。可在乐屿的**设置 → 本地音乐**管理目录和过滤条件。只读（`ro`）挂载支持浏览、播放和下载到浏览器。需要从宿主机删除歌曲文件时，可将 `read_only` 设置为 `false` 使用读写（`rw`）挂载，并给 UID `10001` 授予文件所在目录的写入权限。

### Web 与飞牛版的数据保存

访问同一台乐屿服务器的浏览器共享收藏、歌单、播放队列和每本有声书的最近断点，无需配置 WebDAV。升级后请先在原浏览器或飞牛 App 里联网打开一次乐屿，让已有的歌手、专辑收藏和听书断点写入资料库，再清理站点数据。

主题、封面样式、音质徽标、歌词字号和排版、启动后自动播放、音量及音频传输方式由各浏览器独立保存。默认首页、逐字歌词和模拟逐字等功能开关随资料库共享。

通过普通公网链接导入音源后，可以在同一服务器的其他浏览器中检查更新。旧链接需先在原浏览器点一次 **检查更新**，验证版本相同或确认安装新版后才会保存到服务器。带查询参数的链接只在当前页面使用。

### 导入和更新在线歌单

在 **我的列表 → 导入在线歌单** 粘贴公开歌单链接或分享文字，也可以直接从在线歌单详情导入。先预览，再保存到自己的歌单。已导入过同一来源时，可更新已有歌单或另存为副本。每张歌单最多 10,000 首，导入仅保存歌曲信息。

在歌单详情点 **从原歌单更新** 可先核对增减。更新保留手动添加的歌曲，不会重新加入手动移除的歌曲。平台仅返回部分内容时，乐屿会提示，并保留已有歌曲和顺序。**设置 → 同步与备份 → 自动更新在线歌单** 默认关闭。开启后，服务器约每 24 小时检查一次，浏览器无需保持打开。

### 用 WebDAV 与安卓同步记录

在 Web 的 **设置 → 同步与备份 → WebDAV 同步** 中，填写与安卓相同的服务器根地址、账号和子文件夹（默认 `Melora`）。保存后打开 **同步我的记录**。乐屿会自动使用子文件夹下的 `records/`，无需在地址里再填一次。

飞牛和网络部署请使用服务器能访问的公网 HTTPS WebDAV 地址。只有独立服务绑定回环地址并从本机访问时，才可使用局域网地址。测试连接会检查根目录是否可读，实际同步还需要在所选子文件夹下创建和写入 `records/` 的权限。

服务运行期间，关闭网页后仍会同步收藏、歌单、最近播放和听书断点。服务器启动或开启同步时立即检查，平时约每两分钟一次，本地记录变化后约 15 秒同步。关闭开关后仍可点 **立即同步**。删除整张歌单不会删除安卓端的歌单，音频文件不参与同步。对于已同步过且来源相同的导入歌单，成员和顺序变动可双向同步。双方同时改动时会保留各自的版本。

如果旧网页只在本地删过歌曲收藏或歌单，云端仍保留的条目可能在首次合并时重新出现。

## 从源码构建

### Android 开发环境

在 Linux x86-64 上准备 JDK 17、Android SDK 命令行工具、Rust 1.88 或更高版本、Bash、curl、GNU Make、XZ、GNU coreutils 和 flock。用 `ANDROID_HOME` 或 `android/local.properties` 中的 `sdk.dir` 指向 SDK。从仓库根目录构建 ARM64 调试包。

```bash
sdkmanager 'platforms;android-37.2' 'ndk;30.0.16248370' 'cmake;4.4.5'
rustup target add aarch64-linux-android
cd android
./gradlew :app:assembleDebug
```

构建 x86-64 模拟器包时，先运行 `rustup target add x86_64-linux-android`，再到 `android/` 目录执行 `./gradlew :app:assembleDebug -Pmelora.debugAbi=x86_64`。首次构建会下载并校验 FFmpeg 源码，离线预置与重编步骤见[音频库说明](android/tools/audio/README.md)。

调试包和正式包可并存。正式签名通过环境变量 `MELORA_KEYSTORE_PATH`、`MELORA_KEYSTORE_PASSWORD`、`MELORA_KEY_ALIAS` 和 `MELORA_KEY_PASSWORD` 注入。请勿提交密钥或密码。

### Web 与服务端

仓库使用 Node.js 26.15.1 和 Go 1.27.5（模块最低要求 Go 1.26）。在仓库根目录执行以下命令。

```bash
npm ci
npm run build
```

构建产物为网页静态文件 `apps/web/dist/` 和两个 Linux 服务端程序 `dist/melora-linux-amd64`、`dist/melora-linux-arm64`。

### 源码导航

| 模块 | 说明 |
| --- | --- |
| [Android](android/app/src/main) | Kotlin、Jetpack Compose 与 Media3 负责界面和播放调度。SQLite 保存用户资料库，支持增量写入。 |
| [解码与输出](android/app/src/main/cpp) | 本地、缓存与在线播放共用原生 FLAC 解码。此目录包含 FFmpeg 的 JNI 接口和 USB 音频输出实现。 |
| [Rust DSP](android/app/src/main/rust) | 处理 PCM 格式转换、重采样、变速变调和音效。 |
| [Web](apps/web) · [服务端](apps/server) | React 19、TypeScript、Vite 与 Go、SQLite。 |
| [飞牛打包](packaging/fpk) · [Dockerfile](Dockerfile) · [Compose](docker-compose.yml) · [部署示例](deploy) | 安装包、镜像、环境变量和反向代理配置。 |

## 音源与使用范围

乐屿不提供曲库或商业平台的解析脚本。搜索结果、封面和歌词等在线内容来自外部服务。请只使用有权访问的内容，并仅导入可信的脚本。

Android 通过 [QuickJS](android/quickjs-android) 运行脚本，限制网络请求耗时与响应大小。Web / NAS 在独立工作进程中运行脚本，检查请求目标及重定向。脚本通过宿主提供的 HTTP 接口访问网络，无法直接访问宿主文件、环境变量、终端或原生套接字。

乐屿采用[源码可用的非商业许可证](LICENSE)，仅供个人非商业使用与学习。禁止商业销售、付费打包或捆绑未经授权的音源。有关使用边界、权利人反馈和第三方组件，请参阅[免责声明](DISCLAIMER.md)与[第三方声明](THIRD_PARTY_NOTICES.md)。

## 致谢

- 感谢 [LX Music](https://github.com/lyswhut/lx-music-desktop)（Apache-2.0）作者和社区。乐屿的部分目录数据结构与音源扩展协议参考了该项目。
- 感谢 [LINUX.DO](https://linux.do) 技术社区。
<div align="center">
  <sub>💖Made with passion for music lovers.</sub>
</div>
