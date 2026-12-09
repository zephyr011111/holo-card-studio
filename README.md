# 全息闪卡工坊 · HoloCard Studio (Rust + Compose Multiplatform / Miuix)

面向 **Android、Linux、Windows** 的轻量级跨平台宝可梦 SAR / UR 全息闪卡 GIF 生成器。

- **渲染内核（`rust-core`）**：纯 Rust 实现，零 OpenCV / Python 运行时依赖，利用 `rayon` 多核并行渲染 48 帧，内置 256 色 Median Cut 自适应调色板与 Floyd-Steinberg 抖动、精确 L2 距离变换、Sobel 油墨微浮雕、8 层金属拉丝厚度切片、双层漂移彩虹衍射及 4 芒十字星闪。
- **跨平台界面（`app`）**：使用 **Compose Multiplatform + Miuix（HyperOS 风格）**，同一套 UI 运行在 Android 手机与 Linux / Windows 桌面端（桌面端支持直接把图片拖入窗口，手机端支持一键保存至系统相册与分享 GIF）。

---

## 目录结构

```text
holo-card-kmp/
├── .github/workflows/build.yml   # GitHub Actions 云端自动构建（Android APK + Linux + Windows）
├── rust-core/                    # 纯 Rust 渲染核心（命令行 holo-card + JNI 动态库 holo_core）
└── app/                          # Compose Multiplatform + Miuix 跨平台图形界面
```

---

## 三步通过 GitHub Actions 云端自动编译（无需本机装 SDK）

1. 在 GitHub 新建一个仓库（例如 `holo-card-studio`）。
2. 将本目录推送到仓库的 `main` 分支：
   ```bash
   git init
   git add .
   git commit -m "init holo-card-kmp"
   git branch -M main
   git remote add origin https://github.com/<你的用户名>/holo-card-studio.git
   git push -u origin main
   ```
3. 打开 GitHub 仓库的 **Actions** 页面，等待约 5～8 分钟构建完成，即可在产物列表中直接下载：
   - `android-apk`：Android 安装包（支持 `arm64-v8a` / `armeabi-v7a`）
   - `desktop-linux-x64`：Linux 桌面版 `.deb` 安装包与绿色免安装 `.tar.gz`
   - `desktop-windows-x64`：Windows 桌面版免安装 `.zip`
   - `rust-linux-x64` / `rust-windows-x64`：纯原生命令行 `holo-card`（仅几 MB）

> 推送标签 `git tag v1.0.0 && git push origin v1.0.0` 时，Actions 会自动把所有平台包发布到 GitHub Releases。

---

## 本地编译参考（若本机已安装对应环境）

### 1. Rust 命令行版
```bash
cd rust-core
cargo test --release
cargo build --release
./target/release/holo-card input.png --width 460 --preview
```

### 2. Linux / Windows 桌面图形版
先编出原生动态库放入 `app/composeApp/src/desktopMain/resources/native/<linux-x64|windows-x64>/`，再运行：
```bash
gradle -p app :composeApp:run
```

### 3. Android APK
```bash
cd rust-core
cargo ndk -t arm64-v8a -t armeabi-v7a -o ../app/composeApp/src/androidMain/jniLibs build --release
cd ..
gradle -p app :composeApp:assembleRelease
```
