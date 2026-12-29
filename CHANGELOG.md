# 更新日志

## [Unreleased]

## [0.3.4] - 2026-12-30

### 安卓客户端

【播放与调音】

- 打开播放页的「信息」，点「播放音质」即可查看音源、音频处理、输出格式和播放设备。发生回退时，也能在音频信号链中查看原因。
- 兼容的 USB DAC 可授权独占输出，并按设备与曲目支持情况使用原生 DSD 或 DoP。退出独占时恢复设备原有的音量和静音状态。调音、变速或软件音量可能影响直通，请以信号链显示的实际输出为准。
- 「声学调音」提供音色预设、十段手动均衡器与现场大厅。调整即时生效，重置可回到微调前的音色。
- 减少起播时的重复解析。开启自动换源后，如果原平台无法提供母带，会同时尝试原平台的 HR 和其他平台的母带。已确认有无损音源时，优先保留实测音质，避免因音源标注不准降到低码率。
- 改善 FLAC 解码精度和 CUE 连续分轨的衔接，修正 MP3 首尾裁剪与 Opus 定位。长 MP3 可复用已建立的定位索引，减少再次远距离拖动时的等待。

【发现与播放页】

- 在「发现」打开「私人漫游」即可连续听歌。每日推荐与猜你喜欢会参考实际收听和跳过记录，听歌偏好可以单独清除。
- 长按封面可切换「流体光晕」和「液态星球」。改善分屏布局和迷你歌词长句显示，修复部分横屏窗口底部操作按钮被裁切的问题。从信息页收起播放器后，再次打开回到封面页。
- 歌曲菜单支持系统分享。本地歌曲分享音频文件，支持的在线歌曲分享平台链接。
- 改善侧栏模式下收起播放页时的停顿，减少从迷你播放条斜向上滑时误切歌。切换歌单、听书榜单与分类书库时保留原有封面，减少整页闪白。

【缓存、下载与曲库】

- 音频、封面、歌词和页面数据共用磁盘缓存额度。歌曲列表区分本地文件与已完整缓存的歌曲。缓存音质满足偏好时直接播放，只有低音质副本时仍会尝试更高音质，失败后可回退。
- 改善断网、链接过期和自动换源后的续播。下载时若实际音质低于标注，会尝试其他来源并保留已取得的最佳完整版本。
- 优化大曲库扫描、搜索以及收藏和历史记录的保存，修复听书章节进度与备份恢复问题。改善短列表上滑续页与失败重试。
- 清理缓存、删除自定义源或本地音频前增加确认。检查更新时可在更大的区域阅读版本日志。

### 提交追溯

Android 版本号为 0.3.4，versionCode 为 34。完整提交区间见 [android-v0.3.3 至 android-v0.3.4][Android 0.3.4]。

- 起播解析与母带、HR 选源。[`6e4e2c77`](https://github.com/Raving4934/Melora/commit/6e4e2c771963ffc8f84621cdd0ea7b0e7c7356a8)
- 横屏播放操作栏。[`89f8be02`](https://github.com/Raving4934/Melora/commit/89f8be029b756b4b3029b558ca8ec4ca2b5f093e)
- 信号链、USB 与调音。[`59c5d5a1`](https://github.com/Raving4934/Melora/commit/59c5d5a16eb41b99fa123a3a03ec758e49b43f69)、[`5a42fb7f`](https://github.com/Raving4934/Melora/commit/5a42fb7fd48ebe33148b9b419584001836985439)、[`2ba2064c`](https://github.com/Raving4934/Melora/commit/2ba2064c09d7e8f2d9647d126633367c60175c4f)、[`fda71f0b`](https://github.com/Raving4934/Melora/commit/fda71f0b045efe06e425230e5348c4e93420c7f8)、[`948773cd`](https://github.com/Raving4934/Melora/commit/948773cdc28a67ffd82985463cc607e01719dff8)、[`410eb0b3`](https://github.com/Raving4934/Melora/commit/410eb0b375874452776d06691426fedca0d0cfac)
- 解码、音频处理与定位。[`8b15e967`](https://github.com/Raving4934/Melora/commit/8b15e96781e6085ce249a4bdce2914253545761a)、[`bb75f93a`](https://github.com/Raving4934/Melora/commit/bb75f93a2195e3f1ff155731de657f87b2c001ff)、[`638789e1`](https://github.com/Raving4934/Melora/commit/638789e1a957a9da6ce4f17efdeefb02ca2601fd)、[`dfb8335f`](https://github.com/Raving4934/Melora/commit/dfb8335f27f9f801b202a816c81a8e9cf6788b3b)、[`7aa84d96`](https://github.com/Raving4934/Melora/commit/7aa84d962869552c2f14d40d3305daefe12b7852)、[`ccc64467`](https://github.com/Raving4934/Melora/commit/ccc644674ed5a538e28275826735d6df84a73198)、[`6c783873`](https://github.com/Raving4934/Melora/commit/6c783873ac7e07cce395e0611964bc61ee88d2d0)
- 漫游、推荐与分享。[`b181470c`](https://github.com/Raving4934/Melora/commit/b181470c61fa5d5260cb3971017f9aa8c4d2724b)、[`5a0696e1`](https://github.com/Raving4934/Melora/commit/5a0696e12b9a1bb4c2175f9722b01ea1c2940ea9)、[`ca96393a`](https://github.com/Raving4934/Melora/commit/ca96393a9137ace94296ad0c436d721a0002112b)、[`ba2b448d`](https://github.com/Raving4934/Melora/commit/ba2b448dbac363a8eb67a725fcdf15efde5de911)
- 封面、交互与分页。[`36622f8a`](https://github.com/Raving4934/Melora/commit/36622f8a91b75d62125f9889bb9c0ade6f14d98c)、[`1e8207e8`](https://github.com/Raving4934/Melora/commit/1e8207e8636647b7258e0700d2f3224b21da0e23)、[`f1807593`](https://github.com/Raving4934/Melora/commit/f1807593b0637101a8207c6250b03251a747e37e)、[`cee05c64`](https://github.com/Raving4934/Melora/commit/cee05c643fefeb170ce92b60be92412adf1af1a0)、[`8036d0c2`](https://github.com/Raving4934/Melora/commit/8036d0c276c5d8516cf5a257d29c26e265ecbcf8)、[`e237a1c9`](https://github.com/Raving4934/Melora/commit/e237a1c9a54c41d59899932e1719c8a9a3983989)
- 缓存、换源和下载。[`31d8de04`](https://github.com/Raving4934/Melora/commit/31d8de040499b1bc9e2855e6fa428920f80211f9)、[`37925767`](https://github.com/Raving4934/Melora/commit/37925767beed6f6211ea99e1bb10589f734b1bba)、[`c639a5d4`](https://github.com/Raving4934/Melora/commit/c639a5d4910d4e988b8a940189431c0d17d13c17)、[`9bbfa1e0`](https://github.com/Raving4934/Melora/commit/9bbfa1e0e967d20ffbef2b2bc8f400c72d7bcb0d)、[`0e35f2e0`](https://github.com/Raving4934/Melora/commit/0e35f2e0c489eae083c2ec3b63fa53669cec327c)、[`e034880d`](https://github.com/Raving4934/Melora/commit/e034880d29b1dc6220914674dd95d5aaa6b4c77a)、[`57e08df4`](https://github.com/Raving4934/Melora/commit/57e08df46dc9d77382e7d15c6f1f3f66f60f9fb4)
- 曲库、听书和操作确认。[`7c600095`](https://github.com/Raving4934/Melora/commit/7c600095424ff060e5249e1d5bb6194046f85a97)、[`9d202001`](https://github.com/Raving4934/Melora/commit/9d20200121d9f9ad54eb4fa907c068d7ffcb6f75)、[`8f9d958a`](https://github.com/Raving4934/Melora/commit/8f9d958a02f34308df148c241db9dd5f5975fd13)、[`b0e71068`](https://github.com/Raving4934/Melora/commit/b0e710687d4fe4dab96bb9d7912fe03c7ff92c71)、[`a462067e`](https://github.com/Raving4934/Melora/commit/a462067eba7ef64649ec0566bda5e3c9c735fe7b)、[`e36ea213`](https://github.com/Raving4934/Melora/commit/e36ea213357ce436d948654df549ecba086cb317)、[`11264c47`](https://github.com/Raving4934/Melora/commit/11264c4753840aa6eeefb751ad593a2f2970287a)、[`bc62a828`](https://github.com/Raving4934/Melora/commit/bc62a828bd1400572c09e5f8776353a398593920)

## [Web 0.1.8] - 2026-12-30

### Web / NAS、FPK 与 Docker

【安装与升级】

- 飞牛 x86-64 设备请选择 `melora-0.1.8-linux-amd64.fpk`，ARM64 设备请选择 `melora-0.1.8-linux-arm64.fpk`。两个安装包均附带 SHA-256 校验文件。
- Docker 镜像为 `ghcr.io/raving4934/melora:0.1.8`。如果已固定 `MELORA_IMAGE_TAG`，请更新为 `0.1.8`，再执行 `docker compose pull` 和 `docker compose up -d`。

【播放与同步】

- 断网恢复后，若其他设备已经更新队列，当前设备会保留本机播放，避免用离线时的旧队列覆盖新记录。
- 改善连续切歌、切换音质后曲末续播和队列跟随。清空最近播放后，迟到的同步结果不会把旧记录写回来。
- 修复多人或多设备修改歌单时的排序冲突与列表更新问题。同步和恢复备份时进一步区分同编号的歌曲与听书章节。

【界面与部署】

- 改善飞牛小窗布局、播放工具菜单的触摸和键盘操作，以及翻页后的焦点位置。
- 更新 Web 与服务端依赖。Nginx 示例将 WebDAV 记录和歌单恢复请求上限调至 16 MB，音频标签请求上限调至 8 MB，反向代理读取超时调至 130 秒。自建反向代理可参照随包提供的 `nginx.conf` 调整相关路径。

### 提交追溯（Web / NAS）

完整提交区间见 [v0.1.7 至 v0.1.8][Web 0.1.8]。

- 队列、歌单、备份与同步。[`3cb3b255`](https://github.com/Raving4934/Melora/commit/3cb3b255d789dde34b4f3a6bfc463704277da78c)、[`252f83fc`](https://github.com/Raving4934/Melora/commit/252f83fc82384ea90a93910d090d6006f8bf0dd3)
- 播放器交互、反向代理与依赖。[`097d742f`](https://github.com/Raving4934/Melora/commit/097d742f589c929bf93d706fbe7f927cbb8fc2a7)、[`c7a170ad`](https://github.com/Raving4934/Melora/commit/c7a170ad27354c2a23a35ead3a1c9e25f7b5e87b)、[`6c853167`](https://github.com/Raving4934/Melora/commit/6c8531678734a982b2dd5144402a416136d15fbd)

## [0.3.3] - 2026-12-23

### 安卓客户端

【本地音乐与歌词】

- 本地播放新增 APE、ALAC、WMA、DSF 和 DFF 支持，DSD 转为 PCM 播放。整张专辑也能按 CUE 分轨入队和收藏。将 CUE 与音频放在同一目录，授权后重新扫描即可。
- 支持读取同名外挂歌词，更多音频格式可以读写内嵌歌词。本地播放和信息补全默认优先匹配逐字歌词，找不到时回退到普通歌词。
- 从歌曲菜单进入「编辑歌曲信息」，可修改歌名、歌手、专辑、年份、封面和歌词。CUE 分轨共用原音频，不能单独改写或删除源文件。
- 在「设置 → 本地歌曲」中可试用信息补全。自动补全默认关闭，开启后仅补充所选的缺失内容，默认保存到曲库。写入音频文件需要另行选择和授权。

【导航与听书】

- 在「设置 → 基本设置」开启「使用底部导航栏」，竖屏下可在发现、排行、听书、本地和我的之间切换。默认仍用侧栏，横屏和宽屏也保留侧栏。
- 听书推荐支持横向浏览，遇到失效专辑可查找其他版本。调整收藏、最近播放、自建歌单与下载页的布局，改善平板、横屏和大字号下的阅读与操作。
- 减少上下滚动时误触下拉刷新。侧滑返回时，底部抽屉保持原宽度跟手下移，取消手势后平滑归位。切换主题或墨水屏模式时，抽屉会保留已展开的内容和未确认的选择。

【播放与护屏】

- 切歌时封面、歌名和迷你歌词过渡更平稳。修复沉浸模式切换和回到前台时的歌词跳动，以及关闭系统动效后偶尔无法下滑收起播放器的问题。从专辑或歌手详情返回时可回到原来的沉浸播放页。
- 「保持屏幕唤醒」仅在全屏播放页生效。开启常亮后默认启用「长亮护屏」，静置 3 分钟后画面渐暗并隐藏状态栏，轻触即可恢复。墨水屏模式下不启用护屏。

【下载、同步与诊断】

- 下载换源时跳过已失效的地址，必要时可使用已校验的完整缓存。减少切换榜单时的封面闪白。
- Android 17 连接局域网 WebDAV 时按需申请权限，撤销权限后可按提示恢复。
- 修复重新开启诊断日志后，下载目录偶尔漏写启动或崩溃记录的问题。

### 提交追溯

Android 版本号为 0.3.3，versionCode 为 33。完整提交区间见 [android-v0.3.2 至 android-v0.3.3][Android 0.3.3]。

- 本地解码、歌词与分轨。[`654d1ece`](https://github.com/Raving4934/Melora/commit/654d1ece388f656c8b7390a7b247b6e3253e383e)、[`b59be009`](https://github.com/Raving4934/Melora/commit/b59be009349adf7b5c4e6be6ef1eec5a6febbbe9)、[`8372e721`](https://github.com/Raving4934/Melora/commit/8372e72133da5be079d862352d341b39789db075)、[`40be4e09`](https://github.com/Raving4934/Melora/commit/40be4e094f54dccd43e7956165f960c5994d6114)
- 信息编辑与补全。[`98275a4e`](https://github.com/Raving4934/Melora/commit/98275a4e7d3e501b2229871d510bd0795ebdccd7)、[`cfee6b79`](https://github.com/Raving4934/Melora/commit/cfee6b79da3a907dedc26db01440f07c64364302)、[`e37c308b`](https://github.com/Raving4934/Melora/commit/e37c308b24e15d480b16223e37bc53be6e2ccc1b)、[`5fe8f6c4`](https://github.com/Raving4934/Melora/commit/5fe8f6c4fe8a932bf8adee65c9a2ba6a979da7b5)
- 底部导航、听书与多尺寸布局。[`7b5c8b99`](https://github.com/Raving4934/Melora/commit/7b5c8b995f920b0ca427b0cfd5ccf44ef46d5c36)、[`a587f0f7`](https://github.com/Raving4934/Melora/commit/a587f0f7624ff40fd41b88d850e6e6a1655cc97a)、[`247fb033`](https://github.com/Raving4934/Melora/commit/247fb03322087c41730941f3d753352f574e6114)、[`e1e9edb8`](https://github.com/Raving4934/Melora/commit/e1e9edb8dde056ace0676d6fea7c177e892ec16a)、[`41e67e31`](https://github.com/Raving4934/Melora/commit/41e67e31ef87b2b59b0d02004c0599f09b43d6e8)
- 播放、护屏及返回手势。[`d9c0c567`](https://github.com/Raving4934/Melora/commit/d9c0c567204ec03f209e6d8d84134c3023526a98)、[`1f0526d5`](https://github.com/Raving4934/Melora/commit/1f0526d51d49151b6f59ca75041ec681749ce7ab)、[`857fbf05`](https://github.com/Raving4934/Melora/commit/857fbf0566605d28201630f4dd906140cf3660e0)、[`1bd9b3d8`](https://github.com/Raving4934/Melora/commit/1bd9b3d88553c9fef891be3a5425648b6cb2b04e)、[`1e1cdf28`](https://github.com/Raving4934/Melora/commit/1e1cdf28214d789a4e80519264803d44ddd7040b)、[`64286f19`](https://github.com/Raving4934/Melora/commit/64286f197c8b32c2c95b9cc31da6893fb6ce2365)、[`dec97f89`](https://github.com/Raving4934/Melora/commit/dec97f89b5b9467c5c930ba5cac0418729b77818)
- 封面缓存、下载与局域网权限。[`926013f0`](https://github.com/Raving4934/Melora/commit/926013f0235b0eb1fc243f4f3afb9f24e5e8fd72)、[`83eddced`](https://github.com/Raving4934/Melora/commit/83eddcedd0edd2a57a06dab74f1dcae6dea9ffe8)、[`868904d0`](https://github.com/Raving4934/Melora/commit/868904d0b851b341abb4515b4482ca02496725a2)、[`4aab1467`](https://github.com/Raving4934/Melora/commit/4aab14673ed100caa219df13ecd045467b4ab028)
- 抽屉状态与诊断日志。[`fdd085d2`](https://github.com/Raving4934/Melora/commit/fdd085d27d853207f7088fddfd06b93d4d9a206d)、[`eee22933`](https://github.com/Raving4934/Melora/commit/eee22933f6cc1b477cc8cb4b307c87772fa6e375)

## [Web 0.1.7] - 2026-12-23

### Web / NAS、FPK 与 Docker

【安装与升级】

- 飞牛 x86-64 设备请选择 `melora-0.1.7-linux-amd64.fpk`，ARM64 设备请选择 `melora-0.1.7-linux-arm64.fpk`。两个安装包均附带 SHA-256 校验文件。
- Docker 镜像为 `ghcr.io/raving4934/melora:0.1.7`。如果 Compose 环境已经固定了 `MELORA_IMAGE_TAG`，请改为 `0.1.7`，然后执行 `docker compose pull` 和 `docker compose up -d`。

【歌单与听书】

- 酷狗歌单支持按分类浏览以及推荐、最热、最新和热藏四种排序。乐屿按平台记住排序，也会保留上次选择的酷狗分类。翻页时遇到上游返回异常空页，可以重试。 [`f8adbc8c`](https://github.com/Raving4934/Melora/commit/f8adbc8c47cfd3374d950e058d42eebfe361d385)、[`14bcbfc4`](https://github.com/Raving4934/Melora/commit/14bcbfc4a133d02e908c1c08c22c78081b949fa4)
- 听书推荐会隐藏已确认失效的专辑。打开失效或受版权限制的专辑时，可以搜索其他版本。章节目录暂时受限时提示何时可重试。 [`4b51eb5e`](https://github.com/Raving4934/Melora/commit/4b51eb5e99580954f02deb246b83f7ea7b51e691)、[`b3eaffbf`](https://github.com/Raving4934/Melora/commit/b3eaffbf0912cd62c84301f112778dbc9da6d4be)

【播放与界面】

- 本地歌曲默认优先逐字歌词。可切换为「自动」「逐字优先」或「仅本地」，手动挑选的歌词按曲目记住。点「重新查找」会先重读本地文件，切歌后不会应用上一首歌的查询结果。 [`9ac7f02e`](https://github.com/Raving4934/Melora/commit/9ac7f02ef340675c9f0492b1fd0e2564dac5664d)、[`cadc921b`](https://github.com/Raving4934/Melora/commit/cadc921bb5146c04c483ed8e3b3d8050a25e6226)
- 播放页主题默认跟随系统，保留已保存的主题选择。关于页换用淡色岛屿插图。飞牛手机版歌单操作和最近播放分类更好地利用右上角菜单下的空间，窄屏的最近播放分类不再挤出屏幕。 [`0a8baac2`](https://github.com/Raving4934/Melora/commit/0a8baac2e5de706dd255be2196b12d6b3165c5e7)、[`07d1a6a7`](https://github.com/Raving4934/Melora/commit/07d1a6a7a86034759dc596f89b0f9859b66fd6fe)、[`99ddfb7d`](https://github.com/Raving4934/Melora/commit/99ddfb7d2ab080ad44825e078ca8def9dee4dbf1)、[`ed172f67`](https://github.com/Raving4934/Melora/commit/ed172f67e65f75dae7d76dbbe3b4afebf0e7bf54)

【曲库与同步】

- 区分酷我使用同一编号的歌曲和听书章节，避免收藏、歌单、最近播放和同步记录串项。新版服务器会自动迁移能够识别的既有记录。 [`a15334a4`](https://github.com/Raving4934/Melora/commit/a15334a46ea5731476a153b4c05ad229ef4569c9)、[`8fc71d43`](https://github.com/Raving4934/Melora/commit/8fc71d43a68eaa9723dd1e378f9c3a0ad273661a)
- 更新 Web 和服务端依赖，并对齐 Docker 和 CI 构建工具链。 [`735fac93`](https://github.com/Raving4934/Melora/commit/735fac93c26a43f2107b8f31dc8cd56b3ae3ce2d)

## [Web 0.1.6] - 2026-12-18

### Web / NAS、FPK 与 Docker

【安装与升级】

- 飞牛 x86-64 设备请选择 `melora-0.1.6-linux-amd64.fpk`，ARM64 设备请选择 `melora-0.1.6-linux-arm64.fpk`。两种安装包均附带 SHA-256 校验文件。
- Docker 镜像为 `ghcr.io/raving4934/melora:0.1.6`。使用 Compose 且已指定 `MELORA_IMAGE_TAG` 时，请将其更新为 `0.1.6`，再执行 `docker compose pull` 和 `docker compose up -d`。

【在线歌单导入与更新】

- 在「我的列表 → 自建歌单」粘贴网易云音乐、QQ 音乐、酷我、酷狗或咪咕的公开歌单链接及分享文字，也可以从在线歌单详情直接导入。预览后再保存，遇到同一来源可更新已有歌单或另存为副本。
- 在歌单详情点「从原歌单更新」可核对新增和移除的曲目。手动添加的歌曲会保留，手动移除的歌曲不会被加回。部分分享链接只能读取有限曲目，乐屿会提示并保留原有歌曲和顺序。
- 「设置 → 同步与备份 → 自动更新在线歌单」默认关闭。开启后由服务器约每 24 小时检查一次，关闭网页后仍可更新。
- 自建歌单上限提高到 10,000 首。大歌单和播放队列分页显示，支持跨页选择和批量添加。在线歌单变短导致当前页失效时，会从首页恢复。
- 安卓备份和 WebDAV 可保留歌单来源与手动增删记录。已同步过的同源歌单可双向同步成员和顺序，两端同时编辑时保留各自的版本。

【本地音乐与播放】

- 在搜索和歌单中播放时，优先使用曲库中匹配的本地录音。文件失效时回退到在线音源，可在本地音乐设置中关闭。
- 重新打开已扫描的曲库时直接读取已有列表。扫描期间的文件变更会同步到匹配结果，目录首次授权与刷新时的布局更稳定。
- 修复弱网连续切歌时旧歌曲抢播、加载标记残留和暂停后音柱仍跳动的问题。快速切歌时不再闪现歌词加载提示和搜索按钮。
- 首次播放默认使用 100% 的播放器音量，保留设备已保存的音量和静音选择。小屏底部播放栏移除上沿进度条，显示歌词时仍能看到播放时间。

【浏览器与服务器保存的数据】

- 同一台服务器上的浏览器无需开启 WebDAV 也能共享歌手、专辑收藏和听书断点。升级后，请先在原浏览器或飞牛 App 联网打开一次乐屿，再清理站点数据。
- 外观偏好和启动自动播放按设备保存。重连后会补传未确认的共享设置，并按播放队列恢复断点同步。修复重新收藏后被旧同步结果覆盖的问题。
- 通过普通公网链接导入并验证的音源可跨浏览器检查更新。带查询参数的临时链接仅在当前页面使用。

【飞牛 App 与移动界面】

- 适配飞牛主题、手机顶栏与右上角菜单。可从音乐目录选择器打开飞牛应用设置，授权后返回刷新列表。支持从飞牛文件管理器打开已授权曲库中的歌曲及查看文件详情。
- 播放页顶部状态栏跟随封面取色。优化本地歌曲吸顶栏、听书分类抽屉、设置保存反馈，修复右滑展开侧栏后需要点两次导航的问题。
- 后台刷新失败时保留已有内容，减少弱网下的重复通知。听书翻页失败时保留原页和已选章节。下载进度可在连接切换期间继续刷新，超限选择会保留，切换资料库后不会向新资料库误写旧附件。

【飞牛手机 App 已知问题】

- 部分设备仍可能忽略系统旋转锁定，切至后台几十秒后停播，或在深色播放页边缘露出细窄空白。详见[飞牛版使用说明](https://github.com/Raving4934/Melora/blob/v0.1.6/README.zh-CN.md#飞牛手机-app-内的已知问题)。

【相关提交】

- 在线歌单与分页。[`9e9c134`](https://github.com/Raving4934/Melora/commit/9e9c134a6c241da994f2f00c2092decff31be377)、[`2f5b97a`](https://github.com/Raving4934/Melora/commit/2f5b97ad940a371337494c70ece9edbc028cdad1)、[`1ee093b`](https://github.com/Raving4934/Melora/commit/1ee093b4b6b492adabd34a059f573d83603dd850)、[`140015e`](https://github.com/Raving4934/Melora/commit/140015ee5f2e229c09831f5f0b54f570cbf4d8b3)、[`466355e`](https://github.com/Raving4934/Melora/commit/466355e17e86c4b297217f1f11601c223e55bf62)、[`3dcad78`](https://github.com/Raving4934/Melora/commit/3dcad7852594661111226085f289064d37586d05)、[`47e3b7d`](https://github.com/Raving4934/Melora/commit/47e3b7dd1ea9ae90ec0841f29c4643af29124615)
- 本地曲库与播放。[`350b119`](https://github.com/Raving4934/Melora/commit/350b11958dad29de838a47ee901b25a27404a252)、[`74bd788`](https://github.com/Raving4934/Melora/commit/74bd7889b7e67805eb3dfbfb1e70590a29dca5fd)、[`f0a1eb2`](https://github.com/Raving4934/Melora/commit/f0a1eb246fbc54c6167a941f7965186707aad227)、[`dbc8679`](https://github.com/Raving4934/Melora/commit/dbc8679a8420af1530917f1caa968032f2c8796f)、[`0ba2c83`](https://github.com/Raving4934/Melora/commit/0ba2c8341a089057726acc43daff35f807430c8a)、[`5136917`](https://github.com/Raving4934/Melora/commit/51369176be964db226c929489e2e553804d6d7ce)
- 资料同步与偏好。[`1fbdecd`](https://github.com/Raving4934/Melora/commit/1fbdecdb9499c5dc5f889fbc9c398b11426cad47)、[`3f5a108`](https://github.com/Raving4934/Melora/commit/3f5a108689108f3592c51c7dd264407b38148b09)、[`79f55f7`](https://github.com/Raving4934/Melora/commit/79f55f747c5575158b0b5ef52ea8434b0e7b8898)
- 飞牛集成与已知问题。[`0213d20`](https://github.com/Raving4934/Melora/commit/0213d2049f9f75dee7cdb2790acd7f5c8c8d078e)、[`6db91c3`](https://github.com/Raving4934/Melora/commit/6db91c361b831f98cbabcc1e570c5e5dd8d4f70e)、[`bcc4bbb`](https://github.com/Raving4934/Melora/commit/bcc4bbba351aadfb6596b04317f0ebd5b35c8088)、[`e582344`](https://github.com/Raving4934/Melora/commit/e582344c8d80a08f29cec98ef4af1e1fc2b803eb)
- 移动端、弱网和下载。[`2e7f92c`](https://github.com/Raving4934/Melora/commit/2e7f92c994b652b6dbe6c55a5670307279cc9f3b)、[`474010f`](https://github.com/Raving4934/Melora/commit/474010f0e865fb249b8e0cc9276273451334540d)、[`8b69d8d`](https://github.com/Raving4934/Melora/commit/8b69d8d26086de2ef63e18a53718df3a586d8527)、[`fa9eee2`](https://github.com/Raving4934/Melora/commit/fa9eee29209ac2353b005d4f047a2bd89d944411)、[`14a7016`](https://github.com/Raving4934/Melora/commit/14a701689f83ac745fe90001bc77d4b6773cfe8e)、[`bd281ee`](https://github.com/Raving4934/Melora/commit/bd281eeb5e78b3b44c2436c31870f6aed168d5b0)、[`7db7d50`](https://github.com/Raving4934/Melora/commit/7db7d5053ebc47dd164e850b1c222ef99078407a)、[`311d15b`](https://github.com/Raving4934/Melora/commit/311d15bda2bd98338477499a10700df2bc2cd5ba)

## [0.3.2] - 2026-12-18

### 安卓客户端

【播放与歌词】

- 普通歌词也能逐字高亮。在播放设置中打开「模拟逐字歌词」，乐屿会根据每句时长和文字估算进度。此功能默认关闭，已保存的选择会保留。原有逐字歌词仍按实际时间显示，只有具备真实逐字时间时才能开启微浮起。
- 播放信息页去掉了卡片底板，专辑、歌手、实测音质、播放源和歌词来源一目了然。切歌时封面与文字的位置更稳定。

【平板与宽屏】

- 平板竖屏时侧栏自动收起，底部保留宽屏播放条。横屏打开详情时，页面在内容区内切换。
- 空间充足时，歌曲操作直接显示在列表右侧，三张官方榜卡片并排展示。宽屏播放器的歌词与信息标签在右栏居中，收起按钮移至右上角。

【榜单与音质】

- 修复部分榜单滑到底后仍需手动加载的问题。遇到整页歌曲不可用时，会继续查找后续曲目。
- 改进酷狗歌单与榜单的音质标记，减少有高音质版本却未显示徽标的情况。

### 提交追溯

Android 版本号为 0.3.2，versionCode 为 32。完整提交区间见 [android-v0.3.1 至 android-v0.3.2][Android 0.3.2]。

- 模拟逐字与开关默认值。[`e79e223`](https://github.com/Raving4934/Melora/commit/e79e223353df5f773ac942a79526d5d4a236b757)、[`70b0a3d`](https://github.com/Raving4934/Melora/commit/70b0a3d24552f03ab6dd54542ef33c480cd1fa45)、[`640fce9`](https://github.com/Raving4934/Melora/commit/640fce96c596b509825b9ed65316b2566a0a5b06)
- 播放信息和宽屏播放器。[`eee8fd8`](https://github.com/Raving4934/Melora/commit/eee8fd89a28a475250bba2d5addfa8a0626e7277)、[`f2d3f39`](https://github.com/Raving4934/Melora/commit/f2d3f39e27dc477e5a4ae436c90823879f777c3d)、[`bf164bd`](https://github.com/Raving4934/Melora/commit/bf164bd305b9d627bf225c6f8693dc62ec219925)、[`e669978`](https://github.com/Raving4934/Melora/commit/e66997873701c1913c2c3a26f614da903600bbee)
- 平板导航、歌曲操作和官方榜。[`32e8da1`](https://github.com/Raving4934/Melora/commit/32e8da1464edcb3e6f9683aa5d0161a49e8fd9cb)、[`8855ea0`](https://github.com/Raving4934/Melora/commit/8855ea0244f62b5517f9151322dbfefe2399e1ff)、[`823f80c`](https://github.com/Raving4934/Melora/commit/823f80c1d4e0494b94af6102844e1017d9ff3c9f)、[`bd4ece5`](https://github.com/Raving4934/Melora/commit/bd4ece581049a60b229a5604cb7c57f067417176)
- 榜单续载、音质、请求标识及依赖。[`3919c6c`](https://github.com/Raving4934/Melora/commit/3919c6c7e3b8a09240b6c73ca3eafbb1aa3e3003)、[`f3d7b3a`](https://github.com/Raving4934/Melora/commit/f3d7b3aeba7d97ab8e72b71c210b696d986e3f0d)、[`33e52fd`](https://github.com/Raving4934/Melora/commit/33e52fda4f814a1474c6d6384e0f8da749fa0c65)、[`84846ac`](https://github.com/Raving4934/Melora/commit/84846ac079e9b061920f24c4dbb9e65c5ce4f664)

## [Web 0.1.5] - 2026-12-18

### Web / NAS、FPK 与 Docker

【跨端同步与备份】

- 在设置中配置 WebDAV 并开启「同步我的记录」后，服务器会与安卓合并收藏、歌单、最近播放和听书断点。关闭网页后仍会同步，也可以手动点「立即同步」。音频文件不参与同步，网页上的删除操作不会删除安卓记录。
- 升级后请用原浏览器打开一次乐屿，提交只保存在浏览器里的记录。以前仅在浏览器删除的收藏或歌单，首次合并时可能从云端恢复。
- 支持导入安卓备份、导出网页记录，也可将两边记录合并后导出。向安卓恢复前请先保留原备份。

【本地音乐与播放】

- 可按文件夹管理本地曲库，按字母定位歌曲，筛选短音频，匹配歌词，并在有写入权限时编辑 MP3、FLAC 和 M4A 的标签与封面。
- 播放器支持查看音频参数、调整歌词和封面样式。换源时优先匹配所选音质，刷新后可恢复播放队列和进度。
- 搜索会记住手选平台，聚合结果标明歌曲来源。新增热搜、听书分类和选集入口，修复部分歌单和榜单翻页时漏歌的问题。
- 默认下载到浏览器。为乐屿配置可写的服务器目录后，也可以让服务器执行下载任务。

【音频传输与歌词】

- 在「播放设置」里选择音频传输方式。在线歌曲和有声书默认由设备直连，连接失败时尝试由服务器中转，保留播放进度和音质。也可以指定只用直连或中转。选择保存在当前浏览器，下次加载音频时生效。
- 普通歌词也支持模拟逐字高亮。在播放设置中开启「模拟逐字歌词」，并在播放器中选择逐字显示。有真实逐字时间的歌曲仍按原时间高亮。
- 沉浸模式下，封面、歌词和信息页会跟随手指滑动。宽屏普通播放器只切换右栏，左侧封面与播放控制保持原位。舞台歌词换句更稳定，背景和控制条随封面变色。

【榜单与听书】

- 酷我音乐榜单与听书目录分开请求，榜单预览和详情共用缓存，减少浏览榜单后打开听书遇到限流的情况。
- 继续收听优先打开上次播放的章节页。长书选集可查找全书同号章节，遇到限流时会尽量复用已有目录。

【安装与升级】

- 飞牛安装包为 `melora-0.1.5-linux-amd64.fpk` 和 `melora-0.1.5-linux-arm64.fpk`，附 SHA-256 校验文件。在应用设置的「可访问文件」中授权音乐目录，仍有权限的旧曲库目录会自动迁移。
- Docker 镜像为 `ghcr.io/raving4934/melora:0.1.5`，支持 `linux/amd64` 和 `linux/arm64`。升级时请保留数据卷，已固定 `MELORA_IMAGE_TAG` 的部署需同步更新该值。

### 提交追溯（Web / NAS）

完整提交区间见 [v0.1.4 至 v0.1.5][Web 0.1.5]。

- WebDAV、备份和收听记录。[`b242e22`](https://github.com/Raving4934/Melora/commit/b242e2296ba5e9491941fa54fb09426722549209)、[`13578a5`](https://github.com/Raving4934/Melora/commit/13578a5b227e7afa367fefdb32c7628c527bbe48)、[`74fad78`](https://github.com/Raving4934/Melora/commit/74fad78381da6ce0794d7838a2734425d3ed2d9e)、[`4bea561`](https://github.com/Raving4934/Melora/commit/4bea56102fd874da54ff589eba1caa3a7711aa4e)、[`5f5e6f7`](https://github.com/Raving4934/Melora/commit/5f5e6f70b27d09d1633e8d80f9e9783d98f60fec)
- 曲库、标签和下载。[`79b0d2e`](https://github.com/Raving4934/Melora/commit/79b0d2e2b6eabbfa0ea08cf636bd62e9b87a393e)、[`0265963`](https://github.com/Raving4934/Melora/commit/02659631092f447e6c900e0df4d7163d03e30c4c)、[`94fc1fa`](https://github.com/Raving4934/Melora/commit/94fc1faf4756f5458407a8074ac5dc5ba87d0e8e)、[`cd8da59`](https://github.com/Raving4934/Melora/commit/cd8da59260dab773a005177cb14e62342f09685e)、[`382085e`](https://github.com/Raving4934/Melora/commit/382085e38a67ca94a33ec71d332e889e9c0e5df1)、[`936ff50`](https://github.com/Raving4934/Melora/commit/936ff5032f5f74b482c6084378f27a7a7433b59d)
- 播放器、音质、歌词与音源。[`e1a48f2`](https://github.com/Raving4934/Melora/commit/e1a48f209ee4099d03cdd39cb512ae8c5b39c3c7)、[`45ad194`](https://github.com/Raving4934/Melora/commit/45ad19405ccc5fcc9b7bc6c889326abeaed5778d)、[`f18a1cb`](https://github.com/Raving4934/Melora/commit/f18a1cb3001144553502e81a29e8582e3d1dee14)、[`2e3e434`](https://github.com/Raving4934/Melora/commit/2e3e4341ce91758cfd0a50447d1f4f1ef42235cf)、[`833b0c8`](https://github.com/Raving4934/Melora/commit/833b0c8efe5eccdc48875d39953b8d52b5aa240f)、[`47ab37b`](https://github.com/Raving4934/Melora/commit/47ab37b850ae37d0548cf8758bd188a1fef29c3e)
- 搜索、目录、导航与榜单。[`8169827`](https://github.com/Raving4934/Melora/commit/81698271a747e7470173ac313e7be716278952a0)、[`322f1a5`](https://github.com/Raving4934/Melora/commit/322f1a5dfb0977f1939158ce5056d80fb32bd5be)、[`1abdd53`](https://github.com/Raving4934/Melora/commit/1abdd539ac8549b68c614c44a0126bf4d6d64f57)、[`7bd7c57`](https://github.com/Raving4934/Melora/commit/7bd7c57c497d7047116256e6eda2c592b7e9047e)、[`5d9f368`](https://github.com/Raving4934/Melora/commit/5d9f3683c65dc976409b77236f3fa8aff3bbf56c)、[`4953026`](https://github.com/Raving4934/Melora/commit/49530267e953fff091fa8fb52a07e76734778f9f)、[`4ae4c45`](https://github.com/Raving4934/Melora/commit/4ae4c4553bb8d338fbef6e08ccc7d8d7f8151322)
- 飞牛授权和 Docker 部署。[`391f560`](https://github.com/Raving4934/Melora/commit/391f5608d72598e93f8aa7ce656e7bece7816983)、[`51ce105`](https://github.com/Raving4934/Melora/commit/51ce105e2c7db9910da9c4c4c379e71b0722fb1e)、[`c6fe23c`](https://github.com/Raving4934/Melora/commit/c6fe23c5a8069c1ed508d4b7c3156cc2bc80c2d1)、[`604d4f3`](https://github.com/Raving4934/Melora/commit/604d4f3aeb330cc082937ed6efcbec2d3ceeda12)
- 榜单预览、听书限流与续听选集。[`11bd761`](https://github.com/Raving4934/Melora/commit/11bd761f404ea9d6780bb3145a4df76755a7ae39)、[`6c08fcc`](https://github.com/Raving4934/Melora/commit/6c08fccbf4079f98d08a4f29dfca09b1bbe5e3e2)、[`9429990`](https://github.com/Raving4934/Melora/commit/9429990c98ec5b4867211562c3d8613b89f4600f)、[`ab39b5e`](https://github.com/Raving4934/Melora/commit/ab39b5eb51f950521c4fe40bc807f0eabc199acf)、[`b07d58c`](https://github.com/Raving4934/Melora/commit/b07d58c8101ce8cf6cfa56be4b6b227ed4fcc4c7)
- 歌词、沉浸背景与控制条。[`634d82d`](https://github.com/Raving4934/Melora/commit/634d82d14a8ce0c6e03b9c5da0717d041b109a7d)、[`7680dce`](https://github.com/Raving4934/Melora/commit/7680dcef83e0c058c9203a0ecd18ff30bf3c7229)、[`e691e8e`](https://github.com/Raving4934/Melora/commit/e691e8ef2929c57f6d0c4178d9d7cc1c573711a7)、[`b979261`](https://github.com/Raving4934/Melora/commit/b97926150dfc40f5f81904c1825f04bcc316b7fc)、[`fb83c94`](https://github.com/Raving4934/Melora/commit/fb83c94a2bc4e7da16c04ed4eaa81b7963c8fe56)
- 宽屏布局、焦点与触摸翻页。[`e5c77f8`](https://github.com/Raving4934/Melora/commit/e5c77f8ea6e77d8226c48a826d15bd47a5233f0c)、[`fd4a9d7`](https://github.com/Raving4934/Melora/commit/fd4a9d754d602a0a093c152970294b7317858a12)、[`b538b89`](https://github.com/Raving4934/Melora/commit/b538b8936d53064e50947f8c01332db4cdd56440)
- 设备直连与中转恢复。[`5ec960d`](https://github.com/Raving4934/Melora/commit/5ec960d3aeb23be60ff488cee13cf7a7fd2173d3)

## [0.3.1] - 2026-12-13

### 安卓客户端

【播放与歌词】

- 播放倍速改为 0.5× 到 2.0×，每次调节 0.1×，长按加减按钮可以连续调节。音乐和听书仍分别记忆倍速，升级后超出范围的旧设置会调整到最近的可用值。
- 手机和平板底栏的长歌词跟随播放进度滚动。逐字歌词会留出后面的字供预读，普通歌词在句尾停住。暂停、续播和拖动进度时保留对应的阅读位置，减少慢速滚动时字距忽宽忽窄的现象。
- 修复听书自动换源时可能误播同名歌曲的问题，改善链接失效后的重试和续播。歌曲和章节即使平台编号相同，也能分别保存断点、封面、缓存和下载记录。

【在线目录与本地音乐】

- 修复网易云歌手、专辑详情加载失败及翻页异常。改进酷我和 QQ 音乐的搜索、歌单、专辑与榜单翻页，减少部分曲目资料缺失时的漏歌和错序。
- 本地媒体库仍在加载时保留歌曲索引和歌单引用，避免将暂时读不到的歌曲当成已删除。修复同一首歌有多个本地文件时封面和播放标记可能对应错误的问题。

【备份与同步】

- 改进 WebDAV 备份和记录同步目录的连接检查。用户库异常回退后，先核对各同步目录的记录，降低把本地缺失误同步为远端删除的风险。
- 修复大容量偏好数据恢复失败后可能无法回滚的问题。恢复期间暂缓写回本地歌曲引用，恢复完成后再补齐，减少同步和恢复对听书断点的干扰。
- 修复部分设备在系统扫描文件时无法写入诊断日志的问题。

### 提交追溯

Android 版本号为 0.3.1，versionCode 为 31。完整提交区间见 [android-v0.3.0 至 android-v0.3.1][Android 0.3.1]。

- 倍速调节和底栏歌词。[`d7a53fc`](https://github.com/Raving4934/Melora/commit/d7a53fcec0dcc5e4668a92a89e13119b4ee02d0f)、[`a8d3c1a`](https://github.com/Raving4934/Melora/commit/a8d3c1aaaa8fcf4b600f94fd6a82a3e77e2cd211)、[`b19b3c8`](https://github.com/Raving4934/Melora/commit/b19b3c8d8405f3d573ddd9b32283c56bfa8aefd3)
- 听书换源、在线目录、音源脚本、下载和本地媒体。[`16acf50`](https://github.com/Raving4934/Melora/commit/16acf50a02fa29865c40bafabda8578aaca9d6c7)、[`e5b728c`](https://github.com/Raving4934/Melora/commit/e5b728cb155c2b02d9ab0927d61fe8249715ea19)、[`ea325b6`](https://github.com/Raving4934/Melora/commit/ea325b6f8063ea89966368a0eb0cf5705ab2df8d)、[`0baafc8`](https://github.com/Raving4934/Melora/commit/0baafc8e49e7ad25d8a8944dedfb502bff92c124)、[`3b61ca2`](https://github.com/Raving4934/Melora/commit/3b61ca258f32054afb983d396d67d8668e3b00c5)
- 备份回滚、WebDAV 同步及恢复后的引用更新。[`eb90fdf`](https://github.com/Raving4934/Melora/commit/eb90fdff4382e5c328c95b00140c286c036e8d17)、[`3c8ee54`](https://github.com/Raving4934/Melora/commit/3c8ee54f64a9dac745722763f05e651b57f77a1d)、[`04f7102`](https://github.com/Raving4934/Melora/commit/04f710228c5d098b447854633a376e402ba10642)
- 诊断日志与构建依赖。[`54e51e4`](https://github.com/Raving4934/Melora/commit/54e51e481d7dc271c4b6940de51c977c72f5d2c2)、[`734b99a`](https://github.com/Raving4934/Melora/commit/734b99aa25d7cf6a75f43f44da6eb9c752ac5ebc)、[`30df729`](https://github.com/Raving4934/Melora/commit/30df7297108e9b0558a79bae9a93f9853f064a59)、[`9f35dd3`](https://github.com/Raving4934/Melora/commit/9f35dd3ad2d15ba4cb7d7b6834248d92112908b5)

## [Web 0.1.4] - 2026-12-13

### Web / NAS、FPK 与 Docker

【网页播放与更新】

- 修复连续切歌失败、慢网切换音质或取消切换时进度跳回的问题。刷新长歌单页面后，可以从原来的队列位置继续播放。
- 网页应用确认更新后再切换版本，其他已打开的标签页可以继续使用原来的页面资源。
- 改进切换资料库、创建或删除歌单时的页面状态，避免迟到的请求把页面切回旧歌单。清空播放历史后，旧请求不会再把已清除的记录写回来。

【服务端与下载】

- 改进跨平台搜索和歌单翻页，修复酷我听书章节误匹配成歌曲的问题。推荐会区分歌曲和听书，减少榜单预览、推荐和曲目信息查询的重复请求。
- 下载目录暂时不可用时保留已完成记录，改善中断后的重试和续传，减少下载进度写盘对其他操作的影响。
- 修正 HTTPS 反向代理下的播放地址生成，改善封面和目录请求超时后的错误提示。

【安装与升级】

- 修复飞牛应用配置变更后目录授权未及时生效，以及卸载时路径中含特殊字符可能造成的目录处理异常。
- 飞牛安装包提供 `melora-0.1.4-linux-amd64.fpk` 和 `melora-0.1.4-linux-arm64.fpk`，附 SHA-256 校验文件。
- Docker 镜像为 `ghcr.io/raving4934/melora:0.1.4`，支持 `linux/amd64` 和 `linux/arm64`。Compose 默认版本已更新，固定了 `MELORA_IMAGE_TAG` 的部署需同步修改该值。

### 提交追溯（Web / NAS）

完整提交区间见 [v0.1.3 至 v0.1.4][Web 0.1.4]。以下仅列出 Web / NAS、FPK 和 Docker 相关改动。

- 网页播放、资料库和应用更新。[`cc55e27`](https://github.com/Raving4934/Melora/commit/cc55e27a52554d5b50ab67620a19e4a90e0fa763)、[`eef5b5d`](https://github.com/Raving4934/Melora/commit/eef5b5d44f4dbccc29146eab778402e5c6011b35)、[`fe0df9a`](https://github.com/Raving4934/Melora/commit/fe0df9a5c62825e133f8c73ebb4c3d263baf1c7c)
- 目录、推荐、音源、播放记录和下载。[`3f3da80`](https://github.com/Raving4934/Melora/commit/3f3da80cb387bd5c4816eab91e3a1d25d9e64d6e)、[`3b82f83`](https://github.com/Raving4934/Melora/commit/3b82f831c86c1c28c390a1962132b1198e5e4b84)、[`37c60db`](https://github.com/Raving4934/Melora/commit/37c60db7df3a9b0b04c5ecdbb856c0b798e4e44a)、[`eefd724`](https://github.com/Raving4934/Melora/commit/eefd7245f338b724f4dc592f750056f0e86bbdce)、[`41d8d14`](https://github.com/Raving4934/Melora/commit/41d8d14e89d453086feadf1ebfd7755dde6ca3df)、[`bdcc12c`](https://github.com/Raving4934/Melora/commit/bdcc12c94ace543e55013f1bafc96ab9b696f15c)、[`37fb800`](https://github.com/Raving4934/Melora/commit/37fb8004c142fdebdbe095801d2a8f89df5d0861)、[`8ec4b85`](https://github.com/Raving4934/Melora/commit/8ec4b85783ee4285e89336c74a4d61110aa5c9b6)
- 代理、超时处理、飞牛安装与卸载。[`56282a4`](https://github.com/Raving4934/Melora/commit/56282a465260078fef652a3fca5fc151db659b33)、[`b3ed7c5`](https://github.com/Raving4934/Melora/commit/b3ed7c5314f7db9d4629aa9caa0567d22e99d2c5)、[`284984c`](https://github.com/Raving4934/Melora/commit/284984cda791f32af33344350cc7e12e927d6d45)
- 构建和运行依赖。[`30df729`](https://github.com/Raving4934/Melora/commit/30df7297108e9b0558a79bae9a93f9853f064a59)、[`090c8d2`](https://github.com/Raving4934/Melora/commit/090c8d2bf73bc0e73e2b5d0d08d5e69ba76238ba)、[`6b8b310`](https://github.com/Raving4934/Melora/commit/6b8b31045b5d41efecb71968ce42d1005ff96477)、[`2e4597f`](https://github.com/Raving4934/Melora/commit/2e4597fb4f3d5d945089951b03e3ea92156b0128)

## [0.3.0] - 2026-12-03

### 安卓客户端

【有声榜与小说书库】

- QQ 音乐「有声榜」现在会按排名展示有声作品。打开作品可以按集数选集，正序或倒序查看目录，播放时按章节接续并保存断点。播放需要已启用的音源支持相应的 QQ 章节。
- 听书首页新增「分类书库」，支持按小说分类及官方排序浏览。改进榜单刷新和长章节目录的分页，网络返回异常时保留已加载的目录。
- 调整最近收听和榜单快捷卡片的位置，窄屏标题可以换行。平板上的听书、歌单及发现页按内容区宽度布局。

【歌单与搜索】

- 酷狗歌单广场支持切换排序。改进切换分类、连续上滑及短列表的续页行为，并修复酷狗搜索兜底时遗漏分组歌曲、咪咕搜索封面选错的问题。
- 导入歌单更新时按已确认的源顺序排列歌曲，保留本地添加、手动排除及暂时无法确认的旧条目。更新预览更清楚地呈现新增、移除和顺序变化。

【发现与推荐】

- 每日推荐参考收藏、最近播放和自建歌单，按天轮换曲目。同一天重启后仍能看到已生成的推荐。弱网时只加载了部分歌曲，可在网络恢复后下拉补齐。
- 「猜你喜欢」结合近期收听偏好，下拉时优先推荐上一批未出现的歌曲。跨平台的同一录音会去重，现场版与翻唱等不同录音仍可入选。
- 推荐卡片、详情和播放使用同一批歌曲。重启后再选同一批歌曲，队列会保留手动加入和移除的结果。

【播放、本地音乐与界面】

- 启动时先确认保存的队列已恢复，再按设置决定是否继续播放。切换睡眠定时的「播完当前歌曲」选项时，保持原有结束时间。
- 本地扫描过程中分批显示音质徽标，复用媒体库码率及 FLAC 文件头信息以减少重复读取。改进本地文件失效及音频标签写入失败时的原文件保护。
- 减少下载进度、队列断点的写盘开销，降低切换曲目与播放歌词时的界面负担。改进歌词缓存及音源脚本的文本处理。
- 改善小窗口和大字号下抽屉的滚动操作，补齐深色、墨水屏、桌面歌词和选择控件的无障碍表现。

【备份与同步】

- 改进读取 WebDAV 备份的容错，暂时的网络错误会重试。恢复失败时保留上一份健康的资料库快照，听书断点在成功落盘后生效。
- 保护正在同步的听书断点，减少重复同步，保留以「file:」或「content:」开头的曲目和歌单标题。

### 提交追溯

Android 版本号为 0.3.0，versionCode 为 30。完整提交区间见 [android-v0.2.9 至 android-v0.3.0][Android 0.3.0]。

- 发现页推荐、跨平台同曲去重及推荐队列。[`e10f821`](https://github.com/Raving4934/Melora/commit/e10f8214ee4ac019e271d55c0098977bdf5cf2b2)、[`02adc31`](https://github.com/Raving4934/Melora/commit/02adc3124e72ca7d30ef1b6359df3b9c486c28c1)、[`d914b6f`](https://github.com/Raving4934/Melora/commit/d914b6f788350d716b4daa18f228fe05ebd1c4e5)
- QQ 音乐有声榜、小说分类书库及听书分页。[`5063ca5`](https://github.com/Raving4934/Melora/commit/5063ca5c585e634cdaeadc59f117ca3d22b3ccd7)、[`f5d2611`](https://github.com/Raving4934/Melora/commit/f5d2611753836e1e7ea504db1b5832d1c30f3c38)、[`f1bf9e7`](https://github.com/Raving4934/Melora/commit/f1bf9e713de00b0b0c94903a43000366b7a7e092)、[`1c0f960`](https://github.com/Raving4934/Melora/commit/1c0f9604d39b2390e14e068fdd74cd7395e7efb6)、[`ae419d4`](https://github.com/Raving4934/Melora/commit/ae419d42280e8a65e0c6acf3ee4241a42b2ebd2a)
- 听书首页布局、窄屏换行和平板卡片。[`ad80c14`](https://github.com/Raving4934/Melora/commit/ad80c142fdf28f7b260defef9467bc3188249b86)、[`fe5d962`](https://github.com/Raving4934/Melora/commit/fe5d962746328a0dbc92d10113a346ce2604bd64)、[`2a78307`](https://github.com/Raving4934/Melora/commit/2a783072cb40469ad5e0d4cddef8f0ccab351140)
- 歌单同步顺序、预览、酷狗排序和搜索修复、新版分页。[`5c783e0`](https://github.com/Raving4934/Melora/commit/5c783e0eaeb546f23897234db44b352b24943542)、[`0ef8352`](https://github.com/Raving4934/Melora/commit/0ef835215017f15b4a346a03fe73bd7481d4ed89)、[`6483d8e`](https://github.com/Raving4934/Melora/commit/6483d8e906295d28272319a4a794c21d698ef19b)、[`d7e892d`](https://github.com/Raving4934/Melora/commit/d7e892d06e737ba0ce556ccf15963e0a0ab1eedb)、[`1bb1a92`](https://github.com/Raving4934/Melora/commit/1bb1a9240e6232e09117c9057c3e58d0f1341600)、[`de5a5d6`](https://github.com/Raving4934/Melora/commit/de5a5d6d0362f507b83c1a086ba992fec3c425f2)
- 队列恢复、睡眠定时、本地扫描及下载写盘。[`6f263b2`](https://github.com/Raving4934/Melora/commit/6f263b23f61146b4b5dd1ad81cb017280402ca3e)、[`276f8f3`](https://github.com/Raving4934/Melora/commit/276f8f3fe7241665ac8ce8bbf4f07ad632f8bccd)、[`824cc74`](https://github.com/Raving4934/Melora/commit/824cc7484d44a3808b8701e22d1b6a1812e1ab81)、[`5c00a7a`](https://github.com/Raving4934/Melora/commit/5c00a7a4fce6d2f9fc3b6b1c3663251abd35dcc9)、[`ee4ced3`](https://github.com/Raving4934/Melora/commit/ee4ced356d80aa77034d17021660d679d2a54f30)、[`c395446`](https://github.com/Raving4934/Melora/commit/c39544682395865b8f04ba08f00a7f47142a91b7)
- 界面流畅度、抽屉、无障碍和主题。[`0677e2a`](https://github.com/Raving4934/Melora/commit/0677e2af428f0d0e8af65ccf50b0da772873e228)、[`a08780b`](https://github.com/Raving4934/Melora/commit/a08780bf51e16620aa7e3056e7a695857b5cd072)、[`26cbc1e`](https://github.com/Raving4934/Melora/commit/26cbc1e1bb7c8cc118d456569b4f9a464c8e7a9b)、[`34ba1ec`](https://github.com/Raving4934/Melora/commit/34ba1ec7601eecf8a1cc3b39a0db460437f7662b)、[`3883cf7`](https://github.com/Raving4934/Melora/commit/3883cf778e73ae497a32482bdd2300a2f859be0e)
- 备份恢复和 WebDAV 同步。[`442c13b`](https://github.com/Raving4934/Melora/commit/442c13be17bdf89db51205209fb0669fcf32fe2b)、[`72cbb54`](https://github.com/Raving4934/Melora/commit/72cbb54ab4a8d7fa25b7dc7959a1a20ff4a13b2e)、[`323941a`](https://github.com/Raving4934/Melora/commit/323941af3d26f323ccd1a1674c34cf5ffbcc19e4)、[`1beeed1`](https://github.com/Raving4934/Melora/commit/1beeed1569e5162188ad5479090bc6f3260275f3)、[`0c53557`](https://github.com/Raving4934/Melora/commit/0c53557135f388b4930903e2217cf240cc80c456)、[`34710b3`](https://github.com/Raving4934/Melora/commit/34710b308164890b99bf9b19f9406bf5f10e4f06)
- 音源脚本和构建依赖。[`f720274`](https://github.com/Raving4934/Melora/commit/f7202741e66c31339d651140247d4e595a84b51c)、[`42d3355`](https://github.com/Raving4934/Melora/commit/42d3355ef2f3586fbbebc4df944f65bad598d911)、[`33ea734`](https://github.com/Raving4934/Melora/commit/33ea734a0d83de29ec2051cbd51f38f0611b6db5)

## [0.2.9] - 2026-12-01

### 安卓客户端

【稳定性与启动诊断】

- 修复系统动画倍率非 1×（如 0.5×、关闭动画或 1.5×）时，冷启动和黑胶封面首次读取动画倍率导致闪退的问题。
- 修复跨安装恢复界面状态、状态解包失败、启动设置异常旧值以及旧队列断点类型不兼容导致的启动异常与后台任务失败。
- 新增按需保存启动与崩溃诊断日志的功能；关闭开关后若上次清理未完成，重开应用会自动继续清理残留日志。

【备份、恢复与同步】

- 支持分项 ZIP 备份与选择性恢复。可在「同步与备份」中分别设置「备份时跳过」和「恢复时跳过」，选定备份后直接按跳过规则恢复。
- WebDAV 同步记录迁移至独立子目录，避免与备份文件混放。收藏和歌单按身份去重，音源导出文件自动附带时间戳。

【本地音乐与媒体库】

- 支持在播放前读取本地音频采样率、码率与位深（复用 FLAC STREAMINFO 解析）并分批更新索引，补全无损音质徽标并保留标签读取重试，减少大曲库索引写入开销。
- 切换出本地歌曲页后扫描仍继续在后台执行并同步进度，并妥善处理本地索引写入失败。

【播放队列、歌单与界面】

- 播放队列保留播放器真实顺序并自动滚动定位当前歌曲，下滑可回看历史曲目，修复队尾留白与边界回弹被重复定位打断的问题。
- 改进源歌单更新合并：源接口返回不完整详情时保留旧曲目与顺序，不误删歌曲并在预览中提示部分更新。保留歌单页首屏忙碌期间的上滑续页请求。
- 统一全局底部抽屉把手外观并补齐中英文无障碍名称与操作；重塑「备份/恢复时跳过」抽屉（分组卡片、跳过计数、复选框及底部操作栏），并适配短窗口与系统大字号。

### 提交追溯

Android 版本号为 0.2.9，versionCode 为 29。完整提交区间见 [android-v0.2.8 至 android-v0.2.9][Android 0.2.9]。

- 动画倍率初始化闪退、启动状态容错与诊断日志。[`c898960`](https://github.com/Raving4934/Melora/commit/c898960f9293c02d15b31034fd304c7bebe2d308)、[`5df3ac8`](https://github.com/Raving4934/Melora/commit/5df3ac88d7227eb92402983fa5b5fca8c18d101f)、[`6653acd`](https://github.com/Raving4934/Melora/commit/6653acdf749e946383d5fa915ebe04652b3f2169)、[`ca9dd47`](https://github.com/Raving4934/Melora/commit/ca9dd47e8a542c574d6c79353067b88e60f1bcfa)、[`924f5bc`](https://github.com/Raving4934/Melora/commit/924f5bcd23118cb118bbfffb8498994944f27d31)、[`8e368eb`](https://github.com/Raving4934/Melora/commit/8e368eb0f44c3cc6d542fdec14b058c4cbd4b0b9)、[`49305b8`](https://github.com/Raving4934/Melora/commit/49305b8db4b75fe6994bcb3aaacc65c59f4f1f4a)、[`46e4f84`](https://github.com/Raving4934/Melora/commit/46e4f84c6fc5e522690aa083421477510d91dbc1)、[`8a6a315`](https://github.com/Raving4934/Melora/commit/8a6a3150f0fb649e994e241a642b6e5124a0f239)
- 分项 ZIP 备份、选择性恢复、WebDAV 子目录同步、去重与音源导出时间戳。[`ddacbdd`](https://github.com/Raving4934/Melora/commit/ddacbdd65882d14466b2dcc62cb8118ffaf3e1dd)、[`3c9ff6b`](https://github.com/Raving4934/Melora/commit/3c9ff6ba16af8dd30e703b12002518ae96518878)、[`88a8e40`](https://github.com/Raving4934/Melora/commit/88a8e40647100f787216b90501ff8e723bf02c41)、[`b281008`](https://github.com/Raving4934/Melora/commit/b281008b6ab718c8367347142d464d57c5f75b01)、[`1df05fc`](https://github.com/Raving4934/Melora/commit/1df05fc580f5ac27261c39f48307d3f8f027572e)
- 本地音频规格预读、无损徽标、分批发布与后台扫描续行。[`648791e`](https://github.com/Raving4934/Melora/commit/648791eddb296574931d0e054a155c8d039b2ead)、[`6500bbb`](https://github.com/Raving4934/Melora/commit/6500bbb936c61563035cf088f79c5a07789c3cf8)、[`d198147`](https://github.com/Raving4934/Melora/commit/d198147121112e9105949c3e8ae015d939538aa4)、[`921685d`](https://github.com/Raving4934/Melora/commit/921685d3aecdc7585c0a4efaaceb418906dc18f2)、[`838836c`](https://github.com/Raving4934/Melora/commit/838836c092b76c9389106a3abb69beb6af82d3a5)、[`734f368`](https://github.com/Raving4934/Melora/commit/734f36821c4ff3defe2c6a3648fab7e332bdec22)
- 播放队列顺序定位、源歌单不完整更新合并、首屏续页及底部弹层打磨。[`eb8a8c3`](https://github.com/Raving4934/Melora/commit/eb8a8c308c662e518ab2a86b8e7937b203b49e64)、[`2fcd770`](https://github.com/Raving4934/Melora/commit/2fcd7703d9e744afc1f0cf60e565da8f6db2d70a)、[`fe491e4`](https://github.com/Raving4934/Melora/commit/fe491e4d0aff084f4e9522045c0f460b1eb115ad)、[`ec15de8`](https://github.com/Raving4934/Melora/commit/ec15de82e5fe168a946237423c7ce905acf13dd8)、[`375ce2c`](https://github.com/Raving4934/Melora/commit/375ce2ceb73299b2f1d104c8ba4e5ff10d9ff5c2)、[`cb214b3`](https://github.com/Raving4934/Melora/commit/cb214b33c50bb6faab4655a1c140da3eb693a702)

## [0.2.8] - 2026-11-29

### 安卓客户端

【播放队列与歌词】

- 歌曲和听书分别记忆播放倍速，重开后仍会恢复。用加减按钮可调至最高 3×，并改善播放中切换倍速时的瞬间杂音。

- 在歌单、榜单、我喜欢和本地歌曲列表中点一首歌，就能从这首开始顺序播放当前列表。列表加载新一页后，再次点歌会补入新曲，并保留手动排队的顺序。搜索结果和最近播放仍可单曲插播，听书继续按章节断点续听。
- 「播放设置 → 通知栏与蓝牙」新增独立的「蓝牙歌词」开关，默认关闭。通过蓝牙播放时，支持显示曲目标题的车机和其他接收设备可逐行显示歌词。
- 修复听书或听歌中途声音消失、进度仍在走的问题。检测到音轨停止输出时，播放器会尝试从最后确认出声的位置恢复。
- 歌词页和沉浸封面都能上下滑动选句，点时间从该句起播，点当前句暂停或继续。浏览沉浸封面时可以留在原页操作。

【音质与自定义音源】

- 播放和下载的音质偏好新增「母带优先」。音源支持时优先请求母带，不可用时自动降级。音质菜单增加短徽标，方便区分档位。
- 改进切歌和自动换源。脚本可并发请求，单个平台的故障独立处理。多个源竞争时会核对音频格式和可识别的试听片段，优先选用符合音质偏好的完整资源。
- 「有效性测试」可一次检查脚本协议和各平台的实际播放链接，分别显示结果及错误详情。通过链接导入的音源可以检查更新，导出后再导入也能继续使用原链接更新。

【封面与界面】

- 底部播放条与播放页共享封面，展开、收回以及快速切歌时交接更平滑。新封面长时间未到时会显示占位音符，避免一直显示上一首的封面。
- 改善浅深主题混搭时占位音符的对比度。缺图时，封面选择器用轮廓区分方形和圆形。大屏按实际展示尺寸加载封面。
- 统一搜索、歌单和发现等页面的音源名称显示，补齐墨水屏模式的菜单图标，并修复桌面歌词首次显示时字号、背景等设置未及时生效的问题。

【下载、媒体库与备份】

- 支持导入酷狗 gcid 个人歌单分享链接。大歌单可分页读取，导入结果分别统计重复歌曲和不可用条目。
- 修复播放本地歌曲时重复提示信息已补全，以及刷新列表时封面和音质徽标闪动的问题。

- 下载按实际音频格式保存并写入标签，升级音质时会校验候选文件，避免用试听片段替换原文件。关闭歌曲菜单后，已提交的下载可继续进行。
- 本地扫描遇到外置存储暂不可访问时保留已有记录，减少重复读取标签。排序面板可切换升降序，并显示当前选项。
- 整包备份包含听书断点和歌单自动更新设置。恢复失败时可回滚。改进 WebDAV 凭据失效后的重新保存，以及自动备份对目标目录写权限的检查。

### 提交追溯

Android 版本号为 0.2.8，versionCode 为 28。完整提交区间见 [android-v0.2.7 至 android-v0.2.8][Android 0.2.8]。

- 播放队列、蓝牙歌词和音轨恢复。[`41ebe4d`](https://github.com/Raving4934/Melora/commit/41ebe4da562e7fbbcbd0a660482a121406bfb2f5)、[`5c20ad5`](https://github.com/Raving4934/Melora/commit/5c20ad55df307383efb7dd57f58bffc9ccce16b9)
- 沉浸歌词浏览与跳播恢复。[`7810395`](https://github.com/Raving4934/Melora/commit/78103952fa931f77a08e378f57fa4d23bd126d98)、[`c151bc3`](https://github.com/Raving4934/Melora/commit/c151bc39f085474fb89355d486faea0311bd4a0d)
- 母带偏好、并发请求、音质核对与换源。[`7fe1231`](https://github.com/Raving4934/Melora/commit/7fe12312f28ba7042bfe193b3f265007fb57ba82)、[`1a2f1c9`](https://github.com/Raving4934/Melora/commit/1a2f1c90a53c9ad0d9f3bdb7c4d3642edafae457)、[`897aca3`](https://github.com/Raving4934/Melora/commit/897aca3aab560c8097ae5f60503c35f00479fe27)
- 音源有效性测试、在线更新及导出回导。[`f43c1e3`](https://github.com/Raving4934/Melora/commit/f43c1e3d045961b8e03d2bb9cc63967bc4a10f68)、[`ea83aec`](https://github.com/Raving4934/Melora/commit/ea83aeca5aaedf52524fcbcf0a3ab7a2f6d027bc)、[`cc6c8a7`](https://github.com/Raving4934/Melora/commit/cc6c8a749bafda64cc2997b0190478832c2c63a1)
- 播放封面交接、设备主题与页面入口。[`7536c2c`](https://github.com/Raving4934/Melora/commit/7536c2cd2838c06e7dccc9551e2587624ac9b47b)、[`838d4a1`](https://github.com/Raving4934/Melora/commit/838d4a1849c876fa8d4031c0be693d9c17200d66)、[`da782b9`](https://github.com/Raving4934/Melora/commit/da782b9511bce996fcc404b61d405f9d15991b2f)
- 音频文件格式、媒体库、桌面歌词与备份恢复。[`a331bb2`](https://github.com/Raving4934/Melora/commit/a331bb29ddad64ad3c48566390c657958a66c7e8)、[`897aca3`](https://github.com/Raving4934/Melora/commit/897aca3aab560c8097ae5f60503c35f00479fe27)、[`e772915`](https://github.com/Raving4934/Melora/commit/e7729155fdae8b40d8ace382c1206e59bf4f4812)

## [0.2.7] - 2026-11-27

### 安卓客户端

【播放与歌词】

- 优化手机横屏、平板和大屏的播放布局。宽屏底部播放条支持直接切歌和拖动进度，横屏播放页将封面与控件、歌词或音频信息分栏展示。
- 修复调整窗口宽度或切换分栏布局时，播放器偶尔崩溃的问题。
- 改进进出沉浸播放时封面和歌词的过渡，当前歌词退出时平滑收回预览区。使用系统手势导航时，从屏幕边缘滑动一次即可退出沉浸。
- 新增黑胶唱片换碟动效，优化换歌时封面的交接、唱臂动作和进度环层级。
- 优化逐字歌词高亮、换行和间奏提示，区分普通歌词页与沉浸歌词的样式。

【外观与设置】

- 新增「墨水屏模式」。可在「其他设置」开启黑白高对比界面，减少动效，歌词按句刷新。
- 基本设置新增「行为」分组。Android 13 及以上可在「模糊组件」中选择关闭、只模糊标题栏或模糊所有受支持组件。统一浅色和深色主题下抽屉、弹窗和分类标签的配色。
- 歌曲列表和批量操作区随窗口宽度调整。歌单和听书详情在宽屏下支持双栏展示。

【搜索、歌单与听书】

- 歌曲、歌单和听书分别提供搜索联想，结果滑动到底部时自动加载。聚合搜索遇到部分音源请求失败时，其他音源仍可继续翻页，失败页可重试。
- 改进歌单广场的分页，修复网易云歌单详情缺曲及分页顺序问题。
- 听书选集适配长目录和大字号，定位当前章节或跳转到搜索命中的章节后，目录显示对应位置。

【资料库、同步与备份】

- WebDAV 同步遇到暂时无法读取的设备记录时，保留该设备最近一次完整记录。本地播放历史按上限整理时，在线历史独立保留。
- 写完本地和 WebDAV 备份后回读校验，重试时继续处理同一备份。网络备份等待重试时，仍会处理到期的本地备份。
- 修复本地扫描失败时音乐库被清理、系统删除授权返回后操作中断、删除本地曲目后播放断点错配的问题。改进音频缓存查找与重复下载。
- 修复从系统文件选择器返回后设置页丢失、音源导出中断的问题。恢复备份时同步加载音源，音源管理补齐读屏名称。
- 从系统安装授权页返回后可以继续当前更新。撤销悬浮窗权限后，应用会同步关闭桌面歌词。

### 提交追溯

Android 版本号为 0.2.7，versionCode 为 27。0.2.5 和 0.2.6 两个候选均在设备回归阶段停止发布。完整提交区间见 [android-v0.2.4 至 android-v0.2.7][Android 0.2.7]。

- 修复窗口切换时的分页越界，校准墨水屏进度测试的快照时序。[`9d6bf3a`](https://github.com/Raving4934/Melora/commit/9d6bf3ae15cf02e85fa01d7a566a89dddc654f48)、[`34ef20d`](https://github.com/Raving4934/Melora/commit/34ef20d21f55e8d0f7324a524feb02f5b19d772d)、[`685ee8e`](https://github.com/Raving4934/Melora/commit/685ee8ea788b451406dce60c2598501147d7c0bd)
- 横屏和平板播放器、进出沉浸动效及侧滑返回。[`d754ff3`](https://github.com/Raving4934/Melora/commit/d754ff3c157ae54ebe629f6ffbeff61043e0a393)、[`6e8a72c`](https://github.com/Raving4934/Melora/commit/6e8a72c4f0876bdf8041ab8bc738524591705285)、[`8aeb9b8`](https://github.com/Raving4934/Melora/commit/8aeb9b8576e075e88663d4c71e462c69f9b849bf)、[`80d6e31`](https://github.com/Raving4934/Melora/commit/80d6e3140fbd3191026d23f44a7ec4b56056efde)
- 黑胶换碟、进度环层级、逐字歌词及墨水屏模式。[`c1f4952`](https://github.com/Raving4934/Melora/commit/c1f495269db434ddea8bed69483bc128a30a6690)、[`c7f17eb`](https://github.com/Raving4934/Melora/commit/c7f17ebf0d7797a2365996be589991990ebce665)、[`32d67bf`](https://github.com/Raving4934/Melora/commit/32d67bf821657149d9801e2cbe4f19a022873a8e)、[`805858a`](https://github.com/Raving4934/Melora/commit/805858ad3d017be96ce3ed85ace32160941c711c)
- 组件模糊、主题配色、大屏列表及详情。[`426a274`](https://github.com/Raving4934/Melora/commit/426a2740838f297ea711a8c07b5d19ce30775b4d)、[`2578bca`](https://github.com/Raving4934/Melora/commit/2578bca0f77400573eee2ae719f52d7a91b46bcd)、[`b0246d5`](https://github.com/Raving4934/Melora/commit/b0246d5488bdbbe33bd8a3a941e479af5f373928)、[`8bcd4d7`](https://github.com/Raving4934/Melora/commit/8bcd4d7d89181a18800b6833b5dcd7e38d993232)
- 搜索联想与续页、歌单广场、网易云歌单和听书目录。[`aff4a66`](https://github.com/Raving4934/Melora/commit/aff4a6699a019a65b50fce9358d0ef314ef0cb5f)、[`285b074`](https://github.com/Raving4934/Melora/commit/285b0743d5f9e06b8178ab5504ab6d8eebccd86d)、[`2669ae0`](https://github.com/Raving4934/Melora/commit/2669ae0970e0b4613d36f08d96350a6eb0e8f67e)、[`ac870f5`](https://github.com/Raving4934/Melora/commit/ac870f592935bf982d33975cc0a23288688662c7)、[`e171cdd`](https://github.com/Raving4934/Melora/commit/e171cdd0e77066ab081bb518f4e39ff97d1c23b3)、[`0925bd4`](https://github.com/Raving4934/Melora/commit/0925bd4069b6c1de2afafc1c7d5f6f5b0d87f0cf)
- 多设备记录保护和备份校验、重试。[`9483c16`](https://github.com/Raving4934/Melora/commit/9483c1652775eb418eb199f30b84de43b161f276)、[`e6f4290`](https://github.com/Raving4934/Melora/commit/e6f42901d83916fddbc0aa749a731a05ce7e89f3)、[`00ef057`](https://github.com/Raving4934/Melora/commit/00ef057f123e3fdc501a36bf793a025c8a3b53d6)、[`0be52d8`](https://github.com/Raving4934/Melora/commit/0be52d86406e6fae07f4f26cc6f403bb0280ca7f)
- 本地扫描和删除授权、系统文件选择器、桌面歌词与安装授权恢复。[`82df22b`](https://github.com/Raving4934/Melora/commit/82df22bb3e9f0db5e08cbe812e2d0c061325cb97)、[`015aabe`](https://github.com/Raving4934/Melora/commit/015aabe17dff41f845e03594f7b4336c996d3268)、[`b609300`](https://github.com/Raving4934/Melora/commit/b609300fd49db5315cd2760b45bf098688b65276)、[`c0f85fc`](https://github.com/Raving4934/Melora/commit/c0f85fc797ded7e4e36df8d0e77933ba9f16f0e8)、[`55a0e79`](https://github.com/Raving4934/Melora/commit/55a0e795e035a436b8ba6b5229eb19d2cf0a2101)

## [0.2.4] - 2026-11-25

### 安卓客户端

【同步与备份】

- 新增「同步与备份」。可以选择本地备份目录，手动或每日自动备份到本地、WebDAV 或两者，也可仅保留最新本地备份。网络恢复列表显示可用的设备型号和应用版本。
- 在设备上保存同一 WebDAV 目录后，开启「同步我的记录」即可同步收藏、自建和收藏歌单、最近播放与听书断点。离线修改会在连网后尝试合并，无法自动判断的冲突可以逐项选择要保留的版本。
- WebDAV 表单填写后即可测试目录读写和列举权限。每台设备写入自己的记录文件，基础的目录读写和列举权限即可支持同步。

【播放与听书】

- 最近播放按听书章节分别记录，重回对应章节时可以从该章节的断点继续。选集抽屉改进长目录的搜索和定位，跳转后短暂高亮所选章节。
- 手机横屏播放页重新布局，浏览队列时可以继续使用播放控制。歌曲列表、队列及更多菜单显示当前歌曲的跳动音柱。
- 音质徽标采用「金属铂银」配色和微圆角，默认短标随文字定宽，也可选择「图标+文字」或「双段规格」。播放页音频信息使用细描边双段规格，并显示可识别的位深、采样率、编码和码率。沉浸模式的实际音质以文字显示。
- 修复歌词定位与预取、队尾资源耗尽后的手动重试，以及清理已播曲目时的定位问题。优化通知栏歌词刷新和重复下载的准备流程。

【设置与资料库】

- 关闭「启动时恢复上次页面」后，可指定发现、搜索、排行榜、歌单、听书、本地歌曲或我的列表为启动页面。播放缓存容量可手动输入，设为 0 时不限容量。
- 「其他设置」可分别开启导入歌单自动更新与启动时自动检查软件更新。导入歌单跟随原歌单更新时保留本地的手动增删。
- 修复设置选项菜单弹出时的位置抖动和字号不一致。搜索分页失败时保留已加载结果，并支持重试失败页。在线列表按曲目去重，歌单卡片和详情共用首个可播放目录页。
- 本地扫描只在确认媒体文件已删除后清理关联收藏和播放历史。更新 Android 构建和界面组件依赖。

### 提交追溯（不进入应用内日志）

Android 版本号为 0.2.4，versionCode 为 24。完整 Android 提交区间见 [android-v0.2.3 至 android-v0.2.4][Android 0.2.4]。

- 本地及 WebDAV 备份、快照统一和多设备记录合并。[`e13514c`](https://github.com/Raving4934/Melora/commit/e13514c36d7cb54fc24f5ef9b31799f414e52991)、[`dcecca3`](https://github.com/Raving4934/Melora/commit/dcecca315ac05637f4336231232ec3e4d0d94beb)、[`dbecbbe`](https://github.com/Raving4934/Melora/commit/dbecbbe53140b7603713b79ca0f08c6ab9bc3f6c)
- 听书章节断点、选集定位和目录完整性。[`eeda94e`](https://github.com/Raving4934/Melora/commit/eeda94e0511b34f9069ed65347267644e0b5d24a)、[`0da46d5`](https://github.com/Raving4934/Melora/commit/0da46d59b9c0a05d15eee6196223da0a4317c8a7)、[`6028213`](https://github.com/Raving4934/Melora/commit/6028213a9ded5cabd1cf46d64a0153b40480afcc)
- 手机横屏播放、播放音柱、音质徽标及音频信息。[`74387f3`](https://github.com/Raving4934/Melora/commit/74387f371d18c1c921b766e7a62a32d71de4a4d5)、[`36cc54f`](https://github.com/Raving4934/Melora/commit/36cc54f39dc37f4a240e868ade0dee9864580787)、[`b90ea13`](https://github.com/Raving4934/Melora/commit/b90ea13729bb6c71be42b826f12574ee140873c5)、[`f5ec848`](https://github.com/Raving4934/Melora/commit/f5ec8482810dd2a89191586965852523255b1b3b)、[`1d56363`](https://github.com/Raving4934/Melora/commit/1d56363405ca3481ac6b2afa29ccab6e467fcaf0)
- 启动页面、缓存容量、自动更新开关与弹出菜单。[`91aa30f`](https://github.com/Raving4934/Melora/commit/91aa30f60bf13aaf4b552ac7d2c1465b8b9aa62c)、[`0ad4a1d`](https://github.com/Raving4934/Melora/commit/0ad4a1d9b6fb5cc10a496a472c476ceb7dbeffec)、[`c728207`](https://github.com/Raving4934/Melora/commit/c7282077311a0a319f50fdc5559dae20e812cbe1)、[`2d87241`](https://github.com/Raving4934/Melora/commit/2d87241f79aa41f49304fef5b5ae615b0cc3273a)、[`d19f776`](https://github.com/Raving4934/Melora/commit/d19f77664530d45a62d0236838cd3ac3b1cc5056)、[`f96983b`](https://github.com/Raving4934/Melora/commit/f96983bf2d0b9becf6bacbe38ad7bd8bba8422d7)
- 队列和歌词稳定性、下载准备、搜索分页与本地资料保护。[`c3e2dcf`](https://github.com/Raving4934/Melora/commit/c3e2dcfa974376baece65cf7751fb54dad1b632c)、[`824cc2d`](https://github.com/Raving4934/Melora/commit/824cc2d44e810d2686405c45613fd4bfe83de04b)、[`bb9ae76`](https://github.com/Raving4934/Melora/commit/bb9ae767e87e475fddee1ba49f19b4a06aa599b4)、[`b4db9b9`](https://github.com/Raving4934/Melora/commit/b4db9b993967dde8b29a47ed55fac33c06536618)、[`81be8da`](https://github.com/Raving4934/Melora/commit/81be8da298f4575745e2aff2f244fa3dcd42a25a)、[`ae68072`](https://github.com/Raving4934/Melora/commit/ae68072f9e3dd6b663d941513a30637db7d5f190)

## [0.2.3] - 2026-11-08

### 安卓客户端

【播放稳定性】
- 修复偶发的“进度条在走却没有声音，需要切歌才恢复”：播放中持续无音频输出时会自动恢复当前曲目，保留播放进度与队列。

【兼容性改进】
- 升级构建工具与界面模糊效果组件依赖。

### 提交追溯（不进入应用内日志）

本次仅更新 Android 客户端，版本号 0.2.3 / versionCode 23，沿用正式签名。Web / NAS、FPK 与 Docker 本次不发布。
完整提交区间：[android-v0.2.2...android-v0.2.3][Android 0.2.3]；正文仅归纳该区间的 Android 变更。

- 静音空跑检测与音频输出恢复：[`a22a736`](https://github.com/Raving4934/Melora/commit/a22a736a723924f035f00ec02522d1f754b3e7b4)。
- 依赖升级与 Haze 样式复用：[`ca18405`](https://github.com/Raving4934/Melora/commit/ca1840589b921d5634b7a0395d5fbfe5aa3fd637)、[`9fb67c5`](https://github.com/Raving4934/Melora/commit/9fb67c59a2d9f95aa3fd882debb74935a7ae31a0)。

## [0.2.2] - 2026-11-02

### 安卓客户端

【播放与听书】
- 歌单、专辑和听书详情页的播放按钮跟随播放状态：正在播放时可直接暂停，暂停后继续播放，不再从第一首重播。
- 听书详情页有收听记录时显示“继续收听”，从上次的章节和位置接着听，不再跳回第一章。
- 侧栏“退出乐屿”现在会停止播放、移除通知，并从最近任务中关闭应用。

【音源稳定性】
- 单曲在某个音源不可用时，不再误判整个音源故障；候选音源全部暂时受限时仍会继续尝试。

【兼容性改进】
- 升级构建工具、网络组件和音源脚本运行环境依赖。

### 提交追溯（不进入应用内日志）

本次仅更新 Android 客户端，版本号 0.2.2 / versionCode 22，沿用正式签名。Web / NAS、FPK 与 Docker 同日单独发布 0.1.3。
完整提交区间：[android-v0.2.1...android-v0.2.2][Android 0.2.2]；正文仅归纳该区间的 Android 变更。

- 详情页播放按钮与听书续听：[`3fff531`](https://github.com/Raving4934/Melora/commit/3fff5316b38c81de9cf3fa52bee762c71762239e)。
- 应用退出链路统一：[`3f030c5`](https://github.com/Raving4934/Melora/commit/3f030c5402813173d8aa183ae3975d0f448daaf0)。
- 单曲不可用与音源故障区分、候选熔断修正：[`04f4479`](https://github.com/Raving4934/Melora/commit/04f4479e36b0dc2d7c5d0b1c9c159032c214157a)。
- 依赖与构建工具链升级：[`504c293`](https://github.com/Raving4934/Melora/commit/504c293613998531aaead548082b736a5b2df091)。

## [Web 0.1.3] - 2026-11-02

### Web / NAS、FPK 与 Docker

**播放与下载**
- 修复部分音源返回较长播放地址时无法播放或下载的问题。

**依赖与运行环境**
- 升级 Web 与服务端依赖，更新 Node.js 26.13.0 与 Alpine 3.24.3 容器基础镜像。

**安装与升级**
- Docker 镜像：`ghcr.io/raving4934/melora:0.1.3`，支持 `linux/amd64`、`linux/arm64`。
- fnOS 安装包：`melora-0.1.3-linux-amd64.fpk`、`melora-0.1.3-linux-arm64.fpk`，附 SHA-256 校验文件。
- Docker Compose 默认镜像版本同步更新为 `0.1.3`。

### 提交追溯（Web / NAS）

本次仅发布 Web / NAS、FPK 与 Docker；Android 客户端单独发布。
完整提交区间：[v0.1.2...v0.1.3][Web 0.1.3]；下列内容仅归纳该区间的 Web / NAS 变更。

- 服务端接受有界长资源标识并保留完整哈希身份：[`cd00c65`](https://github.com/Raving4934/Melora/commit/cd00c652896f2a890ea7f021f1eef501a8242a05)。
- Web、服务端依赖与构建工具链升级：[`504c293`](https://github.com/Raving4934/Melora/commit/504c293613998531aaead548082b736a5b2df091)。

## [0.2.1] - 2026-10-22

### 安卓客户端

【大屏适配】
- 优化超大屏车机和平板的界面比例，让文字、侧栏和播放控件大小更协调。
- 调整卡片网格、排行榜及设置页布局，改善窗口缩放时的内容对齐和浏览位置保持。
- 统一大屏弹窗与底部抽屉的尺寸和手势响应。

【播放与队列】
- “下一首播放”重复操作不再重复添加歌曲，队列中已有歌曲会移至下一首。
- 修复随机播放、播放服务重建及听书切换后指定下一首失效的问题，保留当前进度与播放状态。
- 隔离重建前后的媒体通知，避免旧通知延迟清理时中断新会话播放。

【在线内容】
- 修复排行榜切换音源时旧结果、加载状态或错误提示覆盖新页面的问题。
- 发现页推荐内容为空时提供提示和重试入口，关闭下拉刷新后仍可重试。

【兼容性改进】
- 升级客户端依赖与音源脚本运行环境，完善歌词解码兼容性。

### 提交追溯（不进入应用内日志）

本次仅更新 Android 客户端，版本号 0.2.1 / versionCode 21，沿用正式签名。Web / NAS、FPK 与 Docker 保持 0.1.2。
完整提交区间：[android-v0.2.0...android-v0.2.1][Android 0.2.1]；正文仅归纳该区间的 Android 变更。

- 大屏布局、窗口缩放与弹层适配：[`f483b9f`](https://github.com/Raving4934/Melora/commit/f483b9f7bb88ff7a36fec32005a90609af423be9)、[`c795bc8`](https://github.com/Raving4934/Melora/commit/c795bc8d23070ef2a298ef3e478feadbc860b2f3)。
- 下一首幂等编辑、随机顺序与恢复：[`e7b4924`](https://github.com/Raving4934/Melora/commit/e7b4924f6da457da7c0fe9322f75b274808a81f7)。
- 排行榜请求隔离与发现页空态：[`c6616fb`](https://github.com/Raving4934/Melora/commit/c6616fb6f4e4e86e52e97b0fa2399e504b3a29cf)、[`926bbdd`](https://github.com/Raving4934/Melora/commit/926bbdd94b26dbcd89791212f38147ebf9e20f3a)。
- 依赖升级及运行时兼容迁移：[`103b714`](https://github.com/Raving4934/Melora/commit/103b714fb453f38c476209b4d9950d5a8274edd8)。
- 设备测试与 SDK、网络前置检查：[`87b8342`](https://github.com/Raving4934/Melora/commit/87b834277ab993e5a8d486da10970156a41e3367)、[`79350bc`](https://github.com/Raving4934/Melora/commit/79350bc760d583689eeab84bd31c9c85b3ca8978)、[`b44772d`](https://github.com/Raving4934/Melora/commit/b44772d4bd36d8e0e7ef26b5b6582d2580501f2d)、[`dae07ff`](https://github.com/Raving4934/Melora/commit/dae07ff09c6ba866eac4ab371bb0ed3e668f0f28)。

## [Web 0.1.2] - 2026-10-22

### Web / NAS、FPK 与 Docker

**界面与播放**
- 修复刷新登录页时的闪烁和顶栏短暂露出。
- 登录会话失效后立即停止播放，清理旧队列与私有页面状态。
- 收藏歌曲、歌单和听书后及时更新按钮与计数，后台刷新失败不再回退到旧状态。
- 清空播放历史后同步清除各分类记录与计数，避免刷新失败时旧记录重新出现。

**下载与稳定性**
- 下载入队采用最新设置，同时保留本次请求明确指定的音质和附加文件选项。
- 修复下载列表筛选无法识别“写入元数据”状态的问题。
- 完善音源脚本取消与超时处理，统一下载设置入口并保留旧任务恢复能力。
- 升级 Web、服务端及构建依赖，更新 Node.js、Go 与容器基础镜像。

**安装与升级**
- Docker 镜像：`ghcr.io/raving4934/melora:0.1.2`，支持 `linux/amd64`、`linux/arm64`。
- fnOS 安装包：`melora-0.1.2-linux-amd64.fpk`、`melora-0.1.2-linux-arm64.fpk`，附 SHA-256 校验文件。
- Docker Compose 默认镜像版本同步更新为 `0.1.2`。

### 提交追溯（Web / NAS）

本次仅发布 Web / NAS、FPK 与 Docker；Android 正式版本仍为 0.2.0。
完整提交区间：[v0.1.1...v0.1.2][Web 0.1.2]；下列内容仅归纳该区间的 Web / NAS 变更。

- 登录页与会话失效收尾：[`cc63eef`](https://github.com/Raving4934/Melora/commit/cc63eef93c79a850b972c5c0a9906bec9262d80c)、[`8530bfc`](https://github.com/Raving4934/Melora/commit/8530bfc67a8e9cdf35083402c1b50c1cc42dd6a0)。
- 收藏与历史状态一致性：[`190e877`](https://github.com/Raving4934/Melora/commit/190e8776bcdb3e11ba44ab0d5507e8194df4bf2c)、[`b8cdc51`](https://github.com/Raving4934/Melora/commit/b8cdc51843a36a97239bd96e8ea061bd9a6fe040)。
- 下载设置快照、状态筛选与退役空接口：[`bf3d86d`](https://github.com/Raving4934/Melora/commit/bf3d86d341d85f5caf04aeb42f3d4cee5f515c32)、[`b137e5a`](https://github.com/Raving4934/Melora/commit/b137e5a8354a565341ac6b20fce31b4380a0f642)、[`b757a91`](https://github.com/Raving4934/Melora/commit/b757a916984fcfd5880bd4501110f9920d06fc59)。
- 音源运行时取消及依赖升级：[`0d6b851`](https://github.com/Raving4934/Melora/commit/0d6b851c8d2fbea7867fe0c078bf1a50d5bfa65f)、[`103b714`](https://github.com/Raving4934/Melora/commit/103b714fb453f38c476209b4d9950d5a8274edd8)。

- 同号版本的通道日志隔离：[`1e22d7d`](https://github.com/Raving4934/Melora/commit/1e22d7d9cd8d0a04eb27e1764a9f13ecea3609d2)。

## [0.2.0] - 2026-10-16

### 安卓客户端

【新增设置】
- 新增启动页恢复开关，关闭后默认进入本地歌曲。
- 音频缓存支持 1–10G 调节，每 0.5G 一档，滑动时提供振动反馈。

【播放与听书】
- 修复部分设备后台、熄屏播放卡顿，以及睡眠定时提前截断歌曲尾声的问题。
- 修复拖动进度时切歌造成错误跳转、取消迷你播放器滑动仍触发切歌的问题。
- 修复歌单翻页异常，以及听书新增章节无法继续加载的问题。

【稳定性改进】
- 扫描时保留临时离线存储的已有条目；标签补全保留原有封面和歌词。
- 完善备份恢复失败后的处理，避免旧恢复记录影响后续保存的数据。
- 修复音源更新不生效，以及在线歌单、歌词缓存异常。

### 提交追溯（不进入应用内日志）

本次仅更新 Android 客户端，版本号 0.2.0 / versionCode 20，沿用正式签名。Web / NAS、FPK 与 Docker 版本不变。
完整提交区间：[android-v0.1.10...android-v0.2.0][Android 0.2.0]。

- 启动页与缓存设置：[`0bca591`](https://github.com/Raving4934/Melora/commit/0bca59155bed2f200ab71f4c21d943b46ae8c837)。
- 后台、熄屏音频调度：[`9f13bf7`](https://github.com/Raving4934/Melora/commit/9f13bf790df73644ef8235fb8dd040bfcc821587)。
- 扫描、标签写入、恢复、缓存清理、歌单分页、听书续播与播放手势：[`d27abaf`](https://github.com/Raving4934/Melora/commit/d27abaf7f7361cfb837378eaf08ac303ee256ad2)。
- QuickJS 异步请求隔离与音源更新、退役：[`3dea1a5`](https://github.com/Raving4934/Melora/commit/3dea1a531cf1ed055d5c00a708bbd5f451bbf7c0)、[`1818a04`](https://github.com/Raving4934/Melora/commit/1818a047931fe06fa4eb7f3e7e72246d6f21d039)。
- 离线媒体保护与文件版本合并：[`ee9ffd5`](https://github.com/Raving4934/Melora/commit/ee9ffd596cff220904240b8be1180e37eaa31f44)。
- 恢复标记与事务日志清理：[`93efe2b`](https://github.com/Raving4934/Melora/commit/93efe2bb9fb72ff7317dc413ff1728064c51d4ff)。
- 在线 SDK 缓存与睡眠定时：[`1104598`](https://github.com/Raving4934/Melora/commit/110459814fb475bbbaa6ae4d80b5d6350f244dd7)、[`229551a`](https://github.com/Raving4934/Melora/commit/229551a1d0a8ecc070d2a24a92978f2cf0e1953b)。
- 设备网络前置、APK 安装诊断、动画测试前提与发布恢复：[`09e61ca`](https://github.com/Raving4934/Melora/commit/09e61cae109114886520949a686cc2cda3e97b84)、[`37826b0`](https://github.com/Raving4934/Melora/commit/37826b05a9ffb5bf09a8460ee6c300bc5dd1182b)、[`4efc598`](https://github.com/Raving4934/Melora/commit/4efc59826872a16f0ca06f71c928267a71d3d5f6)、[`94b5bb3`](https://github.com/Raving4934/Melora/commit/94b5bb3ac23e6dca36d177c19ed719e7534cfc7f)。

- CI 镜像下载断线的有限重试与诊断保留：[`8aaccfd`](https://github.com/Raving4934/Melora/commit/8aaccfd4cee922286d8903bc9225a8e45623bca3)。

## [0.1.10] - 2026-10-11

### 安卓客户端

> 本次仅更新 Android 客户端至 0.1.10（versionCode 19）；Web / NAS、FPK 与 Docker 维持 0.1.1。沿用正式签名，可保留数据覆盖升级。

【播放与歌词】
- 修复上下滑动歌词、停止惯性滚动及多指操作时误触跳转播放进度的问题；浏览歌词期间暂停自动跟随，保留正常点击定位与 mini 歌词交互。([ad867df](https://github.com/Raving4934/Melora/commit/ad867df39b8982faa2242708870deff938ae1358))
- 修复关闭迷你歌词后方形封面偏下的问题，重新平衡封面上下留白；切换迷你歌词开关时保持播放控制区位置稳定。([e1db42d](https://github.com/Raving4934/Melora/commit/e1db42d91b6364f8f4071fd36cd98362b140af18))
- 修复平板分屏时封面偏左，以及较宽分屏误用手机横屏布局导致封面下沉、歌词缩成一行的问题；调整窗口大小时保留歌词页面与播放状态。([e1db42d](https://github.com/Raving4934/Melora/commit/e1db42d91b6364f8f4071fd36cd98362b140af18))
- 明确“保持屏幕唤醒”设置的作用范围：全屏播放页保持亮屏，不改变原有开关行为。([84205a2](https://github.com/Raving4934/Melora/commit/84205a27542e4997831f55e4800eba5d52d6fb1e))

【界面与验证】
- 修正模糊标题栏渐变的覆盖范围，避免未滚动时遮盖首条歌曲，补充单行、双行标题栏及不同窗口尺寸的布局回归。([b2f49ba](https://github.com/Raving4934/Melora/commit/b2f49baf1f5619bb06a59193f9abc1ecd71bd0f8))
- 修复下载相关测试在记录尚未发布时就断言的时序问题，提高 Android CI 稳定性。([1acbea5](https://github.com/Raving4934/Melora/commit/1acbea5456b66d6fcabde64d595083a80f4882ff))

【构建与发布】
- 普通 CI 仅针对 Web 与共享构建输入触发，避免纯 Android 改动重复运行无关检查。([665390e](https://github.com/Raving4934/Melora/commit/665390ebdc38107e8837ff7216e3e60da47bf33f))
- 完善 Android 发布中断后的草稿恢复与 API 错误诊断，支持继续完成未发布的版本。([376a582](https://github.com/Raving4934/Melora/commit/376a582ede4ea557f3c8ceb98f2af093eb86e395))

## [0.1.9] - 2026-10-06

### 安卓客户端

> 本次仅更新 Android 客户端至 0.1.9（versionCode 18）；Web / NAS、FPK 与 Docker 维持 0.1.1。沿用正式签名，可保留数据覆盖升级。

【听书与选集】
- 最近播放中的听书节目支持直接继续收听；完善每本书的章节、断点与完成状态记录，兼容缺少专辑 ID 的旧章节数据。
- 资料库与播放器共用听书目录，支持正序/倒序、分段选集、定位当前章节和连续加载；修正目录总数异常、章节编号与实际位置不一致时的定位偏差。
- 选集使用统一输入框，既可按集/章/回编号定位，也可按章节标题搜索完整目录；搜索结果点击后定位而不自动开播，切换查询时取消旧请求。
- 调整最近播放与收藏列表的信息层级、卡片和切栏体验；听书显示作者/主播及可用的整书收听进度，不同来源的同 ID 专辑不再串用最近记录与封面。

【搜索与界面】
- 多来源歌曲搜索渐进展示结果，并按分页信息继续加载；刷新时替换过期来源快照。
- 统一单行标题栏与次级操作栏的模糊覆盖，改善平板常驻侧栏和展开侧栏旁的边缘接缝，不改变前景控件布局。

【播放与歌词】
- 完善播放队列与位置检查点，恢复时保持曲目与断点对应；移除任务后清理不再继续播放的空闲会话。
- 恢复包含无效条目的历史队列时，按原位置保留当前曲目及断点，避免重复歌曲或条目过滤导致选中位置错乱。
- “其他应用发声时自动暂停”由播放服务持续监听设置，不再依赖界面控制器连接；覆盖设置修改、备份恢复及服务重建后的同步。
- 细化逐字歌词对轻微延迟位置校正的处理，避免可见回退，保留跳转、暂停、缓冲和切歌时的真实时间变化。
- 桌面歌词在词间隙暂停不必要的逐帧刷新，按下一词或歌词边界恢复；全屏与 mini 逐字歌词合并相邻已唱片段绘制，保留原有字形、羽化、换行及 RTL 呈现。

【交互与性能】
- 优化全屏播放器展开、收起时的圆角裁剪，保持原有轮廓与动效参数，降低转场绘制开销。
- 歌曲、节目及歌单操作抽屉直接展开到内容高度；新建、重命名歌单在抽屉入场稳定后再聚焦输入，减少键盘与入场动画互相干扰。
- 完善强制刷新、缓存失效及等待者取消时的请求生命周期，确保已被替换但仍在执行的请求也能正确取消。

【下载与本地文件】
- 删除旧下载记录关联资源时核对文件身份，避免误删同曲目后来下载的高音质版本。
- 下载完成、移除或清理记录，仅在状态持久化成功后报告成功；物理文件删除后若记录保存失败，如实提示并保留重试路径。
- 本地扫描与下载登记统一使用 URI 文件身份，降低同名文件碰撞；协调标签写入与删除，避免并发修改同一文件。

【质量验证】
- 完整 Android 设备回归改为双分片执行，保留全部测试和既有限时；修复动画、系统 Insets、输入法、平板几何断言及测试存储隔离问题。
- 补充无控制器连接时的音频焦点设置回归，以及逐字歌词在中英文、RTL、连字、透明度、换行、重叠时间轴和跳转下的像素等价验证。
- 统一 Android 检查与发布流程：质量检查、设备分片和正式构建并行，全部必需检查通过后才发布同一提交的已验证安装包；普通提交不发布。
- 修复歌单导入测试在输入法尚未稳定时点击操作导致的偶发超时，补充抽屉焦点及实际窗口尺寸回归验证。

### 关键提交

- 听书续播与目录：[`f1a5938`](https://github.com/Raving4934/Melora/commit/f1a593815ddcf773fa2d97af898a5c53e5380157)、[`ba089c9`](https://github.com/Raving4934/Melora/commit/ba089c9c10f8db0bc64520cdc8661ad913556377)、[`f1e7194`](https://github.com/Raving4934/Melora/commit/f1e71940521d12a54fa7f3cd9d1abb21dfb941e9)。
- 统一选集输入与标题搜索：[`81fca8e`](https://github.com/Raving4934/Melora/commit/81fca8e123aca0365adaba160dd5d4a227bd7145)、[`8f6afe2`](https://github.com/Raving4934/Melora/commit/8f6afe2b000ad14c3b6ac9676c087460a83f4da0)。
- 顶部模糊与侧栏接缝：[`1f39927`](https://github.com/Raving4934/Melora/commit/1f3992769a683344b33d809c521d07613ad7f5e0)。
- 下载持久化与资源保护：[`583f42e`](https://github.com/Raving4934/Melora/commit/583f42eecc9d53274ed092ad451c4280aa55f49b)、[`d246327`](https://github.com/Raving4934/Melora/commit/d2463270b7ce28ebfcfef0a6770783ff357d3573)、[`8645bc0`](https://github.com/Raving4934/Melora/commit/8645bc05d52e02554e1e010025fbc7ada24898ec)。
- 服务音频焦点与歌词绘制：[`4f0ad79`](https://github.com/Raving4934/Melora/commit/4f0ad79d60cc0e1ad88e5c3a174e85f06ee834e0)、[`6a28f59`](https://github.com/Raving4934/Melora/commit/6a28f59ce1f5c4f625c7bbd0e984c59e3abf2c18)、[`10f04b6`](https://github.com/Raving4934/Melora/commit/10f04b63a2d7da3dd2020c7f225bd28804132998)。
- 完整设备回归分片：[`71cf81b`](https://github.com/Raving4934/Melora/commit/71cf81bcdc7bd03fccd2781d3057aaf49f5d8097)。
- 历史队列与请求取消：[`6abe4a7`](https://github.com/Raving4934/Melora/commit/6abe4a71c9d639b354e06ca0de971a2c5e2a997b)、[`ab27604`](https://github.com/Raving4934/Melora/commit/ab27604b849af19d8d9e31b1c0e4dd55e34a76d3)。
- 播放器裁剪与操作抽屉：[`53affdc`](https://github.com/Raving4934/Melora/commit/53affdc5688175f07e732da55e49615b1448af59)、[`7771dd0`](https://github.com/Raving4934/Melora/commit/7771dd0250a3e2302ddcf1946b250412a0d8ea04)。
- 输入法同步与统一发布门禁：[`19b5749`](https://github.com/Raving4934/Melora/commit/19b57495da50aec2a04173a5c0b9bdf234b9b2aa)、[`388b639`](https://github.com/Raving4934/Melora/commit/388b639ba6aabf445d1562d435d525d7d883bae4)。

## [0.1.8] - 2026-10-02

### 安卓客户端

> 本次仅更新 Android 客户端至 0.1.8（versionCode 17）；Web / NAS、FPK 与 Docker 维持 0.1.1。

【逐字歌词与阅读体验】
- 修复播放位置周期校正造成的逐字歌词抢跑、填充回退；保留拖动进度、暂停、缓冲、倍速及切歌时的真实时间跳转。
- 全屏与封面 mini 歌词在间奏、尾奏保留已唱句的阅读焦点，下一句到实际起唱时间才交接，不添加等待提示或伪造逐字时间。
- 全屏歌词文字跟随播放页封面取色；普通全屏的虚化开关启用实际分层模糊，焦点句保持清晰，邻句轻虚、远句更虚。
- 调整普通全屏焦点与非焦点歌词的视觉大小差异，通过图层缩放保持原有换行与行距；mini 字号和布局不变。

【播放器与歌单】
- 修复打开全屏播放页后，经过最近任务返回应用时，底层搜索输入框残留焦点导致输入法意外弹出的问题。
- 修复沉浸模式进入及中途反向切换时封面下沉的问题，保持封面内容与位置连续。
- 歌单更新仅面向已记录导入来源的歌单；手动创建及没有原歌单来源的歌单不再显示绑定来源、从原歌单更新入口。

【构建与验证】
- 修复 Android CI 设备路径初始化和 SDK 命令行工具包列表识别问题。
- 补充播放时钟、服务连续播放、输入焦点、间奏阅读焦点、浅深色歌词取色及模糊层次回归测试。

### 关键提交

- Android CI 修复：[`1e887f8`](https://github.com/Raving4934/Melora/commit/1e887f8b034d12a0efd61ce9132960c9ca95c388)、[`ebea79e`](https://github.com/Raving4934/Melora/commit/ebea79ec841b3f2cf4c21daa2f578cc6822ed192)。
- 沉浸封面位置：[`bae4dca`](https://github.com/Raving4934/Melora/commit/bae4dca4d2a46bf8c54d58f8dbd3bcc72df437ee)；歌单更新来源：[`62bea41`](https://github.com/Raving4934/Melora/commit/62bea417627ccb07e7920bab2b20928db30b66e5)。
- 输入法焦点：[`1d8c608`](https://github.com/Raving4934/Melora/commit/1d8c60862cc0f69277f73064e35e4f2433cf4bad)；逐字歌词时钟：[`6f9e331`](https://github.com/Raving4934/Melora/commit/6f9e331c812a6e2379b5cc3716cfb82d3fab69ef)。
- 歌词阅读焦点与取色景深：[`4dc892e`](https://github.com/Raving4934/Melora/commit/4dc892e517a34c3f8a858f2bd88c7e8b8eea3a99)。

### 安卓安装包

- Android 0.1.8 APK（arm64-v8a）：由 Android 发布工作流构建、校验并上传。

## [0.1.7] - 2026-10-01

### 安卓客户端

> 本次仅更新 Android 客户端至 0.1.7（versionCode 16）；Web / NAS、FPK 与 Docker 维持 0.1.1。

【应用内 APK 更新】
- 可在应用内检查并下载更新 APK，查看下载进度或取消；下载完成后校验包信息、版本与签名，再交由 Android 系统安装。权限恢复和重试可在更新面板中完成。

【下载、取消与本地写入】
- 修复下载任务等待容量变化时的响应问题；升级中断后若目标文件已发布，可恢复原完成记录，避免重复处理。
- 下载和预取取消时同步结束底层网络与音源脚本任务；迟到的脚本结果不会串入后续请求。
- 本地歌曲标签写入前核对文件快照，避免文件被替换或截断后仍写入旧元数据；保留手动重试及未知元数据处理。
- 歌单批量添加改为一次去重事务；无变化时跳过写入，失败时保留原有回滚行为。

【列表与播放界面】
- 统一歌曲列表选择状态的渐隐动效并稳定行内操作位置，修复选择按钮淡出时影响“更多”操作的问题。
- 底部弹窗关闭时完整播放退场动画，遮罩随拖动位置同步变化；歌单导入后转为更新可复用同一弹窗并保留预览确认流程。
- 统一播放面板与队列吸附动效，保持转场中的不透明背景；播放器移动时复用静态底层画面。
- 封面样式切换连续过渡，覆盖封面形状、唱片标签与沉浸式描边，并同步调整封面尺寸、位置和迷你歌词对齐。

【队列、返回与恢复】
- 播放队列页返回原入口；普通播放页按层级收起，沉浸播放继续保留原有返回行为。播放器转场中首次返回可打断进入动画，横向翻页、纵向手势与队列交接分开处理。
- 从通知栏退出播放时保留队列、当前歌曲和播放位置，不关闭应用 Activity；重新打开应用后恢复迷你播放器。
- 队列展示按播放器引擎的真实播放顺序定位当前歌曲，同时保留原队列数据、手动浏览及下拉交接行为。
- 启动恢复过程直接观察播放就绪状态，沿用既有超时与队列回退策略。

【质量验证】
- 补充下载恢复、取消、本地文件变更、弹窗拖动、播放器导航、队列顺序与通知栏退出播放等回归覆盖；隔离异步缓存测试生命周期，并将 API 35 全量仪器测试设为 CI 默认门禁。

### 提交追溯（安卓版）

> 完整提交区间：[android-v0.1.6...android-v0.1.7][Android 0.1.7]。

- 应用内 APK 下载、校验与安装交接：[`74b10bd`](https://github.com/Raving4934/Melora/commit/74b10bdfbd6fb58b8f09a48fd913d7522d492a51)。
- 下载任务响应与中断恢复：[`91c96d0`](https://github.com/Raving4934/Melora/commit/91c96d0b1e50704d7286ab0e12e34a2166acdd24)；音频及目录 IO 取消传递：[`f8659bb`](https://github.com/Raving4934/Melora/commit/f8659bbec483bc1a8648a027e96393714bc100cd)；本地标签写入快照保护：[`d1e4398`](https://github.com/Raving4934/Melora/commit/d1e439819db4f3c678ee09ede55ad88e1af133fd)。
- 播放就绪恢复观察：[`a6b317a`](https://github.com/Raving4934/Melora/commit/a6b317ac69e2bc345f9da161b592cdfa6cf68c66)；歌单批量添加事务：[`a6b59c2`](https://github.com/Raving4934/Melora/commit/a6b59c2a2f01cabb621c31eefa1a1dd9e50782e8)。
- 歌曲行选择动效与操作区域：[`fabb054`](https://github.com/Raving4934/Melora/commit/fabb0540c996e834fcd5f71ec03bfcb4bdf8a1b1)。
- 播放面板转场：[`6b9af37`](https://github.com/Raving4934/Melora/commit/6b9af37d4af4197eb70aca229bb2874cb1f77f30)；弹窗退场与歌单更新窗口复用：[`2d96490`](https://github.com/Raving4934/Melora/commit/2d96490cc5ec6d99307be89e39a2b1ddeea09ff5)；拖动遮罩同步：[`60e919c`](https://github.com/Raving4934/Melora/commit/60e919c5ae07e88e446b03b47a0324867e8305c4)；播放转场底层复用：[`1ddf511`](https://github.com/Raving4934/Melora/commit/1ddf5115d7b6582b74a5e7bbeae912945bbdd43a)。
- 队列返回来源页面：[`bbec5a4`](https://github.com/Raving4934/Melora/commit/bbec5a4615d092dcea173618ef522c1f82a5331a)；播放器手势、返回与队列交接：[`3328932`](https://github.com/Raving4934/Melora/commit/3328932bfc8318dd84e6bac4f89a47de3756b218)；通知栏退出播放保留队列：[`6989570`](https://github.com/Raving4934/Melora/commit/69895706d844ad3aa290926b73efd362d78116a3)；按引擎顺序展示队列：[`219a82d`](https://github.com/Raving4934/Melora/commit/219a82dd96c82d9942967e58d4aafccef36a7fc5)。
- 封面样式连续过渡：[`1eb768d`](https://github.com/Raving4934/Melora/commit/1eb768d8614ed71790ce31caefa9c231a4438a06)。
- 测试缓存生命周期与自适应视口隔离：[`0774fa2`](https://github.com/Raving4934/Melora/commit/0774fa2cee054d78dfd6e537cb012268d5c193aa)；Android 仿真器回归 CI 门禁：[`9244507`](https://github.com/Raving4934/Melora/commit/9244507f0a3312a0514ae9d8953f5450bf1b1fb4)。

### 安卓安装包

- Android 0.1.7 APK（arm64-v8a）：正式发布后下载。

## [0.1.6] - 2026-09-29

### 安卓客户端

> 2026-09-29 同版本重发：版本名仍为 0.1.6，内部版本号由 14 递增为 15。已安装旧 0.1.6 的用户请重新下载 APK 覆盖安装；同版本不会再次提示更新，无需清空数据。

【歌单手动更新】
- 自建歌单支持“从原歌单更新”：记录导入来源，先读取并预览新增、移除的歌曲，再由用户确认保存；仅手动更新，不定时自动同步。
- 更新保留本地歌单名称和额外添加的歌曲，按原歌单顺序整理；在本地删除但原歌单仍有的歌曲会恢复。旧歌单可绑定原链接，首次绑定保留全部现有歌曲并合并远端内容。
- 增强同一来源歌单的重复导入识别：可选择更新已有歌单，或明确另存为副本；存在多个本地副本时需选择更新目标。
- 歌单来源和同步基线随备份保存与恢复；读取不完整、跨页重叠、来源不符或本地歌单发生冲突时拒绝更新，避免误改已有数据。

【歌单弹窗】
- 整理导入与更新弹窗的信息层级，增加歌单封面摘要与清晰的读取、预览、异常状态；无变化时可直接“完成”，不执行多余写入。
- 导入链接支持折叠，编辑和重新读取集中在链接栏；重复导入时，“另存为副本”与“更新已有歌单”组成底部操作组，关闭入口置于右上角。
- 正文独立滚动、底部操作保持可达，改善长链接、多副本、大字号及键盘弹出时的布局；候选歌单不再展示内部 ID。

【返回与通知】
- 应用主界面增加连续两次返回退出确认；内部页面、侧栏和播放器仍按层级返回，并加强播放器转场期间的返回处理，避免穿透退出。
- 开启通知歌词后，媒体通知标题同时显示歌曲名与歌手，歌词独立显示；关闭后恢复常规媒体标题。

【本地歌曲切页】
- 修复从我的列表、发现、排行榜等页面切回本地歌曲时，数量已显示但列表短暂空白的问题；排序结果与字母索引跨主页面切换保留。
- 歌曲列表、数量、搜索与批量操作共用完整快照；首次整理完成前不再误报空库或无搜索结果，清空后重新入库不会闪回旧歌曲。

【数据保存与文件恢复】
- 统一收藏、历史记录和歌单修改的保存流程：写入成功后才更新界面状态，避免写盘失败后界面与重启结果不一致。
- 本地歌曲标签覆写前保存持久原件和恢复记录；进程中断后可在下次启动恢复，授权暂不可用时保留原件，等待重新授权重试。
- 本地歌曲索引改为原子写入成功后再更新内存，移除吞错和原位覆盖旧文件的备用路径；保留无变化时的快速返回与索引映射复用。
- 自定义目录未取得持久访问权限时，不保存目录、不切换扫描模式、不启动扫描，并给出明确提示。

【音源与播放稳定性】
- 为音源脚本的同步执行、Promise、HTTP、初始化、协议检查和状态读取统一执行时限，修复慢脚本不能及时取消的问题；超时或取消后运行时仍可继续使用。
- 修复 HTTP 请求的超时与取消上下文未正确传递到 QuickJS 执行线程的问题，并同步等待 Promise 任务退出，避免旧任务影响后续请求。
- 清空播放队列或移除最后一首歌曲时，统一取消旧歌词加载任务；播放服务断连后停止无效进度轮询，正常连接时保留暂停和后台刷新行为。

【质量验证】
- 补充写盘失败、进程中断恢复、目录授权、脚本超时取消及队列生命周期回归测试。
- 修正基准导航在侧栏动画期间点击旧坐标的问题，统一基准与性能配置采集的导航流程，并完成冷启动、主页面切换、详情往返三项实机基准验证。

### 提交追溯（安卓版）

> 本版本仅更新 Android 客户端至 0.1.6；Web / NAS、FPK 与 Docker 维持 0.1.1。完整提交区间：[android-v0.1.5...android-v0.1.6][Android 0.1.6]。

- 歌单来源、手动更新、防重与备份兼容，以及返回和通知交互：[`548e96d`](https://github.com/Raving4934/Melora/commit/548e96d3ab9d1dd9b27b0bc072dbc5162accfa00)。
- 歌单导入/更新弹窗、统一操作组与布局回归测试：[`460e2d9`](https://github.com/Raving4934/Melora/commit/460e2d933ef4cb4f9c7aa88a9d27a235759dc9b3)。
- 用户库保存事务：[`c6b546b`](https://github.com/Raving4934/Melora/commit/c6b546befcd259382f49cbbb59609267ce8b5cea)。
- 本地标签中断恢复：[`34725a1`](https://github.com/Raving4934/Melora/commit/34725a154dea706e400e86ce5425b8e7b2941919)。
- 本地索引原子保存：[`fc75cd6`](https://github.com/Raving4934/Melora/commit/fc75cd6750277a7dc77b59927b841662c2626f28)。
- 歌词与进度任务生命周期：[`7a1ad44`](https://github.com/Raving4934/Melora/commit/7a1ad44c73dcdc569ec1e88e65dd9796fb24c0ed)。
- QuickJS 统一时限与取消：[`bbd3e2e`](https://github.com/Raving4934/Melora/commit/bbd3e2ee36838505a14da175fe08ae9b66ed9000)。
- 目录持久授权失败处理：[`d4d044a`](https://github.com/Raving4934/Melora/commit/d4d044aa7b150512e6929daf1e734fd038f557c2)。
- 基准导航稳定性：[`1e23ca8`](https://github.com/Raving4934/Melora/commit/1e23ca8a8dfdbc2979fe95db31f7128565029481)。
- 本地歌曲切页快照与搜索准备态：[`42e1185`](https://github.com/Raving4934/Melora/commit/42e1185a655253432c16d4a3aba21e112a4dc44b)。

### 安卓安装包

- 正式发布后下载：[Android 0.1.6 APK（arm64-v8a）](https://github.com/Raving4934/Melora/releases/download/android-v0.1.6/melora-android-v0.1.6-arm64-v8a.apk)。
- 适用于 Android 8.0 及以上的 ARM64 设备；请使用正式签名安装包覆盖升级，无需卸载或清空数据。

## [0.1.5] - 2026-09-27

### 安卓客户端

【大屏导航】
- 平板及较宽窗口支持常驻侧栏，直接切换搜索、排行榜、发现、歌单、听书、本地歌曲、我的列表和设置；窄窗口继续使用抽屉导航。
- 侧栏入口支持滚动，大字体或较矮窗口中也能找到后面的页面；保留设置中的退出按钮开关。

【大屏播放器】
- 较宽窗口采用封面与阅读区双栏布局，右侧可在歌词和歌曲信息之间滑动切换；窄窗口保留原有分页布局。
- 沉浸播放适配双栏布局；大屏歌词区域滚动不再带动整张播放器下拉，封面区域仍可下拉收起。
- 平板竖屏的迷你歌词字号与可视空间自适应，减少控制区上方的多余空白，并对齐歌词设置与播放操作栏。

【卡片与布局】
- 排行榜按实际内容区宽度调整卡片列数，骨架与真实卡片保持一致；限制大屏听书快捷卡片尺寸，避免过度拉伸。
- 统一歌单、听书、搜索和发现网格的宽度计算，扣除常驻侧栏、页面边距及卡片间距，修复大屏内容区变窄后仍排过多列的问题；常见手机竖屏继续保持双列。

### 提交追溯（安卓版）

> 仅发布 Android 0.1.5；Web / NAS、FPK 与 Docker 维持 0.1.1。完整提交区间：[android-v0.1.4...android-v0.1.5][Android 0.1.5]。

- 常驻侧栏与宽窄窗口导航：[`bef0179`](https://github.com/Raving4934/Melora/commit/bef0179219ec5e16534449b90e5c62a2e1b588ec)。
- 大屏双栏播放器、歌词空间与手势：[`ced4872`](https://github.com/Raving4934/Melora/commit/ced48725d01ebd5b2ee53354ac643b95ce7369c1)。
- 榜单和听书快捷卡片尺寸：[`e0b1a26`](https://github.com/Raving4934/Melora/commit/e0b1a26904d707e4f07dc2994c4f1fd5d9b0f86a)、[`bbde6bc`](https://github.com/Raving4934/Melora/commit/bbde6bc40b05f1d9d8e575089511aff8df86cda8)。
- 网格实际内容宽度与回归测试：[`3b64b93`](https://github.com/Raving4934/Melora/commit/3b64b9341e1dd5ea6866c4641054e66d77c212af)。
- 独立 x86_64 模拟器 Debug 构建：[`73976a0`](https://github.com/Raving4934/Melora/commit/73976a0542a4b8a99b5df6a6591ca2b4baca2cef)。
- 安卓正式版发布后设为 Latest：[`bc5c431`](https://github.com/Raving4934/Melora/commit/bc5c431e3d64caa07041d1343085a2e6068e090a)。

### 安卓安装包

- [下载 Android 0.1.5 APK（arm64-v8a）](https://github.com/Raving4934/Melora/releases/download/android-v0.1.5/melora-android-v0.1.5-arm64-v8a.apk)
- 适用于 Android 8.0 及以上的 ARM64 设备；正式签名保持不变，可直接覆盖安装。

## [0.1.4] - 2026-09-24

### 安卓客户端

【歌单与播放队列】
- 支持从网易云、QQ 音乐、酷我、酷狗、咪咕的公开歌单分享链接导入歌曲；完善移动端链接识别，入口放在“新建歌单”标题右侧。
- 自建歌单更多菜单新增“添加所有歌曲到播放队列”，无需替换当前队列或打断正在播放的歌曲。
- 列表循环、单曲循环和随机播放模式可在重启后恢复，并纳入备份；听书仍按章节顺序播放。
- 修复清空队列后界面残留、队列意外恢复，以及快速切歌时清除已播放条目可能错位的问题。

【歌词与播放器】
- 完善桌面歌词：与播放器共用逐词渲染，窗口随内容调整，拖动位置可记忆并随备份恢复；全屏歌词工具栏可直接开关桌面歌词。
- 统一歌词匹配、来源选择和本地文件写入，保留真实逐词时间信息，改善在线与本地歌曲的歌词一致性。
- 全屏歌词的字号、对齐、加粗和模糊设置支持持久化与备份；精简歌词来源抽屉，修复大字号摘要裁切。
- 长按封面可打开外观卡片，集中选择封面样式与播放主题，并保留明确的沉浸播放入口。

【缓存与音源】
- 自动换源优先保留当前启用音源的可用结果；主源按阶梯降级后能播放时，不再为追逐备用高档音质增加等待。主源迟迟无结果或不可用时，仍会尝试备用音源。
- 区分播放与下载的音源选优缓存，避免下载选中的备用结果影响后续播放；下载保留按音质逐档选优，修复已失败资源重试时不必要的主源降级。
- 同一录音、同档实测音质的完整音频缓存可跨来源复用，供播放、下载和后台补齐共用，不拼接不同来源的音频片段。
- 完整缓存命中时显示“播放源：缓存”；缓存失效后重新解析时显示解析状态，不再沿用上次的缓存标签。
- 统一共享解析请求和物理资源失败冷却，避免取消一个请求影响其他调用，以及重新解析再次选中同一个失败资源。
- 完善页面、封面与歌词缓存的容量控制、按需恢复和清理反馈，减少批量操作中的重复文件系统访问。
- 音源文件选择器限制为 JavaScript 文件，轻量校验拦截误导入；脚本执行延后，避免导入时执行整份脚本。修复检查更新与本地替换、备份恢复之间的覆盖冲突。

【下载与本地音乐】
- 本地歌曲下载更高音质前先检查实际规格；没有更优版本时不新增下载记录，升级失败保留原文件。
- 下载遇到音频传输失败时可在限定次数内自动换源重试，不把不同资源拼接到同一文件；完善暂停、取消、任务冲突和下载完成记录处理。
- 完善下载文件被外部删除后的本地标记、记录与播放回退，支持本地歌曲批量删除授权，避免继续将缺失文件当作可播放的本地歌曲。
- 本地歌曲排序及字母索引在后台生成，补全实际码率徽标，减少大列表占用主线程的工作。

【稳定性与交互】
- 修复备份恢复中断后的重试、启动恢复及前台服务处理，并调整原生恢复弹窗的配色和文字层级。
- 修复脚本引擎初始化失败时的异常传递和资源清理，避免相关崩溃或长时间无响应。
- 完善发现、听书等页面的导航与加载状态恢复，避免播放器详情页残余滑动速度误触收起。
- 优化歌单创建、导入和重试状态，减少短暂加载文字闪烁；修复新歌推荐已到末尾仍显示“加载更多”的问题。

### 提交追溯（安卓版）

> 仅发布 Android 0.1.4；Web / NAS、FPK 与 Docker 维持 0.1.1。完整提交区间：[android-v0.1.3...android-v0.1.4][Android 0.1.4]。

- 公开歌单链接导入与入口布局：[`6d50f81`](https://github.com/Raving4934/Melora/commit/6d50f8189a4f0a95e2b2e97aa7984c8e0d748581)、[`997e0e4`](https://github.com/Raving4934/Melora/commit/997e0e4b9afa4e85451c193f5f6580df45a902c4)、[`65aa018`](https://github.com/Raving4934/Melora/commit/65aa018a9ab3c906e0e6bda093b37c2d7316ca1e)、[`ef8ade1`](https://github.com/Raving4934/Melora/commit/ef8ade1908c68f931266eb6488e6293a3386d4dd)。
- 队列追加、清空同步与播放模式记忆：[`fb244df`](https://github.com/Raving4934/Melora/commit/fb244df318c0c55f186769a575942f8a0162473e)、[`b64a467`](https://github.com/Raving4934/Melora/commit/b64a46729729094a2968fc4c7d2586b0f434e842)、[`b26826f`](https://github.com/Raving4934/Melora/commit/b26826f900262e94d29f77a1ae739f49109053a0)、[`2d0b5af`](https://github.com/Raving4934/Melora/commit/2d0b5af8ead9f4961916f2df33004281350c8895)。
- 封面外观卡片与详情滚动边界：[`4c1fc76`](https://github.com/Raving4934/Melora/commit/4c1fc763670b0d4035d08bbb6a479cb14c4fb0e2)、[`d60e740`](https://github.com/Raving4934/Melora/commit/d60e740b6a977c02e00f149af1c0126f6ebe24f5)。
- 逐词歌词匹配、写入与外观持久化：[`e029097`](https://github.com/Raving4934/Melora/commit/e029097b607b4e5f2db80c193f45fff52d2f434f)、[`6cf87d4`](https://github.com/Raving4934/Melora/commit/6cf87d44a224380478a8136683b21696b45dbaa0)、[`7d13866`](https://github.com/Raving4934/Melora/commit/7d1386648cd3a97f378677418a29cb5a10dd4d07)、[`58dcbaf`](https://github.com/Raving4934/Melora/commit/58dcbafbe971b0a7646f90c92c585e16bcd1b3e1)。
- 桌面歌词渲染、位置记忆与快捷开关：[`e06b34b`](https://github.com/Raving4934/Melora/commit/e06b34bc5f06eb78c2bebeb1e03e3dcf56ab537e)、[`86d7021`](https://github.com/Raving4934/Melora/commit/86d70210c91b866999f7c43baf71328680e10cec)。
- 页面、封面、歌词缓存及批量开销：[`cf60d55`](https://github.com/Raving4934/Melora/commit/cf60d55d003c666b5736b849024cfa31c276e467)、[`220b2c3`](https://github.com/Raving4934/Melora/commit/220b2c32b118d776c59e14f61666e1dc4c23c2b1)、[`b7cc845`](https://github.com/Raving4934/Melora/commit/b7cc84507e5c10375293feb698f4ac8ff1f292b0)、[`60154cc`](https://github.com/Raving4934/Melora/commit/60154cc57fe10f46e7bc2e9b28023b41049812d9)。
- 完整音频缓存跨来源复用与来源状态：[`9b30413`](https://github.com/Raving4934/Melora/commit/9b30413d8fb555cbc6e6da023cc315b3700860aa)、[`2f4f588`](https://github.com/Raving4934/Melora/commit/2f4f58869c934af6f2a30c246ad5b718c2db5040)、[`dad4733`](https://github.com/Raving4934/Melora/commit/dad4733a4506f9bbe22e217a59c6a31309268095)。
- 下载音质预检、任务与完成记录：[`c53ae1d`](https://github.com/Raving4934/Melora/commit/c53ae1dcdd79848e5523c1553a099c111640f007)、[`1cc01a7`](https://github.com/Raving4934/Melora/commit/1cc01a7ebf31c68bf1fc195ddd77b66bee4c9cd4)、[`c448612`](https://github.com/Raving4934/Melora/commit/c44861258ede40c84ac4b862760c8dba1896a0bb)、[`667e046`](https://github.com/Raving4934/Melora/commit/667e0460996179f0f5fa5a76eeff1026c964611f)。
- 自动换源主源优先与播放／下载缓存隔离：[`c5b57e1`](https://github.com/Raving4934/Melora/commit/c5b57e102c4fe2a3edfc5af1e2872aee867ca4b0)。
- 播放／下载失败恢复与共享解析：[`3cb93c9`](https://github.com/Raving4934/Melora/commit/3cb93c9e1678e318290155487721d2e49e6e1081)、[`7a1cff4`](https://github.com/Raving4934/Melora/commit/7a1cff430da2824ac649374a5203aec00a8e7e92)、[`58a8d43`](https://github.com/Raving4934/Melora/commit/58a8d4376085abe119950823d2e43a84758f966a)。
- 本地删除、文件失效、徽标与后台排序：[`095e5a4`](https://github.com/Raving4934/Melora/commit/095e5a413e6a3f7a94dee3c33dc9dd6261353852)、[`9d1d7c1`](https://github.com/Raving4934/Melora/commit/9d1d7c134e15b64eaeb877673720286668d2c05e)、[`b311311`](https://github.com/Raving4934/Melora/commit/b311311108c97048dfbd5894694d942a007a9e9e)、[`2a4b325`](https://github.com/Raving4934/Melora/commit/2a4b3256aa284289bc699c2df06b5a24291bdfe6)。
- 音源文件选择、轻量校验与更新冲突：[`eb537fe`](https://github.com/Raving4934/Melora/commit/eb537fe5a3b4258ad63453aa67e80d780b2c6a00)、[`f6f3d10`](https://github.com/Raving4934/Melora/commit/f6f3d1023a1bcbcf0934a519876c0215dec152ee)、[`7c3f7eb`](https://github.com/Raving4934/Melora/commit/7c3f7eba65569f0b24dd7115a175adc31b01c54b)、[`79e532c`](https://github.com/Raving4934/Melora/commit/79e532ced5e562da2721698bda425bf659b0563e)。
- 备份、启动恢复与脚本引擎异常：[`3fd1bd8`](https://github.com/Raving4934/Melora/commit/3fd1bd86c9e49bd0b176cfcb931fd378de34629a)、[`031c19a`](https://github.com/Raving4934/Melora/commit/031c19a51210166c011dc8ddc049a49cfa6a8601)、[`660d9ba`](https://github.com/Raving4934/Melora/commit/660d9bae87aa3d7e1aa2d3df99ea724ba2ffc011)。
- 导航恢复、歌单抽屉与推荐列表边界：[`a8a8277`](https://github.com/Raving4934/Melora/commit/a8a82777e3d79f9cadd8dc2690b3185d9a50a55f)、[`3da0fde`](https://github.com/Raving4934/Melora/commit/3da0fdea8c97a0d4216d2d9b8c41ea26510efa80)、[`b46ce57`](https://github.com/Raving4934/Melora/commit/b46ce5745e6fc9f54a21ca31289e6b51feaa96d2)。

### 安卓安装包

- [下载 Android 0.1.4 APK（arm64-v8a）](https://github.com/Raving4934/Melora/releases/download/android-v0.1.4/melora-android-v0.1.4-arm64-v8a.apk)
- 适用于 Android 8.0 及以上的 ARM64 设备；正式签名保持不变，可直接覆盖安装。

## [0.1.3] - 2026-09-23

### 安卓客户端

【听书体验】
- 最近收听卡片支持从上次进度继续播放，不再重新从头开始。
- 直接点播任意章节后，按本书顺序继续播放，并自动补充后续章节，无需先点击“播放全部”再查找章节。
- 听书的“参与创作的艺术家”改为展示作者／主播的整部作品，点击作品进入章节列表，不再混杂不同书籍的单集节目。
- 听书目录返回重入时保留已加载内容与分页位置，改善长篇章节和作者作品的连续浏览体验。

【播放与本地音乐】
- 删除本地歌曲后，同步清理当前队列、保存的队列和待播放请求，避免重启后已删除的歌曲再次出现。
- 删除非当前歌曲不打断播放；删除当前歌曲后接续剩余歌曲，原本暂停则保持暂停，单曲循环也可正常接续。
- 批量删除只清理成功删除的文件；保留同名的其他音质文件及在线歌曲，文件权限或存储暂时不可用时不贸然清空队列。

【交互与配置】
- 全屏播放页打开的专辑／艺术家详情不再触发下拉收起，避免与列表滚动冲突；顶部返回和系统返回照常使用。
- 目录数据通道改为自动选择与失败回退，移除手动切换选项，无需再选择 App／网页通道。

### 提交追溯（安卓版）

> 仅发布 Android 0.1.3；Web / NAS、FPK 与 Docker 维持 0.1.1。完整提交区间：[android-v0.1.2...android-v0.1.3][Android 0.1.3]。

- 听书续播、章节顺序与分页连播：[`a40dfa1`](https://github.com/Raving4934/Melora/commit/a40dfa1f211649345af1eec2d72e12b5454a4ca0)。
- 目录数据通道自动选择：[`3853953`](https://github.com/Raving4934/Melora/commit/3853953c0ca176e2a4042b280489fec580ffcc04)。
- 作者／主播作品目录与听书目录分页恢复：[`332d2f1`](https://github.com/Raving4934/Melora/commit/332d2f10d20fd967a972c4f13ef676abddb7dfbc)。
- 本地文件删除与播放队列同步：[`e296346`](https://github.com/Raving4934/Melora/commit/e296346018e80eb9adbc2ec41304b37a6008f805)。
- 播放器详情页滚动手势修复：[`6682568`](https://github.com/Raving4934/Melora/commit/6682568c54afe121d25ea4e733280a1ab97dfe9c)。

### 安卓安装包

- [下载 Android 0.1.3 APK（arm64-v8a）](https://github.com/Raving4934/Melora/releases/download/android-v0.1.3/melora-android-v0.1.3-arm64-v8a.apk)
- 适用于 Android 8.0 及以上的 ARM64 设备；正式签名保持不变，可直接覆盖安装。

## [0.1.2] - 2026-09-21

### 安卓客户端

【动画与交互】
- 重做页面进入与返回动画：相邻详情页在同一平面连续平移，前后页面自然衔接，不再各自淡入淡出。
- 完善侧栏切页，以及发现页歌单广场、官方榜单、听书目录和听书榜单、搜索的进出过渡；返回时保留原页面内容与位置。
- 模糊标题栏与系统状态栏联动过渡，改善切页时的分割线、首帧跳位和双层标题衔接。
- 点击封面下方歌词，改为与手势翻页一致的滑动动画；途中可反向拖动接管，普通与沉浸播放共用同一套交互。
- 调整列表回顶与滚动体验，去除抽屉列表边缘的回弹干扰。

【新增功能】
- 沉浸播放：长按封面进入或退出，隐藏常驻操作栏和系统状态栏，展示居中大歌词、透视封面与沿封面绘制的播放进度；轻触封面可唤出临时播放控制，横屏增加歌名背景水印。
- 原生逐词歌词：统一全屏与迷你歌词渲染，支持增强 LRC、Apple/AMLL 风格 TTML 的逐词填充、翻译、音译、对唱及背景人声；普通 LRC 继续逐行高亮，手动浏览后自动恢复跟随。
- 动态封面背景：支持 Android 13 及以上设备的封面背景流动效果，随播放状态启停，并尊重省电模式和系统动画设置。
- 本地音乐拼音排序与字母索引：按歌曲名称或歌手分组，支持数字、符号及字母快速定位，也可拖动索引连续跳转。
- 双击标题快速回顶，覆盖主要列表与详情页面；单击标题不会触发回顶或误点下方歌曲。

【体验修复】
- 统一听书与长音频的断点续播：列表点播、队列点选、上下首、自动连播和重启恢复使用同一套记忆；暂停和切歌保存实际位置，补齐时长信息缺失时的恢复，并优先保留用户主动拖动的位置。
- 本地歌曲排序方式和方向可持久保存，并随备份恢复；修复空态音符遮挡、搜索光标错位及搜索退场时内容提前清空。
- 百万热播页面返回重入时保留已加载数据与分页进度，歌单加载失败后重试不再反复闪出骨架屏，也不会重复发起请求。
- 调整发现页顶部卡片与热搜文字布局，改善内容截断和加载时的位置变化。

### 提交追溯（安卓版）

> 仅发布 Android 0.1.2；Web / NAS、FPK 与 Docker 维持 0.1.1。完整提交区间：[android-v0.1.1...android-v0.1.2][Android 0.1.2]。

- 页面导航、标题回顶、触摸拦截与布局稳定：[`baca3ea`](https://github.com/Raving4934/Melora/commit/baca3ea0a2a1424c9621cca03f3fae841040dea1)、[`825daf9`](https://github.com/Raving4934/Melora/commit/825daf90e20204d801ac4fbe096f89279369cdfc)、[`2d7eb15`](https://github.com/Raving4934/Melora/commit/2d7eb15daac3f48b4ffcf0021deea5d2ba98fac5)、[`1ad31b4`](https://github.com/Raving4934/Melora/commit/1ad31b46fd45ed993552f91966329617dc4b8fd8)、[`22c53b7`](https://github.com/Raving4934/Melora/commit/22c53b771b4689b82b0d056d620f1662504a5956)、[`bc478a0`](https://github.com/Raving4934/Melora/commit/bc478a0975eddf23e0c2b68fa3afb71f98d92f87)、[`0e88a55`](https://github.com/Raving4934/Melora/commit/0e88a55d346241231bda9038af50162adcf2bb12)。
- 原生时序歌词与高亮、对齐：[`427f961`](https://github.com/Raving4934/Melora/commit/427f9618fbb2573e20cd6046d698fb5e59ec53c7)、[`1de74c6`](https://github.com/Raving4934/Melora/commit/1de74c60758a47523210e31e5c7fd1ef5ac53ad1)、[`1df5050`](https://github.com/Raving4934/Melora/commit/1df5050fb1de1c922ef801cfef7d5dd9cb3faf48)。
- 封面背景动效：[`9a3eab4`](https://github.com/Raving4934/Melora/commit/9a3eab40dbb8b59a08885102d15eb864c910d143)。
- 本地排序保存、拼音索引及空态和输入修复：[`27ee026`](https://github.com/Raving4934/Melora/commit/27ee026e76c0bb4b0d2bcb504932cbdb98816a63)、[`61b9398`](https://github.com/Raving4934/Melora/commit/61b9398301f4a6b960c52725719e4154c168caa6)、[`980b7d7`](https://github.com/Raving4934/Melora/commit/980b7d7bac8d82d1d1323916448d4cb3ca9b0216)。
- 百万热播重入与歌单重试：[`f0f8634`](https://github.com/Raving4934/Melora/commit/f0f863434fade5ee6ed809271a986f88410f7f2d)、[`410b9de`](https://github.com/Raving4934/Melora/commit/410b9de6f346b3f2998950a10d11963a38685725)。
- 沉浸播放与点击歌词分页动画：[`20c2f64`](https://github.com/Raving4934/Melora/commit/20c2f64e3a4979367a02bb95795b0248a9e97893)、[`c17cc97`](https://github.com/Raving4934/Melora/commit/c17cc97abdd0cd740baf2c49bb74b93a1d74b724)。
- 发布签名校验与公开仓检查修复：[`b8caebd`](https://github.com/Raving4934/Melora/commit/b8caebdcc6f71bbb281dbc2da9a3111db311b198)、[`b977dae`](https://github.com/Raving4934/Melora/commit/b977dae10323a1b0128bc7b9fac184e52b2ed791)。
- 双语社区致谢：[`71acbc4`](https://github.com/Raving4934/Melora/commit/71acbc45f61578f8bb815c9e4f311b411d608850)。

- 全入口进度记忆、暂停保存与实际时长恢复：[`e29f220`](https://github.com/Raving4934/Melora/commit/e29f220aa4de6019f571e30e27281d30ee84db2d)。

### 安卓安装包

- [下载 Android 0.1.2 APK（arm64-v8a）](https://github.com/Raving4934/Melora/releases/download/android-v0.1.2/melora-android-v0.1.2-arm64-v8a.apk)
- 适用于 Android 8.0 及以上的 ARM64 设备。

## [0.1.1] - 2026-09-20

### 安卓客户端

> 完整提交区间：[android-v0.1.0...android-v0.1.1][Android 0.1.1]

- 新增本地文件与 HTTP/HTTPS 直链统一导入，可检查并更新通过链接安装的音源；HTTP 明文连接会显示风险提示（[`063b8a1`](https://github.com/Raving4934/Melora/commit/063b8a1231e3aaa001ebf1fa8a750a42033a8201)）。
- 音源合集会在写盘前完成大小、数量与重名校验，避免部分导入或静默覆盖（[`063b8a1`](https://github.com/Raving4934/Melora/commit/063b8a1231e3aaa001ebf1fa8a750a42033a8201)）。
- 备份与恢复现会完整保留音源订阅链接；旧备份仍可无损读取，并会清理过期链接状态（[`063b8a1`](https://github.com/Raving4934/Melora/commit/063b8a1231e3aaa001ebf1fa8a750a42033a8201)）。
- 统一脚本元数据解析与脚本池刷新路径，脚本更新后不再沿用旧版本运行指标（[`063b8a1`](https://github.com/Raving4934/Melora/commit/063b8a1231e3aaa001ebf1fa8a750a42033a8201)）。
- 修复可选模块初始化失败时首屏永久等待（[`84a62c8`](https://github.com/Raving4934/Melora/commit/84a62c869d309d1fe071274bea5139d8005bbcb8)）。
- 修复音源检查状态更新导致操作抽屉闪烁的问题（[`0300465`](https://github.com/Raving4934/Melora/commit/0300465cb6be6f23f36c565b39ee95bc288f0717)）。
- 补充非官方交流群与第三方引流风险说明（[`6195ba4`](https://github.com/Raving4934/Melora/commit/6195ba491b06bc179fa153ec3eb702efd179d0bb)）。

[![Android APK](https://img.shields.io/badge/Android-下载%20v0.1.1%20APK%20(arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/Raving4934/Melora/releases/download/android-v0.1.1/melora-android-v0.1.1-arm64-v8a.apk)

> 适用于 Android 8.0 及以上的 ARM64 设备。

### Web / NAS、FPK 与 Docker

> 完整提交区间：[v0.1.0...v0.1.1][0.1.1]

- 新增通过公网 HTTP/HTTPS 链接导入兼容音源脚本（[`49295ac`](https://github.com/Raving4934/Melora/commit/49295ac8198bc8e27fe67cd5137e47622b4556ce)、[`eb0c329`](https://github.com/Raving4934/Melora/commit/eb0c32965435547f031f7b69415bc3e699ae62e5)）。
- 保留公网地址、DNS 结果、重定向与响应大小校验，阻止本地地址、私网地址及 HTTPS 降级到 HTTP（[`49295ac`](https://github.com/Raving4934/Melora/commit/49295ac8198bc8e27fe67cd5137e47622b4556ce)）。
- Web 导入界面会提示 HTTP 明文传输风险，并保持导入错误和加载状态稳定显示（[`eb0c329`](https://github.com/Raving4934/Melora/commit/eb0c32965435547f031f7b69415bc3e699ae62e5)）。

| 版本 | 快速下载 |
| --- | --- |
| 飞牛 FPK · amd64 | [下载安装包](https://github.com/Raving4934/Melora/releases/download/v0.1.1/melora-0.1.1-linux-amd64.fpk) |
| 飞牛 FPK · arm64 | [下载安装包](https://github.com/Raving4934/Melora/releases/download/v0.1.1/melora-0.1.1-linux-arm64.fpk) |
| Docker Compose | [部署配置](https://github.com/Raving4934/Melora/releases/download/v0.1.1/docker-compose.yml) |

**Docker 镜像：** `ghcr.io/raving4934/melora:0.1.1`（支持 `linux/amd64`、`linux/arm64`）。

## [0.1.0] · 初版

### 📱 Android 客户端

- 原生 Android 音乐播放器，独立运行，无需 NAS 或服务器。
- 支持音乐搜索、排行榜、发现、歌单、听书与本地音乐。
- 支持播放队列、歌词、音效、下载和备份。

[![Android APK](https://img.shields.io/badge/Android-下载%20APK%20(arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/Raving4934/Melora/releases/download/android-v0.1.0/melora-android-v0.1.0-arm64-v8a.apk)

> 适用于 Android 8.0 及以上的 ARM64 设备。

### 🖥️ Web / NAS、FPK 与 Docker

- 提供 Web 音乐播放器，支持 Docker 自托管及飞牛 fnOS 部署。
- 支持公开音乐目录浏览、兼容 LX、音乐库与播放管理。

| 版本 | 快速下载 |
| --- | --- |
| 飞牛 FPK · amd64 | [下载安装包](https://github.com/Raving4934/Melora/releases/download/v0.1.0/melora-0.1.0-linux-amd64.fpk) |
| 飞牛 FPK · arm64 | [下载安装包](https://github.com/Raving4934/Melora/releases/download/v0.1.0/melora-0.1.0-linux-arm64.fpk) |
| Docker Compose | [部署配置](https://github.com/Raving4934/Melora/releases/download/v0.1.0/docker-compose.yml) |

**Docker 镜像：** `ghcr.io/raving4934/melora:0.1.0`（支持 `linux/amd64`、`linux/arm64`）。

[Unreleased]: https://github.com/Raving4934/Melora/compare/android-v0.3.4...HEAD
[0.3.4]: https://github.com/Raving4934/Melora/compare/android-v0.3.3...android-v0.3.4
[0.3.3]: https://github.com/Raving4934/Melora/compare/android-v0.3.2...android-v0.3.3
[Android 0.3.3]: https://github.com/Raving4934/Melora/compare/android-v0.3.2...android-v0.3.3
[0.3.2]: https://github.com/Raving4934/Melora/compare/android-v0.3.1...android-v0.3.2
[Android 0.3.2]: https://github.com/Raving4934/Melora/compare/android-v0.3.1...android-v0.3.2
[0.3.1]: https://github.com/Raving4934/Melora/compare/android-v0.3.0...android-v0.3.1
[Android 0.3.1]: https://github.com/Raving4934/Melora/compare/android-v0.3.0...android-v0.3.1
[0.3.0]: https://github.com/Raving4934/Melora/compare/android-v0.2.9...android-v0.3.0
[Android 0.3.0]: https://github.com/Raving4934/Melora/compare/android-v0.2.9...android-v0.3.0
[0.2.9]: https://github.com/Raving4934/Melora/compare/android-v0.2.8...android-v0.2.9
[Android 0.2.9]: https://github.com/Raving4934/Melora/compare/android-v0.2.8...android-v0.2.9
[0.2.8]: https://github.com/Raving4934/Melora/compare/android-v0.2.7...android-v0.2.8
[Android 0.2.8]: https://github.com/Raving4934/Melora/compare/android-v0.2.7...android-v0.2.8
[0.2.7]: https://github.com/Raving4934/Melora/compare/android-v0.2.4...android-v0.2.7
[Android 0.2.7]: https://github.com/Raving4934/Melora/compare/android-v0.2.4...android-v0.2.7
[0.2.4]: https://github.com/Raving4934/Melora/compare/android-v0.2.3...android-v0.2.4
[Android 0.2.4]: https://github.com/Raving4934/Melora/compare/android-v0.2.3...android-v0.2.4
[0.2.3]: https://github.com/Raving4934/Melora/compare/android-v0.2.2...android-v0.2.3
[Android 0.2.3]: https://github.com/Raving4934/Melora/compare/android-v0.2.2...android-v0.2.3
[0.2.2]: https://github.com/Raving4934/Melora/compare/android-v0.2.1...android-v0.2.2
[Android 0.2.2]: https://github.com/Raving4934/Melora/compare/android-v0.2.1...android-v0.2.2
[0.2.1]: https://github.com/Raving4934/Melora/compare/android-v0.2.0...android-v0.2.1
[Android 0.2.1]: https://github.com/Raving4934/Melora/compare/android-v0.2.0...android-v0.2.1
[0.2.0]: https://github.com/Raving4934/Melora/compare/android-v0.1.10...android-v0.2.0
[Android 0.2.0]: https://github.com/Raving4934/Melora/compare/android-v0.1.10...android-v0.2.0
[0.1.10]: https://github.com/Raving4934/Melora/compare/android-v0.1.9...android-v0.1.10
[Android 0.1.10]: https://github.com/Raving4934/Melora/compare/android-v0.1.9...android-v0.1.10
[Android Unreleased]: https://github.com/Raving4934/Melora/compare/android-v0.3.4...HEAD
[Android 0.3.4]: https://github.com/Raving4934/Melora/compare/android-v0.3.3...android-v0.3.4
[Web 0.1.6]: https://github.com/Raving4934/Melora/compare/v0.1.5...v0.1.6
[Web Unreleased]: https://github.com/Raving4934/Melora/compare/v0.1.8...HEAD
[Web 0.1.8]: https://github.com/Raving4934/Melora/compare/v0.1.7...v0.1.8
[Web 0.1.7]: https://github.com/Raving4934/Melora/compare/v0.1.6...v0.1.7
[Web 0.1.5]: https://github.com/Raving4934/Melora/compare/v0.1.4...v0.1.5
[Web 0.1.4]: https://github.com/Raving4934/Melora/compare/v0.1.3...v0.1.4
[Web 0.1.3]: https://github.com/Raving4934/Melora/compare/v0.1.2...v0.1.3
[Web 0.1.2]: https://github.com/Raving4934/Melora/compare/v0.1.1...v0.1.2
[0.1.9]: https://github.com/Raving4934/Melora/compare/android-v0.1.8...android-v0.1.9
[Android 0.1.9]: https://github.com/Raving4934/Melora/compare/android-v0.1.8...android-v0.1.9
[0.1.8]: https://github.com/Raving4934/Melora/compare/android-v0.1.7...android-v0.1.8
[Android 0.1.8]: https://github.com/Raving4934/Melora/compare/android-v0.1.7...android-v0.1.8
[0.1.7]: https://github.com/Raving4934/Melora/compare/android-v0.1.6...android-v0.1.7
[Android 0.1.7]: https://github.com/Raving4934/Melora/compare/android-v0.1.6...android-v0.1.7
[0.1.6]: https://github.com/Raving4934/Melora/compare/android-v0.1.5...android-v0.1.6
[Android 0.1.6]: https://github.com/Raving4934/Melora/compare/android-v0.1.5...android-v0.1.6
[0.1.5]: https://github.com/Raving4934/Melora/compare/android-v0.1.4...android-v0.1.5
[Android 0.1.5]: https://github.com/Raving4934/Melora/compare/android-v0.1.4...android-v0.1.5
[0.1.4]: https://github.com/Raving4934/Melora/compare/android-v0.1.3...android-v0.1.4
[Android 0.1.4]: https://github.com/Raving4934/Melora/compare/android-v0.1.3...android-v0.1.4
[0.1.3]: https://github.com/Raving4934/Melora/compare/android-v0.1.2...android-v0.1.3
[Android 0.1.3]: https://github.com/Raving4934/Melora/compare/android-v0.1.2...android-v0.1.3
[0.1.2]: https://github.com/Raving4934/Melora/compare/android-v0.1.1...android-v0.1.2
[Android 0.1.2]: https://github.com/Raving4934/Melora/compare/android-v0.1.1...android-v0.1.2
[0.1.1]: https://github.com/Raving4934/Melora/compare/v0.1.0...v0.1.1
[Android 0.1.1]: https://github.com/Raving4934/Melora/compare/android-v0.1.0...android-v0.1.1
[0.1.0]: https://github.com/Raving4934/Melora/releases/tag/v0.1.0
[Android 0.1.0]: https://github.com/Raving4934/Melora/releases/tag/android-v0.1.0
