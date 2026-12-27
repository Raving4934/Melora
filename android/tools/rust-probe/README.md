# Android Rust 批处理实验

此工具用于比较 Android ARM64 上的 Kotlin 与 Rust 运算。只接受程序内生成的固定输入，不提供播放入口。常规应用构建不引用本目录。PCM 转换、重采样和倍速已迁至应用 DSP，仅通过分块模式测试。实验中的单批计算不能直接替换需要流式状态、暂停和切换的播放处理器。

## 运行

在 Linux x86_64 上使用仓库的 Android SDK、NDK 30.0.16248370、JDK 17 及带 aarch64-linux-android 目标的 Rust 工具链（本次为 1.93.0）。离线构建需要已经缓存的 Gradle 依赖。显式指定测试手机的 ADB 序列号。

```sh
cargo test --offline --release
cargo clippy --offline --all-targets -- -D warnings
cargo clippy --offline --target aarch64-linux-android -- -D warnings
./build.sh '-Dorg.gradle.jvmargs=-Xmx2560m -XX:ActiveProcessorCount=3 -Dfile.encoding=UTF-8'
pkg=com.leyu.melora.rustprobe
runner="$pkg/com.leyu.melora.playback.RustProbe"
adb -s "$ANDROID_SERIAL" install build/apk/outputs/apk/release/app-release.apk
adb -s "$ANDROID_SERIAL" shell cmd package compile -m speed -f "$pkg"
adb -s "$ANDROID_SERIAL" shell am instrument -w "$runner"
adb -s "$ANDROID_SERIAL" uninstall "$pkg"
```

通过工具专用 Gradle 初始化脚本隔离包名、签名、清单和输出目录。仅用于测试。若要分进程查看内存，在卸载前分别运行 `am instrument -w -e only kt` 和 `am instrument -w -e only rs` 并在命令末尾追加同一 runner。每组预热三遍，请求 GC 并等待 80 ms，保留下一次计算所需的输入和工作区，在第 4 次调用前读取 `active effects/采样率 PSS(KiB)`。每种模式多次交替启动取中位数。进程 PSS 受已加载代码、系统共享页与回收时机影响，无法反映单次调用内部临时内存峰值。

## 口径

每档生成一秒双声道 Float32 的非音乐信号，采样率为 44100、96000、192000、384000 Hz。每次从曲首状态开始，Rust 按音频输出帧数与位宽分配并复用直接输出缓冲区，Kotlin 复用音效处理器并在每次调用前 flush。计时包含处理过程中的临时分配、JNI 和搬运，排除信号生成和结果比较。预热三轮，交替先后顺序测十轮。输出一行对应一个场景，`cpu_us` 为计算线程 CPU 时间，`wall_us` 为墙钟时间，斜线左为 Kotlin，右为 Rust。时间单位为微秒。全部通过须出现 `OK rows=4`。

固定流行预设与现场大厅，Kotlin 使用实际音效处理器，Rust 使用固定预设，两端不切换音效。

首次对照要求浮点结果长度相同且逐样本最大绝对误差不超过 1e-6。预热和计时的每轮都在计时区外逐字节比对两端结果。原生调用只接收本测试创建的独立可写直接缓冲区，按容量读写。没有发声、实时输出时限、音轨欠载或功耗测量。请勿把这些结果换算成应用整体加速或常驻内存节省。

## 分块播放对照

安装后、卸载前执行 `adb -s "$ANDROID_SERIAL" shell am instrument -w -e only stream "$runner"`。在待比较的两个提交上分别运行，同一手机交替测试。每个版本都使用本身的 PcmPipeline，按 1024 帧切分一秒双声道 Float32 输入，三种输入采样率分别测三个位宽、1.5 倍速、1.5 倍速转 24 位和 0.75 倍速转 16 位。

按场景先核对输出字节数及首轮 CRC32。预热三轮，记录随后八轮的线程 CPU 时间（含结尾排空，不含配置和 reset）及每块写入的 P95、P99 耗时，单位纳秒。PSS 在最后一次预热排空后、reset 之前采样，单位 KiB。该模式只在内存中消费 PCM，无法反映硬件播放欠载或整机功耗。成功时输出 `OK streams=18`。

将上面的 `-e only stream` 换为 `-e only rate` 可比较实际重采样管线。共 7 组输入输出率，包括 44.1 与 48 kHz 双向转换、96 至 44.1 kHz、2/4/8 倍降至 48 kHz 和 768 至 384 kHz。每组分别测原速 Float32 与 1.5 倍速转 24 位。成功时输出 `OK streams=14`。同一输入输出率、位宽和速度的两版结果应先比对长度与 CRC32，再比较计时。

## 曲库标签读取

安装后、卸载前执行 `adb -s "$ANDROID_SERIAL" shell am instrument -w -e only library "$runner"`。在待比较的提交上使用相同测试入口。分别读 4096 份有重复曲名的 FLAC 元数据和 同一份带 256 KiB 图片字段的元数据 64 次。按实际扫描模式读取，预热三次后测八次线程 CPU 时间，计时后逐条校验文本、年份、歌词和封面。成功输出 `OK library=2`。全部输入在内存构造，不接触手机曲库，不含系统媒体查询、文件访问或索引落盘。
