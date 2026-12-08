# 实时工资 RealTimeSalary

安卓端实时工资应用。开始工作后主界面的金额每秒跳动，切到后台由前台服务在通知栏继续刷新；历史记录按月汇总，以日期倒序的横向条纹展示。

当前处于开发阶段。M0 环境与骨架、M1 计费内核、M2 计时引擎、M3 界面已完成，M1 已通过计划书第 3 章的独立验收；M4 后台与通知正在进行，统计与记录保护按里程碑推进。

## 功能

- 四种薪资模式：时薪、日薪、月薪、年薪。月薪与年薪按月计薪天数 21.75 与当月假期天数摊薄。
- 每秒刷新：金额由累计时长一次算出，刷新只改变显示，不逐秒累加。
- 手动倍率：1.0、1.5、2.0、3.0，切换时闭合旧分段并开启新分段。
- 前台服务通知：应用在前台或后台亮屏时每秒更新，熄屏后每 10 秒更新。
- 开始、暂停、继续、结束，结束前二次确认。
- 月度统计：月合计、总工时、出勤天数、日均金额、最高单日；日期倒序，条纹自左向右生长。
- 记录保护：签入即落盘、30 秒心跳、启动时恢复未结束会话。
- 金额小数位按时薪自适应，可固定为 2、3、4 位。
- 固定深色紫黑主题，纯黑背景，无浅色模式。

## 安装

M3 界面预览版（debug）已在 [Releases](https://github.com/seasoul694-del/realtime-salary/releases/tag/m3-preview) 提供，文件名 `realtime-salary-m3-preview.apk`。包名 `com.realtimesalary.debug`，可与正式版共存。预览版包含首页、薪资设置页、设置页与 debug 自检页；不包含前台服务通知、统计页与恢复对话框。

1. 在手机上打开 Release 页面，下载 APK。
2. 允许浏览器或文件管理器安装未知来源应用。
3. 安装后打开，首次进入薪资设置页，填写金额、每日工时与假期天数并保存；回到首页点开始，金额每秒跳动。

M7 完成后会在 Releases 提供签名正式版 `app-release.apk`。正式版要求 Android 8.0（API 26）及以上。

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

debug 构建的包名带 `.debug` 后缀，可与 release 共存。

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

应用使用前台服务（类型 specialUse）维持计时与通知，不依赖后台保活，因此不要求开启自启动与关联启动。ColorOS 等系统需要确认的只有三项：

1. 通知权限是否已授予。未授予时通知栏不显示金额，前台服务仍会运行，回到应用后按当前时刻重新计算。
2. 电池优化是否允许本应用后台运行。未豁免时启动应用会弹一次说明对话框，确认后跳转系统豁免页；用户拒绝后不再重复弹出，设置页「后台通知」行保留「去设置电池优化」入口。
3. 应用是否被加入系统的应用速冻名单。被加入后从最近任务划掉应用可能被冻结，记录本身不受影响。

三项的具体菜单路径不凭记忆撰写，以 ColorOS 17 实机截图为准，待主人截图后补全，见 [ColorOS 留存引导](docs/adaptation/coloros-留存引导.md)。

## 冷启动与内存峰值

没有 adb 环境时，使用 debug 构建的「自检」页采集：

1. 安装 `app-debug.apk`，包名 `com.realtimesalary.debug`。
2. 打开设置页的「自检」入口。
3. 页面显示冷启动耗时与内存峰值，可导出 CSV。

debug 数值作为上界，release 数值未实测。

## 开发状态

| 里程碑 | 内容 | 状态 |
| --- | --- | --- |
| M0 | 环境与骨架 | 完成 |
| M1 | 计费内核 | 完成，独立验收通过 |
| M2 | 计时引擎 | 完成 |
| M3 | 首页与设置页 | 完成 |
| M4 | 后台与通知 | 进行中 |
| M5 | 统计与动画 | 待开始 |
| M6 | 记录保护 | 待开始 |
| M7 | 打包与真机验收 | 待开始 |

## 文档

- [项目计划书](docs/项目计划书.md)
- [M1 第 3 章验收报告](docs/verification/m1-第3章验收报告.md)
- 设计样稿与渲染脚本未包含在仓库内。

## 变更记录

### 0.1.0，2026-12-08

- M0：命令行 SDK、Gradle 9.6.0、AGP 9.5.3、Compose BOM 2026.12.00，空壳 APK 编译通过。
- M1：计费内核、数据模型、37 例单元测试。
- M1 独立验收通过：第 3 章逐条复算，39 例独立用例，全量 76 例测试 0 失败；报告见 `docs/verification/m1-第3章验收报告.md`。
- M2：计时引擎、双时钟与漂移判定、DataStore 账本与备份回退、57 例新增单元测试。
- M3：4.6.2 色板与 4.6.4 排版、首页十项、薪资设置页六项、设置页五项、debug 自检页、67 例新增测试；release 未签名包 9,702,635 字节。
- M3 预览：`m3-preview` Release 提供 debug APK `realtime-salary-m3-preview.apk`，13,774,622 字节，包名 `com.realtimesalary.debug`。

## 许可

本项目暂未附开源许可证。
