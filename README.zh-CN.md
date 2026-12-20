# 面向旧版 Android（API 19）的 LocalSend 接收端

[English](README.md) | 简体中文

为无法运行官方 LocalSend 应用（要求 Android 5.0+）或 LocalSend-Kotlin（要求 API 21+）的设备提供的最小 LocalSend v2 接收端。仅接收。

## 测试环境

- 设备：Kindle Oasis 1 (IMX6SL)，Android 4.4.2 (API 19)，armeabi-v7a，约 383 MB 内存
- 发送端：LocalSend 1.17.0（PC）
- TLS：Conscrypt 2.5.2 提供 TLS 1.2；NanoHTTPD 2.3.1 提供 HTTPS 服务

## 协议覆盖

| 接口 | 方法 | 状态 |
|---|---|---|
| `/api/localsend/v2/register` | POST | 已支持 |
| `/api/localsend/v2/info` | GET | 已支持 |
| `/api/localsend/v2/prepare-upload` | POST | 已支持 |
| `/api/localsend/v2/upload` | POST | 已支持 |
| `/api/localsend/v2/cancel` | POST | 已支持 |

## 构建

本项目使用手工构建脚本，不使用 Gradle。

依赖：

- JDK 17（`JAVA_HOME`，已用 17.0.2 验证）
- Android SDK Platform 19（`platforms/android-19/android.jar`）
- Android SDK Build-Tools 36.0.0（`aapt2`、`d8`、`apksigner`）
- Python 3（`package_apk.py` 用于组装 APK）
- bash（Windows 上为 Git Bash）

构建：

```bash
bash build.sh
```

输出：`dist/localsend-receiver-legacy.apk`。

脚本执行以下步骤：

1. 从 `libs/conscrypt-android-2.5.2.aar` 中提取 `classes.jar`。
2. 运行 `aapt2 compile --dir res` 编译资源。
3. 运行 `aapt2 link` 链接资源与 `AndroidManifest.xml`，并生成 `R.java`。
4. 使用 `javac -source 8 -target 8` 针对 `platforms/android-19/android.jar` 编译。
5. 运行 `d8 --min-api 19` 生成 `classes.dex`。
6. 运行 `package_apk.py`，将 `assets/` 与 `lib/armeabi-v7a/libconscrypt_jni.so` 一起组装为 `build/unsigned.apk`。
7. 使用 `probe.jks` 通过 `apksigner` 签名（仅 v1 签名）。

## 安装

```bash
adb install -r dist/localsend-receiver-legacy.apk
```

## 使用方法

1. 启动应用，服务会自动运行。
2. 在 PC 端 LocalSend 中发现设备（组播问题见“已知限制”）。
3. 发送文件，文件保存到 `/storage/emulated/0/Download/LocalSend/`。
4. 可选：在应用中开启“接收前确认”，接收前会弹框确认。

## 配置

- 接收前确认开关：保存在 SharedPreferences 中（键：`confirm_before_receive`，默认关闭）。
- 目标目录固定，不可配置。

## 已知限制

- 组播发现跨接口/跨网段不可靠：PC 端可能收不到设备的公告，需从 PC 向设备发送单播 UDP 公告（端口 53317）触发，或手动输入设备 IP。本版本未提供自动发现兜底。
- 默认无条件接收：局域网内任何 LocalSend 客户端都可向设备写入文件。请在可信网络使用，或开启接收前确认。
- 无 PIN 校验。
- 仅接收，不发送。
- 服务运行在 Activity 内；切到后台后可能被系统回收。未使用前台 Service。
- 目标目录固定为 `/storage/emulated/0/Download/LocalSend/`。

## 技术说明

- Android 4.4 默认不启用 TLS 1.2，必须使用 Conscrypt 2.5.2（更高版本不再支持 API 19/20）。
- Conscrypt 2.5.2 AAR 声明 minSdk 为 9，包含 `armeabi-v7a` 原生库。
- NanoHTTPD 自定义 `IStatus.getDescription()` 必须包含数字状态码（如 `422 Checksum mismatch`），否则状态行格式错误。
- 自签证书的 SHA-256 指纹用作 LocalSend 的 `fingerprint` 字段。
- `aapt2` 会按照 `AndroidManifest.xml` 中声明的包名生成 `R.java`；生成目录必须在 `javac` 的源码路径中。
- 界面仅使用系统控件（`Switch`、`AlertDialog`、`ListView`），不依赖 AndroidX 或 Material。
- 在该 Kindle 固件上，`adb shell` 通过 `/sdcard`（链接到 `/storage/emulated/legacy`）访问存储，而应用报告的路径为 `/storage/emulated/0/Download/LocalSend/`；使用 `adb pull` 时请使用 `/sdcard/...`。

## 致谢

本项目独立实现了 LocalSend 协议 v2.2，与 LocalSend 项目无关联，也未复用其代码库。LocalSend 本身采用 Apache-2.0 许可证。

## 许可证

MIT
