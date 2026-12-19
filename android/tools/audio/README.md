# Android FFmpeg 音频库

Android APK 包含独立的 FFmpeg 9.1 动态库 `libmelora_av.so`，适用 LGPL-2.1-or-later。Melora 的 JNI 动态库 `libmelora_audio.so` 在运行时链接它。随包许可正文可在「关于 → 开源许可 → FFmpeg 9.1」查看。FFmpeg 自身适用 LGPL，Melora 项目的非商用条款适用于 Melora 自身软件。[第三方声明](../../../THIRD_PARTY_NOTICES.md) · [FFmpeg 9.1 许可](https://github.com/FFmpeg/FFmpeg/blob/n9.1/LICENSE.md)

## 对应源码

在与所用 APK 版本相同的 [Android 发布页](https://github.com/Raving4934/Melora/releases) 下载资产 `ffmpeg-9.1.tar.xz`，并使用该发布标签下的构建脚本。也可从 [FFmpeg 官方发布目录](https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz) 获取同一压缩包。默认构建使用这份上游源码，关闭 GPL、nonfree 和 version3 选项。完整编译选项和链接步骤在 [build-android.sh](build-android.sh) 中。

```text
SHA-256  1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433
```

发布含 FFmpeg 的 APK 时，将对应源码压缩包作为同页独立资产发布。APK 随包包含完整许可和版权来源。若分发的动态库使用修改过的 FFmpeg 源码，同时提供对应源文件、改动与构建说明。[FFmpeg 许可清单](https://ffmpeg.org/legal.html)

## 重编原版动态库

安装项目配置的 Android SDK 和 NDK `30.0.16248370`。FFmpeg 动态库的最低 Android API 为 26。正式版使用 `arm64-v8a`，Debug 也可生成用于模拟器的 `x86_64`。在仓库根目录执行以下命令。

```bash
cd android
./gradlew :app:buildReleaseMeloraAudio
./gradlew :app:buildDebugMeloraAudio -Pmelora.debugAbi=x86_64
```

构建会校验源码压缩包的 SHA-256。预先下载的压缩包可放在 `${GRADLE_USER_HOME:-$HOME/.gradle}/caches/melora-ffmpeg/downloads/ffmpeg-9.1.tar.xz`。如用 `-Pmelora.ffmpegCacheDir=/路径` 指定无空格的缓存目录，则将压缩包放在该目录的 `downloads/` 子目录中。

## 重编并替换 FFmpeg

解包源码后修改 FFmpeg，再传入源码目录。以下命令在仓库根目录运行，示例使用 Linux 的 NDK 和正式版 ABI。自备源码在独立目录构建。

```bash
ndk="$ANDROID_HOME/ndk/30.0.16248370"
abi=arm64-v8a
cache_dir="$(mktemp -d /tmp/melora-ffmpeg-cache.XXXXXX)"
native_dir="$(mktemp -d /tmp/melora-ffmpeg-native.XXXXXX)"
modified_source="/绝对路径/ffmpeg-9.1"

bash android/tools/audio/build-android.sh "$ndk" "$abi" 26 "$cache_dir" \
  android/app/src/main/cpp/melora_audio.c "$native_dir" true "$modified_source"
```

产物位于 `$native_dir/$abi/`。替换库使用相同的 ABI、`libmelora_av.so` SONAME 和 JNI 所需的导出接口。可用 NDK 的 `llvm-readelf -dW` 查看 `libmelora_audio.so` 的 `NEEDED` 和替换库的 `SONAME`，用 `llvm-nm -D --defined-only` 比较导出符号。

要替换已有 APK，保留原 `libmelora_audio.so`，将编好的 FFmpeg 库放入对应 ABI 的 `lib/<ABI>/libmelora_av.so`。以下示例复制原 APK，更新库条目并使用自己的签名密钥签署新副本。按本机路径设置变量。

```bash
app_apk="/绝对路径/melora.apk"
replacement="$native_dir/$abi/libmelora_av.so"
build_tools="$ANDROID_HOME/build-tools/37.0.0"
keystore="/绝对路径/自己的签名密钥.jks"
repack_dir="$(mktemp -d /tmp/melora-ffmpeg-apk.XXXXXX)"

mkdir -p "$repack_dir/lib/$abi"
cp "$app_apk" "$repack_dir/repacked.apk"
cp "$replacement" "$repack_dir/lib/$abi/libmelora_av.so"
(
  cd "$repack_dir"
  zip -q -0 repacked.apk "lib/$abi/libmelora_av.so"
)
"$build_tools/zipalign" -P 16 4 "$repack_dir/repacked.apk" "$repack_dir/aligned.apk"
"$build_tools/apksigner" sign --ks "$keystore" --out "$repack_dir/melora-rebuilt.apk" "$repack_dir/aligned.apk"
"$build_tools/apksigner" verify "$repack_dir/melora-rebuilt.apk"
```

Android 对覆盖安装要求匹配签名。可用项目的 Debug APK 和自己的签名做替换验证，Debug 的应用 ID 带 `.debug` 后缀。[zipalign 文档](https://developer.android.com/tools/zipalign) · [apksigner 文档](https://developer.android.com/tools/apksigner)
