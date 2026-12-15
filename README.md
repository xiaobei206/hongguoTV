## 当前正式版本：1.1.18 / versionCode 29 · OpenHongGuo SDK v1.1.3

- 固定构建自有 OpenHongGuo v1.1.3（commit `1709879da9a20c520e66fc12aeaacadd3419011f`），修复明文 video_tab 视频被旧 DRM 元数据误判的问题。
- CI 验证 SDK/mobile-core、TV 单测、Lint、正式签名、16 KB ELF/ZIP 对齐和 SHA-256；真实电视首播、切集及硬件解码仍需目标设备验收。

## [1.1.15] - 2026-12-08

### openhongguo v1.0.8：HEVC VPS/DPB 感知 level 修复
- 电视端正式构建固定升级到自有 `openhongguo v1.0.8`（tag peeled commit `1868fed07a6cbeb72fbef76d0730d89d7476ecde`）；构建前检查 tag 对应的完整源码 commit，不依赖滚动 main。
- 新 SDK 同步 HEVC VPS decoded-picture-buffer（DPB）感知的 level 归一化：同时考虑分辨率、帧率和 VPS 声明的 DPB 容量，避免高参考帧 1080p 流被选到不满足 DPB 要求的 level。
- 保留 hongguoTV 专用身份策略：空 HTTP 200/空体仍不触发 MiniReel 或共享匿名身份刷新；只对明确播放业务码 110001 保留 MiniReel 专用身份恢复。继续运行开心果共享诊断补丁并在 TV 补丁后复测。
- 保留 Android 6.0 / API 23、Media3/CENC、16 KB ELF/ZIP 对齐、固定正式签名证书、收藏/历史/进度及手机局域网接力。
- 版本升至 `1.1.15` / `versionCode 26`；CI 必须通过 SDK/mobile-core Go 测试、AAR 构建、TV 单测、Lint、签名校验、16 KB 对齐和 SHA-256。真实电视 HEVC 解码、切集和长时间稳定性仍需实机验证。

## v1.1.14 · openhongguo v1.0.7

- 正式 TV APK 固定升级到自有 `openhongguo v1.0.7`（commit `d4080728a1ee077ac776314e3a33b9d9b39b1146`），沿用通过 Android CI 的共享诊断补丁 `c179de8577f0a18f7b1702ab0111f8afdddd6fc2`。
- 接入独立 MiniReel 播放身份和两小时缓存；电视专用补丁继续禁止空 HTTP 200 触发身份刷新，但保留播放业务码 110001 的独立播放身份刷新。
- 保留 TV 的空响应不自动轮换共享匿名身份策略、手动身份失败回滚、Android 6 / API 23、16 KB 对齐、Media3/CENC、遥控器、收藏/历史/进度和局域网接力。
- 版本为 `1.1.14` / `versionCode 25`；真实电视首播、切集、硬件解码与长时间稳定性仍需实机验收。

## v1.1.13 · openhongguo v1.0.6

- SDK 精确固定至自有 openhongguo v1.0.6（commit `f64f149b4a8dbd46f74a6879d52d14c3ebf207ba`），共享补丁固定为已通过开心果 Android CI 的 `8dab43f66c6a520ad0dd37920c8ba9160dc29f2f`。
- 详情、排行、弹幕同步 V5 签名和请求元数据，播放优先 VideoTab 并按 SDK 有界规则回退。
- 保留 TV 专用空 HTTP 200 不自动换身份策略、明确 110001 边界、手动身份失败回滚、收藏、历史、播放进度、缓存和局域网接力。
- 当前版本 `1.1.13` / `versionCode 24`；最低 Android 6.0 / API 23 不变。


# 红果 TV（hongguoTV）

面向 Android TV、电视盒子和可安装 APK 的智慧屏的红果短剧客户端。项目是个人维护的非官方客户端，与红果及电视品牌厂商无关联。

当前发布版本：**1.1.15**（2026-12-03）

## 主要功能

- **为遥控器设计的电视界面**：侧边导航、海报网格、清晰的焦点高亮和 D-pad 操作。
- **快速列表加载**：首页、排行榜、新剧上线和搜索首批内容立即呈现，后台异步补载目标为 100 部；首页启动后错峰预热默认排行榜和新剧首批数据，滚动接近列表底部继续续载，短页/空页有界处理。
- **播放与选集**：Media3 ExoPlayer、CENC 渐进解密、失败重试与诊断；控制栏隐藏时左/右跳转 10 秒、上/下切换上一集/下一集；控制栏显示时方向键移动焦点，选集由独立按钮打开。
- **观看历史与收藏**：确认历史卡片即可从上次的剧集和播放位置继续，不必先绕到详情页。
- **与开心果手机/平板端协作**：支持局域网一次性交接播放任务，以及向手机发送播放诊断。
- **自动更新**：Release APK 附带 SHA-256 校验；下载失败时可切换经过可信摘要校验的 HTTPS 备用源，不关闭 TLS 证书验证。

TV 端与「开心果」手机/平板端独立发布，复用 openhongguo Kotlin 内容模型、红果 SDK 调用链、CENC 解密和 Media3 播放实现；电视界面单独面向遥控器和低内存设备优化。

## 下载

前往 [GitHub Releases](https://github.com/xiaobei206/hongguoTV/releases) 下载最新的通用 APK。对应版本的 SHA-256 校验文件与 APK 一起提供。

## 设备与系统

- 最低 Android 6.0（API 23），单一通用 APK。
- 设计和性能基准包括小米全面屏电视 E55A / E55S、东芝 75U6900C，以及可安装 Android APK 的华为智慧屏。
- 不同电视固件对应用安装、遥控器按键和硬件解码器的处理可能不同；CI 构建通过不代表所有机型已经完成实机验收。

## v1.1.11 · SDK v1.0.3

- 正式 TV Release 固定使用自有 [openhongguo v1.0.3](https://github.com/xiaobei206/openhongguo/releases/tag/v1.0.2)，commit `c38e6e063173845b3f65f8f294981a38d41321ba`。
- 开心果共享诊断补丁固定为 `c69209cb1b61e7daa9c384ead14b501f9220f8c2`；不跟随滚动 main。
- 自动化会先校验 SDK commit，再运行 Go SDK、Android binding、TV 单元测试、Lint、Release 签名与 16 KB 对齐检查。
- 当前版本：`1.1.11` / `versionCode 22`；最低 Android 6.0 / API 23 不变。

## 构建

正式 CI 使用固定版本的 Go SDK 源码构建 Android AAR，而不是直接使用 Maven 上的旧 SDK 包：

- openhongguo v1.0.3：`c38e6e063173845b3f65f8f294981a38d41321ba`
- 开心果共享 SDK 补丁：`c69209cb1b61e7daa9c384ead14b501f9220f8c2`
- 工具链：Go 1.26、JDK 17、Android SDK 36、NDK 28.2.13676358，以及固定版本的 gomobile（见 Android CI 工作流）。

本地构建还需要 Python 3、Git，并先按 CI 的固定版本生成 AAR。以下命令在已配置好 Android SDK / NDK 的 Bash 环境中执行：

    mkdir -p .build
    git clone https://github.com/xiaobei206/openhongguo .build/openhongguo
    git -C .build/openhongguo checkout c38e6e063173845b3f65f8f294981a38d41321ba
    git clone https://github.com/xiaobei206/kaixinguo-android .build/kaixinguo
    git -C .build/kaixinguo checkout c69209cb1b61e7daa9c384ead14b501f9220f8c2
    export PATH="$(go env GOPATH)/bin:$PATH"
    export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
    python3 .build/kaixinguo/scripts/patch-openhongguo.py .build/openhongguo
    cd .build/openhongguo
    go test ./...
    cd bindings/mobile/core && go test ./... && cd ../../..
    go install golang.org/x/mobile/cmd/gomobile@v0.0.0-20261011034528-197770444867
    gomobile init
    cd bindings/mobile && chmod +x build.sh && ./build.sh android
    cd ../../../../
    ./gradlew testDebugUnitTest assembleDebug -PpatchedOpenhongguoAar="$PWD/.build/openhongguo/bindings/mobile/android/build/outputs/aar/openhongguo-release.aar"

Android Studio 在未传入 AAR 时仍可使用 Maven 依赖完成 IDE 同步；但该依赖只是旧版本的 classpath 兜底。**APK / AAB 打包会强制要求上面固定版本的 AAR**，避免本地构建意外带入没有当前修复的 SDK。正式 Release 由 GitHub Actions 自动构建、签名校验并生成 APK 与 SHA-256 文件。

仓库中用于自动化发布的签名材料是公开的，**不能用于安全敏感应用**；相同签名可被任何人使用，因此它不能单独证明 APK 来源。请勿将该密钥复用于其他项目。

## 文档与反馈

- [更新日志](CHANGELOG.md)：按版本记录功能、修复与验证说明。
- [第三方代码与许可](THIRD-PARTY-NOTICES.md)：复用代码与依赖的来源和许可。
- [问题反馈](https://github.com/xiaobei206/hongguoTV/issues)：请尽量提供电视型号、Android 版本和可复现步骤。

本项目仅接入用户可合法访问的服务，不提供、不存储或分发视频内容。第三方接口可能变化、限流或停止服务。