# 实时工资 RealTimeSalary

安卓端实时工资应用。开始工作后主界面的金额每秒跳动，切到后台由前台服务在通知栏继续刷新；历史记录按月汇总，以日期倒序的横向条纹展示。

0.2.0 起提供两种计费方式：实时页手动开始与结束计时，排期页按自定义的每日上下班时间由系统墙钟自动计算。两页共用同一份账本与同一套统计。0.3.0 起排期可分别为工作日与周末设置时间段，统计页今日行每秒跟随实时金额，条纹首次出现时以弹性动画生长。

## 功能

- 四种薪资模式：时薪、日薪、月薪、年薪。月薪与年薪按月计薪天数 21.75 与当月假期天数摊薄。
- 每秒刷新：金额由累计时长一次算出，刷新只改变显示，不逐秒累加。
- 手动倍率：1.0、1.5、2.0、3.0，切换时闭合旧分段并开启新分段。
- 前台服务通知：应用在前台或后台亮屏时每秒更新，熄屏后每 10 秒更新。
- 开始、暂停、继续、结束，结束前二次确认。
- 月度统计：月合计、总工时、出勤天数、日均金额、最高单日；日期倒序，条纹首次出现时自左向右弹性生长，过冲约 10% 后回弹一至两次再收敛，右侧金额随生长同步增长到目标值。
- 记录保护：签入落盘审计、30 秒心跳、启动恢复对话框、账本损坏时回退备份并提示。
- 金额小数位按时薪自适应，可固定为 2、3、4 位。
- 固定深色紫黑主题，纯黑背景，无浅色模式。
- 排期模式（0.2.0 新增）：自定义每日 1 至 6 段上下班时间，允许跨午夜，按系统墙钟每秒计算当日已赚，并实时同步到统计页。
- 周末排期（0.3.0 新增）：工作日（周一至周五）与周末（周六、周日）各可设一套时间段与每段倍率。周末未单独设置时沿用工作日的一套；打开「周末单独设置」但未设任何时间段时，周末当日不工作、不计金额。只按周六周日区分，不识别法定节假日。
- 统计页今日行（0.3.0 新增）：今日行的条纹比例与右侧金额每秒跟随今日实时金额变化，今日金额超过其余各日的最高值时今日行满格并以最高日样式显示，其余各行按新的最高值重算比例。今日行在排期启用当日即使账本尚无当日记录也会出现。
- 弹性动画（0.3.0 新增）：统计页条纹首次进入视野时用弹簧动画（阻尼比 0.6、刚度 300）从 0 生长，同日已播放过的行不重播。

## 安装

正式版 v0.3.0 已在 [Releases](https://github.com/seasoul694-del/realtime-salary/releases/tag/v0.3.0) 提供：

- 正式包 `realtime-salary-0.3.0-release.apk`，包名 `com.realtimesalary`，1,594,624 字节，Android 8.0（API 26）及以上。
- debug 包 `realtime-salary-0.3.0-debug.apk`，包名 `com.realtimesalary.debug`，14,102,273 字节，可与正式包共存。

1. 在手机上打开 Release 页面，下载正式包。
2. 允许浏览器或文件管理器安装未知来源应用。
3. 安装后打开，首次进入薪资设置页，填写金额、每日工时与假期天数并保存；回到首页点开始。
4. 首次启动会弹电池优化对话框，建议允许；第一次点开始时允许通知权限。
5. 从 v0.2.0 或 v0.1.0 升级可直接覆盖安装：versionCode 由 2 升到 3，签名证书与此前各版相同。

正式包签名证书 SHA-256：`d7feb23ec88d8aeddc9efa8a334a803bfab6b3b873315269e42cc2141bf44339`。

上一版 v0.2.0 仍可在 [v0.2.0](https://github.com/seasoul694-del/realtime-salary/releases/tag/v0.2.0) 下载，v0.1.0 见 [v0.1.0](https://github.com/seasoul694-del/realtime-salary/releases/tag/v0.1.0)。

## 构建

需要 JDK 17、Gradle 9.6.0 与 Android SDK 37。

- platforms/android-37.0、platforms/android-37.1、build-tools/36.0.0、platform-tools
- AGP 9.5.3、Kotlin 2.5.0、Compose BOM 2026.12.00
- compileSdk 37（次版本 1）、targetSdk 37、minSdk 26

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk17'
$env:ANDROID_HOME = 'C:\path\to\android-sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
gradle :app:assembleDebug
```

debug 构建的包名带 `.debug` 后缀，可与 release 共存。release 包需要本机的 `.signing/` 与 `keystore.properties`，这两个文件不在仓库内。

## 技术栈

- Kotlin 2.5.0、Jetpack Compose、Material 3
- DataStore 与 kotlinx.serialization 保存账本
- 前台服务类型 specialUse，通知渠道 IMPORTANCE_LOW
- 单模块 `:app`，单 Activity，底部导航三入口

## 数据与隐私

- 全部记录保存在本机，主文件 `ledger.json`，备份文件 `ledger.bak.json`。
- 无账号、无云同步、无网络请求。
- 权限只包含通知、前台服务与电池优化豁免，不申请定位、相机、麦克风、通讯录、短信。

## 后台留存

应用使用前台服务维持计时与通知。ColorOS 等系统可能限制后台运行。按计划书 5.6 需要确认三项：

1. 通知权限已授予。
2. 电池优化允许本应用后台运行。
3. 应用不在系统速冻名单中。

另外建议允许自启动与关联启动，并在最近任务里锁定应用。菜单路径见 [ColorOS 留存引导](docs/adaptation/coloros-留存引导.md)。

## 冷启动与内存峰值

debug 构建的「自检」页在 OPPO Find X9s Pro（ColorOS 17）上实测：

- 冷启动 333 毫秒（进程启动到首次 onResume）
- 内存峰值 PSS 152,674 KB，约 149.1 MiB

## 0.3.0 新增内容

- 周末单独设置：排期设置页新增「日期类型」切换，可在「工作日」（周一至周五）与「周末」（周六、周日）之间切换并分别编辑 1 至 6 段起止时间与每段倍率；打开「周末单独设置」后，周末使用自己的时间段与倍率，未设置任何时间段时周末不工作、首页显示「今日不工作」、当日不计金额；未打开时周末沿用工作日的时间段与倍率。只按周六周日区分，不识别法定节假日。
- 两套折算：当日窗口总时长 W 与排期时薪 H_eff 按当日使用的那一套计算，当日窗口全额仍为日工资 D。跨午夜的段按自然日归属：每个自然日的凌晨与晚间窗口、倍率与时薪都取该自然日所在的那一套，例如周末有自己的跨午夜段时，周六凌晨使用周末那一套的窗口与倍率。
- 时间选择：排期设置页的上下班时间支持点按后滚动选择，5 分钟粒度，预览卡按当前编辑的那一套显示折算结果；设置页新增「排期设置」固定入口。
- 统计页今日行：今日行的条纹比例与右侧金额每秒跟随今日实时金额变化，其余行的数据不每秒重算；今日金额超过其余各日最高值时，今日条纹满格并以最高日样式显示，其他行按新的最高值收窄比例；排期启用当日即使账本还没有当日记录，今日行也会出现。
- 弹性生长：统计页条纹首次进入视野时用弹簧动画从 0 自左向右生长，阻尼比 0.6、刚度 300，峰值约为目标值的 1.0948 倍，在约 227 毫秒处达到峰值后回落一至两次再收敛到满值；右侧金额读同一动画进度，与条纹同步增长到目标值，过冲期间不超过目标值；今日行的满值按今日实时比例计算，仍持续跟随。同日已播放过的行不重播。

## 0.3.0 产物与签名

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
- 全量单测 53 个套件 735 例，0 失败、0 错误、0 跳过，退出码 0；其中独立验收用例 37 例，见 [0.3.0 独立验收报告](docs/verification/v3-独立验收报告.md)。

## 排期模式

0.2.0 新增。首页底栏「首页」文案右侧有一个逆转符号，点它可在实时页与排期页之间切换，当前页写入账本 `homeMode`。

- 排期配置：每日 1 至 6 段，每段起止时间以 5 分钟为粒度，允许跨午夜并在界面标注「次日」，每段倍率取 1.0×、1.5×、2.0×、3.0×。
- 计费口径：日工资 D 的算法不变，时薪的除法分母由每日工时 h 改为当日窗口总时长 W，得排期时薪 H_eff；金额按系统墙钟与当前时刻一次算出，不逐秒累加，复用首页既有的每秒刷新循环。
- 统计页：今日金额每秒跟随跳动，月合计与日均同步变化；排期日记录在跨日、改配置与启动补结算时写入账本，参与统计聚合与 CSV 导出，导出列数与顺序仍为 7.4 的十列。
- 切换锁定：实时会话处于进行中或暂停时不能切到排期页；当前时刻落在生效工作段内时不能切回实时页。锁定判定不修改任何计数数据。
- 今日作废：入口在排期设置页底部并二次确认，确认文案写明「当日已记录的金额将被删除」，只作用于当日，次日零点自动恢复。
- 后台：前台服务类型仍为 specialUse，亮屏 1 秒、熄屏 10 秒两档刷新，通知不提供手动截止按钮。

## 0.2.0 产物与签名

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

## 开发状态

| 里程碑 | 内容 | 状态 |
| --- | --- | --- |
| M0 | 环境与骨架 | 完成 |
| M1 | 计费内核 | 完成 |
| M2 | 计时引擎 | 完成 |
| M3 | 首页与设置页 | 完成 |
| M4 | 后台与通知 | 完成 |
| M5 | 统计与动画 | 完成 |
| M6 | 记录保护 | 完成 |
| M7 | 打包与真机验收 | 完成 |
| M8 | 排期模式与 0.2.0 打包 | 完成 |
| M9 | 周末排期、统计页今日行与弹性动画，0.3.0 打包 | 完成（真机项未验证） |

## 文档

- [项目计划书](docs/项目计划书.md)
- [M1 第 3 章验收报告](docs/verification/m1-第3章验收报告.md)
- [M6 第 6 章验收报告](docs/verification/m6-第6章验收报告.md)
- [M3/M5 第 4/8 章验收报告](docs/verification/m3m5-第4章第8章验收报告.md)
- [排期模式验收报告](docs/verification/schedule-排期模式验收报告.md)
- [排期模式实现计划书](docs/排期模式实现计划书.md)
- [0.3.0 独立验收报告](docs/verification/v3-独立验收报告.md)
- [0.3.0 实现规划与执行交接](docs/0.3.0-实现规划与执行交接.md)
- [ColorOS 留存引导](docs/adaptation/coloros-留存引导.md)
- 设计样稿图片未包含在仓库内；设计文档与渲染脚本已入库，见 `docs/design/`。

## 变更记录

### 0.1.0，2026-12-08

- M0：命令行 SDK、Gradle 9.6.0、AGP 9.5.3、Compose BOM 2026.12.00，空壳 APK 编译通过。
- M1：计费内核、数据模型、37 例单元测试。
- M1 独立验收通过：第 3 章逐条复算，39 例独立用例，全量 76 例测试 0 失败。
- M2：计时引擎、双时钟与漂移判定、DataStore 账本与备份回退、57 例新增单元测试。
- M3：4.6.2 色板与 4.6.4 排版、首页十项、薪资设置页六项、设置页五项、debug 自检页、67 例新增测试。
- M3 预览：`m3-preview` Release 提供 debug APK `realtime-salary-m3-preview.apk`，13,774,622 字节。
- M4：前台服务、通知、电池优化豁免、ColorOS 留存引导；211 例测试。
- M4 预览：`m4-preview` Release 提供 debug APK `realtime-salary-m4-preview.apk`，13,797,298 字节。
- M5：统计聚合、统计页八项、条纹动画 500/25/EaseOutCubic/左锚点、37 例新增测试。
- M6：RecoveryPlanner、HeartbeatKeeper、RecoveryHost、RecordGuard；签入落盘审计、30 秒心跳、启动恢复与损坏回退；34 例新增测试，282 例测试 0 失败。
- M6 独立验收通过：第 6 章代码与 JVM 场景 23 例独立用例，全量 305 例测试 0 失败。
- M3/M5 审查通过：色板、字号、条纹、动画逐项通过；103 个 UI/聚合用例 0 失败。
- M7：R8 与资源裁剪后的签名 release 1,502,696 字节，证书 CN=RealTimeSalary；M7 debug 自检冷启动 333 毫秒，内存峰值 PSS 152,674 KB。

### 0.2.0，2026-12-11

- 新增首页排期模式：每日 1 至 6 段自定义上下班时间、允许跨午夜、四档段倍率，金额由系统墙钟每秒算出，不逐秒累加。
- 新增排期设置页与排期首页，底栏「首页」加逆转符号做双页切换，切换受工作段窗口与实时会话状态约束，锁定期间不修改计数数据。
- 统计页今日金额、月合计与日均每秒跟随排期跳动；日结算在跨日、改配置与启动补结算三处触发，以 `dayKey` 幂等覆盖。
- 今日作废：二次确认后删除当日记录，当日金额清零，次日零点自动恢复。
- 数据：账本 `version` 保持 1，新增字段全部带默认值，旧账本可直接解析。
- 打包：versionCode 2、versionName 0.2.0，签名沿用同一把 `.signing/realtimesalary-release.jks`；release 1,572,188 字节，debug 14,063,453 字节，`apksigner verify` 与 `aapt2 dump badging` 结果见「0.2.0 产物与签名」。
- 排期模式的独立验收记录全量 543 例 0 失败，见 [排期模式验收报告](docs/verification/schedule-排期模式验收报告.md)。

### 0.3.0，2026-12-19

- 排期：工作日（周一至周五）与周末（周六、周日）可分别设一套时间段与每段倍率；周末未单独设置时沿用工作日的一套，打开「周末单独设置」但未设任何时间段时周末不工作、当日不计金额。只按周六周日区分，不识别法定节假日。
- 计费：当日窗口总时长 W 与排期时薪 H_eff 按当日使用的那一套计算，当日窗口全额仍为日工资 D。跨午夜的段按自然日归属，每个自然日的窗口、倍率与时薪都取该自然日所在的那一套（主人 2026-12-19 裁决：周六凌晨用周末套）。
- 排期设置页：新增「日期类型」切换、周末开关与折算预览；上下班时间支持点按后滚动选择，5 分钟粒度；设置页新增「排期设置」固定入口。
- 统计页今日行：今日行条纹比例与右侧金额每秒跟随今日实时金额变化；今日金额超过其余各日最高值时今日行满格并按最高日样式显示，其他行按新的最高值重算比例；排期启用当日即使账本没有当日记录也出现今日行。
- 统计页弹性动画：条纹首次进入视野时用弹簧动画（阻尼比 0.6、刚度 300，错开延迟 25 毫秒）从 0 自左向右生长，过冲后回弹并收敛到满值；右侧金额随同一动画同步增长到目标值，过冲期间不超过目标值；已播放过的行不重播。
- 数据：账本 `version` 保持 1，新增字段带默认值，旧账本可直接解析；修复排期时对工作日与周末两套时间段分别修复并保留。
- 打包：versionCode 3、versionName 0.3.0，签名沿用 `.signing/realtimesalary-release.jks`，证书 SHA-256 与 0.2.0 相同；release 1,594,624 字节，debug 14,102,273 字节，详见「0.3.0 产物与签名」。
- 验证：全量单元测试 53 个套件 735 例 0 失败，其中独立验收 37 例，见 [0.3.0 独立验收报告](docs/verification/v3-独立验收报告.md)；本机无真机，真机项未验证。

## 许可

本项目暂未附开源许可证。
