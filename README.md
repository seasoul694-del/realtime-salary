# 实时工资 RealTimeSalary

安卓端实时工资应用。开始工作后主界面的金额每秒跳动，切到后台由前台服务在通知栏继续刷新；历史记录按月汇总，以日期倒序的横向条纹展示。

当前 M0 至 M6 已完成；M1 与 M6 通过独立验收，M3/M5 通过界面与统计审查。M7 打包完成，正式版 v0.1.0 已发布，真机验收按清单执行中。

## 功能

- 四种薪资模式：时薪、日薪、月薪、年薪。月薪与年薪按月计薪天数 21.75 与当月假期天数摊薄。
- 每秒刷新：金额由累计时长一次算出，刷新只改变显示，不逐秒累加。
- 手动倍率：1.0、1.5、2.0、3.0，切换时闭合旧分段并开启新分段。
- 前台服务通知：应用在前台或后台亮屏时每秒更新，熄屏后每 10 秒更新。
- 开始、暂停、继续、结束，结束前二次确认。
- 月度统计：月合计、总工时、出勤天数、日均金额、最高单日；日期倒序，条纹自左向右生长。
- 记录保护：签入落盘审计、30 秒心跳、启动恢复对话框、账本损坏时回退备份并提示。
- 金额小数位按时薪自适应，可固定为 2、3、4 位。
- 固定深色紫黑主题，纯黑背景，无浅色模式。

## 安装

正式版 v0.1.0 已在 [Releases](https://github.com/seasoul694-del/realtime-salary/releases/tag/v0.1.0) 提供：

- 正式包 `realtime-salary-0.1.0-release.apk`，包名 `com.realtimesalary`，1,502,696 字节，Android 8.0（API 26）及以上。
- debug 包 `realtime-salary-0.1.0-debug.apk`，包名 `com.realtimesalary.debug`，用于自检采集冷启动与内存峰值，可与正式包共存。

1. 在手机上打开 Release 页面，下载正式包。
2. 允许浏览器或文件管理器安装未知来源应用。
3. 安装后打开，首次进入薪资设置页，填写金额、每日工时与假期天数并保存；回到首页点开始。
4. 首次启动会弹电池优化对话框，建议允许；第一次点开始时允许通知权限。

正式包签名证书 SHA-256：`d7feb23ec88d8aeddc9efa8a334a803bfab6b3b873315269e42cc2141bf44339`。真机验收步骤见 [真机验收清单](docs/verification/真机验收清单.md)。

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

另外建议允许自启动与关联启动，并在最近任务里锁定应用。菜单路径见 [ColorOS 留存引导](docs/adaptation/coloros-留存引导.md)，以 ColorOS 17 实机截图为准。

## 冷启动与内存峰值

没有 adb 环境时，使用 debug 构建的「自检」页采集。2026-12-08 在 OPPO Find X9s Pro（ColorOS 17）上用 M4 预览 debug 包实测：

- 冷启动 332 毫秒（进程启动到首次 onResume）
- 内存峰值 PSS 143,868 KB（历史最大；本次运行 119,716 KB）
- 构建类型 debug，数值作为上界；release 数值未实测

M7 的 debug 包需要重新采集一次，步骤见清单 J 节；回传 CSV 后更新上界。详细记录见 [M7 指标记录](docs/verification/m7-指标记录.md)。

## 开发状态

| 里程碑 | 内容 | 状态 |
| --- | --- | --- |
| M0 | 环境与骨架 | 完成 |
| M1 | 计费内核 | 完成，独立验收通过 |
| M2 | 计时引擎 | 完成 |
| M3 | 首页与设置页 | 完成，界面审查通过 |
| M4 | 后台与通知 | 完成 |
| M5 | 统计与动画 | 完成，界面审查通过 |
| M6 | 记录保护 | 完成，独立验收通过 |
| M7 | 打包与真机验收 | 打包完成，真机验收进行中 |

## 文档

- [项目计划书](docs/项目计划书.md)
- [M1 第 3 章验收报告](docs/verification/m1-第3章验收报告.md)
- [M6 第 6 章验收报告](docs/verification/m6-第6章验收报告.md)
- [M3/M5 第 4/8 章验收报告](docs/verification/m3m5-第4章第8章验收报告.md)
- [M7 指标记录](docs/verification/m7-指标记录.md)
- [真机验收清单](docs/verification/真机验收清单.md)
- [ColorOS 留存引导](docs/adaptation/coloros-留存引导.md)
- 设计样稿与渲染脚本未包含在仓库内。

## 变更记录

### 0.1.0，2026-12-08

- M0：命令行 SDK、Gradle 9.6.0、AGP 9.5.3、Compose BOM 2026.12.00，空壳 APK 编译通过。
- M1：计费内核、数据模型、37 例单元测试。
- M1 独立验收通过：第 3 章逐条复算，39 例独立用例，全量 76 例测试 0 失败；报告见 `docs/verification/m1-第3章验收报告.md`。
- M2：计时引擎、双时钟与漂移判定、DataStore 账本与备份回退、57 例新增单元测试。
- M3：4.6.2 色板与 4.6.4 排版、首页十项、薪资设置页六项、设置页五项、debug 自检页、67 例新增测试。
- M3 预览：`m3-preview` Release 提供 debug APK `realtime-salary-m3-preview.apk`，13,774,622 字节。
- M4：前台服务、通知、电池优化豁免、ColorOS 留存引导；211 例测试。
- M4 预览：`m4-preview` Release 提供 debug APK `realtime-salary-m4-preview.apk`，13,797,298 字节。
- M5：统计聚合、统计页八项、条纹动画 500/25/EaseOutCubic/左锚点、37 例新增测试。
- 2026-12-08 首份真机 debug 指标：冷启动 332 毫秒，内存峰值 143,868 KB。
- M6：RecoveryPlanner、HeartbeatKeeper、RecoveryHost、RecordGuard；签入落盘审计、30 秒心跳、启动恢复与损坏回退；34 例新增测试，282 例测试 0 失败。
- M6 独立验收通过：第 6 章代码与 JVM 场景 23 例独立用例，全量 305 例测试 0 失败；6.3 的七个设备运行时场景留 M7 真机补判。
- M3/M5 审查通过：色板、字号、条纹、动画逐项通过；F-1 最高单日配色已修正为文字色，蒂芙尼绿只保留三处；103 个 UI/聚合用例 0 失败。
- M7：R8 与资源裁剪后的签名 release 1,502,696 字节，证书 CN=RealTimeSalary；67 项真机验收清单与指标记录 v2.0；正式包尚未在真机启动，8 小时留存与冷启动/内存重采待主人执行。

## 许可

本项目暂未附开源许可证。
