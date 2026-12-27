# Android Rust 批处理实验

此工具用于比较 Android ARM64 上的 Kotlin 与 Rust 运算。只接受程序内生成的固定输入，不提供播放入口。常规应用构建不引用本目录。实验中的单批计算不能直接替换需要流式状态、暂停和切换的播放处理器。

## 运行

在本目录中使用仓库的 Android SDK 和 NDK、JDK 17 及带 aarch64-linux-android 目标的 Rust 工具链。离线构建需要已经缓存的 Gradle 依赖。显式指定测试手机的 ADB 序列号。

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

通过工具专用 Gradle 初始化脚本隔离包名、签名、清单和输出目录。仅用于测试。若要分进程查看内存，在卸载前分别运行 `am instrument -w -e only kt` 和 `am instrument -w -e only rs` 并在命令末尾追加同一 runner。每组各执行四遍，读数为最后一次处理后的进程 PSS，包含测试输入、未回收分配及系统共享页。多次交替启动取中位数。

## 口径

每档生成一秒双声道 Float32 的非音乐信号，采样率为 44100、96000、192000、384000 Hz。每次调用都从新状态开始，包含输出分配、处理器初始化、JNI 与数据搬运。预热三轮，交替先后手测十轮。输出一行对应一个场景，`cpu_us` 为计算线程 CPU 时间，`wall_us` 为墙钟时间，斜线左为 Kotlin，右为 Rust。时间单位为微秒。全部通过须出现 `OK rows=25`。

| 操作号 | 处理及验证边界 |
|---|---|
| 16、24、32 | Float32 转小端整数。与 FloatToWidePcmProcessor 逐字节比较，16 位使用该类的通用分支。 |
| 2 | 固定流行预设与现场大厅，Kotlin 用实际音效处理器。Rust 只构造一套固定预设，无淡化切换。 |
| 3 | 对照 PcmPipeline 的 48 kHz 输出，覆盖分数相位与 2、4、8 倍抽取。 |
| 4 | 对照 FastSonic 的 1.5 倍速，原音高和原采样率。 |
| 5 | 合成 4096 份内存 FLAC 元数据，3500 个唯一曲名和歌手键。与 LocalTagReader 的结果排序去重后逐字节比较。Kotlin 还解析音频规格、其他字段和歌词，Rust 只借用两字段，耗时差包含工作量差异。未测文件访问、扫描权限或持久化。 |

浮点结果须长度相同且逐样本最大绝对误差不超过 1e-6。原生调用只接收本测试创建的独立可写直接缓冲区，按容量读写。没有发声、实时输出时限、音轨欠载或功耗测量。请勿把这些结果换算成应用整体加速或常驻内存节省。
