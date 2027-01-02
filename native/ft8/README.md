# FT8 原生库

## 构建

安装 rustup 和 stable 工具链，将 Cargo 加入 PATH。在本目录执行对应平台的一次性准备命令。

Android 需要 Android SDK、NDK 和四个 Rust 目标。Gradle 从 Android 插件获取 NDK 目录，调用 cargo-ndk 生成各 ABI 的 `libft8core.so`。

NDK 版本统一由根目录 `gradle/libs.versions.toml` 的 `android-ndk` 固定，本机需安装该版本。GitHub Actions 直接使用 `ubuntu-24.04` 镜像预装的 Android SDK 和 NDK，不增加 SDK Manager 安装步骤。升级版本时先核对[运行器预装清单](https://github.com/actions/runner-images/blob/main/images/ubuntu/Ubuntu2404-Readme.md#android)，选择镜像已有的版本。

Android 的 Cargo 缓存位于 `androidApp/build/native/ft8/`，按 NDK 版本和最低 API 隔离，切换工具链时会重新编译。

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android
cargo install cargo-ndk --version 4.1.2 --locked
```

iOS 支持 ARM64 真机和模拟器。Xcode 构建阶段调用 `build-ios.sh` 生成 `libft8core.a`。Swift Package 提供接口声明，链接时需要对应平台的静态库。

```sh
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
```

## 验证

在本目录运行 `cargo test --release --locked` 检查软合并、频谱和采样时序。在仓库根目录运行 `./gradlew :shared:testAndroidHostTest` 检查 JNI、收发回环及 WebSDR 录音解码。主机测试只需要本机 Rust 目标。
