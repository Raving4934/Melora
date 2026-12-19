# Third-Party Notices and Licenses / 第三方开源组件声明

Melora incorporates or interfaces with open-source software packages under their respective licenses. This document lists the third-party components and their applicable license terms.

---

## 1. LX Music SDK & Source Protocol Specification

- **Upstream Project**: [lyswhut/lx-music-desktop](https://github.com/lyswhut/lx-music-desktop)
- **Copyright**: Copyright (c) 2019-present lyswhut
- **License**: [Apache License, Version 2.0](http://www.apache.org/licenses/LICENSE-2.0)
- **Notice**:
  Parts of the public catalog metadata structures and extension protocol compatibility interfaces in this repository are derived from or compatible with LX Music, licensed under Apache License 2.0.

```
                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
```

---

## 2. QuickJS Javascript Engine

- **Upstream Project**: [Bellard / QuickJS](https://bellard.org/quickjs/)
- **Version**: 2026-06-04 (with Melora's request-scoped job tracking)
- **Copyright**: Copyright (c) 2017-2025 Fabrice Bellard, Charlie Gordon
- **Float64 Conversion (dtoa)**: Copyright (c) 2024 Fabrice Bellard
- **License**: MIT License

```
Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.
```

---

## 3. AndroidX Media3 / ExoPlayer

- **Upstream Project**: [AndroidX Media3](https://github.com/androidx/media)
- **Copyright**: Copyright (C) The Android Open Source Project
- **License**: Apache License 2.0

---

## 4. FFmpeg 9.1 (Android)

Melora for Android uses [FFmpeg 9.1](https://ffmpeg.org/download.html) under the [GNU Lesser General Public License, version 2.1 or later](https://github.com/FFmpeg/FFmpeg/blob/n9.1/COPYING.LGPLv2.1). Copyright and attribution notices remain in the corresponding FFmpeg source files. The complete LGPL text is available in the Android app under About → Open Source Licenses.

The APK packages FFmpeg as `libmelora_av.so`. Melora’s JNI library `libmelora_audio.so` links to it dynamically. The [Android audio build instructions](android/tools/audio/README.md) explain how to rebuild FFmpeg and use an interface-compatible replacement. Each Android release containing this library provides the matching FFmpeg source archive alongside the APK. The [unmodified upstream 9.1 archive](https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz) is also available directly from FFmpeg.

Melora’s non-commercial terms apply to Melora’s own software. FFmpeg retains its LGPL terms, including the rights to use, modify and redistribute it. Users may substitute a compatible build for their own use and reverse engineer the combined work to debug such modifications as permitted by LGPL section 6.

---

## 5. React & TypeScript Ecosystem

- **React**: Copyright (c) Meta Platforms, Inc. and affiliates. MIT License.
- **TypeScript**: Copyright (c) Microsoft Corporation. Apache License 2.0.
- **Vite**: Copyright (c) 2019-present, Yuxi (Evan) You and Vite contributors. MIT License.
