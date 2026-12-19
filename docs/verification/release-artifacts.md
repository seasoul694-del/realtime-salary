# 产物与签名校验

本页记录各版本 APK 的构建命令、产物字节数与签名校验结果。README 只保留最新版本摘要。

## 0.4.0

2026-12-20 实测。本机无 adb 与模拟器，未在真机上安装 0.4.0 的 APK，真机项未验证。

```powershell
$env:JAVA_HOME='E:\project\java\jdk17'
$env:ANDROID_HOME='E:\dsh-android'
$env:ANDROID_SDK_ROOT='E:\dsh-android'
& 'E:\dsh-gradle\gradle-9.6.0\bin\gradle.bat' --no-daemon --offline -PbuildDirSuffix=release4 --rerun-tasks :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

输出尾部为 `BUILD SUCCESSFUL in 2m 53s` 与 `93 actionable tasks: 93 executed`，退出码 0。构建目录为 `app/build-release4/`，下文 APK 路径均相对于该目录。

| 项目 | release | debug |
| --- | --- | --- |
| 路径 | `outputs/apk/release/app-release.apk` | `outputs/apk/debug/app-debug.apk` |
| 字节数 | 1,607,856 | 14,164,657 |
| 体积 | 约 1.53 MiB | 约 13.51 MiB |
| SHA-256 | `9F893E79E90615E8C6ADAA2FF54DDE31D2CC97AB891EAE8EE91B78086112B730` | `895AD5A312E0D52F88B5D580B273A8C2674B4367E5E5D48010BAE81C021CD9B6` |
| 包名 | `com.realtimesalary` | `com.realtimesalary.debug` |
| versionName 与 versionCode | 0.4.0 与 4 | 0.4.0 与 4 |
| minSdk 与 targetSdk | 26 与 37 | 26 与 37 |
| 入口 Activity | `com.realtimesalary.MainActivity` | `com.realtimesalary.MainActivity` |
| 签名证书 SHA-256 | `d7feb23ec88d8aeddc9efa8a334a803bfab6b3b873315269e42cc2141bf44339` | `cce9232fefb9c8244fc21cc39d27a7d3688b9dfd5040d391179e2bc9f253dd5b` |

校验命令与结果。

- `apksigner.bat verify --verbose --print-certs` 对 release 输出 `Verifies`，退出码 0，仅启用 v2 方案（v1、v3、v3.1、v4 均为 false）。签名证书 DN 为 `CN=RealTimeSalary, OU=SideLoad, O=RealTimeSalary, L=Shanghai, ST=Shanghai, C=CN`，密钥算法 RSA 4096 位，证书 SHA-256 与 0.3.0 证书相同。
- `apksigner.bat verify --verbose --print-certs` 对 debug 输出 `Verifies`，退出码 0，仅启用 v2 方案，证书 DN 为 `C=US, O=Android, CN=Android Debug`。
- `aapt2 dump badging` 对 release 输出 `package: name='com.realtimesalary' versionCode='4' versionName='0.4.0'`、`minSdkVersion:'26'`、`targetSdkVersion:'37'`、`launchable-activity: name='com.realtimesalary.MainActivity'`；对 debug 输出 `package: name='com.realtimesalary.debug' versionCode='4' versionName='0.4.0'`。
- `keytool -list -v` 读取 `.signing/realtimesalary-release.jks`，证书 SHA-256 为 `D7:FE:B2:3E:C8:8D:8A:ED:DC:9E:FA:8A:33:4A:80:3B:FA:B6:B3:B8:73:31:52:69:E4:2C:C2:14:1B:F4:43:39`，与本次 release APK 的签名证书逐位相同。
- `aapt2 dump resources` 显示正式包内含 `string/schedule_*` 资源 53 条，与 `app/src/main/res/values/strings_schedule.xml` 的 53 个键数量一致，可作为排期相关界面文案已打进正式包的证据。
- `zipalign -c -v 4` 对两个 APK 均输出 `Verification successful`，退出码 0，4 字节对齐通过。
- 全量单测 73 个套件 972 例，0 失败、0 错误、0 跳过，退出码 0；其中独立验收 `verify/v4` 7 个套件 125 例，见 [0.4.0 独立验收报告](v4-独立验收报告.md)。

## 0.3.0

2026-12-19 实测。本机无 adb 与模拟器，未在真机上安装 0.3.0 的 APK，真机项未验证。

```powershell
$env:JAVA_HOME='E:\project\java\jdk17'
$env:ANDROID_HOME='E:\dsh-android'
$env:ANDROID_SDK_ROOT='E:\dsh-android'
& 'E:\dsh-gradle\gradle-9.6.0\bin\gradle.bat' --no-daemon --offline -PbuildDirSuffix=deep --rerun-tasks :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

输出尾部为 `BUILD SUCCESSFUL in 2m 46s` 与 `93 actionable tasks: 93 executed`，退出码 0。构建目录为 `app/build-deep/`，下文 APK 路径均相对于该目录。

| 项目 | release | debug |
| --- | --- | --- |
| 路径 | `outputs/apk/release/app-release.apk` | `outputs/apk/debug/app-debug.apk` |
| 字节数 | 1,594,624 | 14,102,273 |
| 体积 | 约 1.52 MiB | 约 13.45 MiB |
| SHA-256 | `097ACE5E7DF6398612D9479F8CADDB44038DAF2A0868BEC469B61800A5493722` | `04EF4FDC6B3142ED758E7E367E53E119ED6FB07C0246B015836F03C264E185C0` |
| 包名 | `com.realtimesalary` | `com.realtimesalary.debug` |
| versionName 与 versionCode | 0.3.0 与 3 | 0.3.0 与 3 |
| minSdk 与 targetSdk | 26 与 37 | 26 与 37 |
| 入口 Activity | `com.realtimesalary.MainActivity` | `com.realtimesalary.MainActivity` |
| 签名证书 SHA-256 | `d7feb23ec88d8aeddc9efa8a334a803bfab6b3b873315269e42cc2141bf44339` | `cce9232fefb9c8244fc21cc39d27a7d3688b9dfd5040d391179e2bc9f253dd5b` |

校验命令与结果。

- `apksigner.bat verify --verbose --print-certs` 对 release 输出 `Verifies`，退出码 0，仅启用 v2 方案。签名证书 DN 为 `CN=RealTimeSalary, OU=SideLoad, O=RealTimeSalary, L=Shanghai, ST=Shanghai, C=CN`，密钥算法 RSA 4096 位，证书 SHA-256 与 0.2.0 证书相同。
- `apksigner.bat verify --verbose --print-certs` 对 debug 输出 `Verifies`，退出码 0，仅启用 v2 方案，证书 DN 为 `C=US, O=Android, CN=Android Debug`。
- `aapt2 dump badging` 对 release 输出 `package: name='com.realtimesalary' versionCode='3' versionName='0.3.0'`、`minSdkVersion:'26'`、`targetSdkVersion:'37'`、`launchable-activity: name='com.realtimesalary.MainActivity'`；对 debug 输出 `package: name='com.realtimesalary.debug' versionCode='3' versionName='0.3.0'`。
- `keytool -list -v` 读取 `.signing/realtimesalary-release.jks`，证书 SHA-256 为 `D7:FE:B2:3E:C8:8D:8A:ED:DC:9E:FA:8A:33:4A:80:3B:FA:B6:B3:B8:73:31:52:69:E4:2C:C2:14:1B:F4:43:39`，与本次 release APK 的签名证书逐位相同。
- `aapt2 dump resources` 显示正式包内含 `string/schedule_*` 资源 60 条，与 `app/src/main/res/values/strings_schedule.xml` 的 60 个键数量一致，可作为排期相关界面文案已打进正式包的证据。
- `zipalign -c -v 4` 对两个 APK 均输出 `Verification successful`，退出码 0，4 字节对齐通过。
- 全量单测 53 个套件 735 例，0 失败、0 错误、0 跳过，退出码 0；其中独立验收用例 37 例，见 [0.3.0 独立验收报告](v3-独立验收报告.md)。

## 0.2.0

2026-12-11 实测。

```powershell
$env:JAVA_HOME='E:\project\java\jdk17'
$env:ANDROID_HOME='E:\dsh-android'
$env:ANDROID_SDK_ROOT='E:\dsh-android'
& 'E:\dsh-gradle\gradle-9.6.0\bin\gradle.bat' --no-daemon :app:assembleRelease :app:assembleDebug
```

输出尾部为 `BUILD SUCCESSFUL in 2m 35s` 与 `86 actionable tasks: 51 executed, 10 from cache, 25 up-to-date`，退出码 0。

| 项目 | release | debug |
| --- | --- | --- |
| 路径 | `app/build/outputs/apk/release/app-release.apk` | `app/build/outputs/apk/debug/app-debug.apk` |
| 字节数 | 1,572,188 | 14,063,453 |
| 体积 | 约 1.50 MiB | 约 13.41 MiB |
| SHA-256 | `3D858A67F2CED0AFC5CDD13681FC4ECEF1DCF8EBC4D9EDD3C1CF6E99204E0EC5` | `3311388F8DDA1F30A7983CD1DA9664BB204C028C4CC39F1982DEA6EF540648EB` |
| 包名 | `com.realtimesalary` | `com.realtimesalary.debug` |
| versionName 与 versionCode | 0.2.0 与 2 | 0.2.0 与 2 |
| minSdk 与 targetSdk | 26 与 37 | 26 与 37 |
| 入口 Activity | `com.realtimesalary.MainActivity` | `com.realtimesalary.MainActivity` |
| 签名证书 SHA-256 | `d7feb23ec88d8aeddc9efa8a334a803bfab6b3b873315269e42cc2141bf44339` | `cce9232fefb9c8244fc21cc39d27a7d3688b9dfd5040d391179e2bc9f253dd5b` |

校验命令与结果。

- `apksigner.bat verify --verbose --print-certs` 对 release 输出 `Verifies`，退出码 0，仅启用 v2 方案（v1、v3、v3.1、v4 均为 false）。签名证书 DN 为 `CN=RealTimeSalary, OU=SideLoad, O=RealTimeSalary, L=Shanghai, ST=Shanghai, C=CN`，密钥算法 RSA 4096 位。
- `apksigner.bat verify --verbose` 对 debug 输出 `Verifies`，同样只有 v2 方案启用，证书 DN 为 `C=US, O=Android, CN=Android Debug`。
- `aapt2 dump badging` 对 release 输出 `package: name='com.realtimesalary' versionCode='2' versionName='0.2.0'`、`minSdkVersion:'26'`、`targetSdkVersion:'37'`、`launchable-activity: name='com.realtimesalary.MainActivity'`；对 debug 输出 `package: name='com.realtimesalary.debug' versionCode='2' versionName='0.2.0'`。
- `keytool -list -v` 读取 `.signing/realtimesalary-release.jks`，证书 SHA-256 为 `D7:FE:B2:3E:C8:8D:8A:ED:DC:9E:FA:8A:33:4A:80:3B:FA:B6:B3:B8:73:31:52:69:E4:2C:C2:14:1B:F4:43:39`，与 release APK 的签名证书逐位相同，可确认本次打包使用的是同一把密钥。
- `aapt2 dump resources` 显示正式包内含 `string/schedule_*` 资源 46 条，与 `app/src/main/res/values/strings_schedule.xml` 的 46 个键数量一致。
- release 的 dex 经 R8 混淆，`com.realtimesalary` 包下只保留 `MainActivity` 与 `service.EarningsService` 等清单引用类，其余类名已重命名，因此无法按类名核对排期代码，改以 `schedule_` 资源条目数作为排期界面已打进正式包的证据。
- `zipalign -c -v 4` 对两个 APK 均输出 `Verification successful`，退出码 0，4 字节对齐未破坏。
- 未在设备上安装 0.2.0 的 release 包，真机项未验证。
