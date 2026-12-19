# 实时工资 RealTimeSalary

安卓端实时工资应用。开始工作后主界面的金额每秒跳动，切到后台由前台服务在通知栏继续刷新；历史记录按月汇总，以日期倒序的横向条纹展示。

0.2.0 起提供两种计费方式：实时页手动开始与结束计时，排期页按自定义的上下班时间由系统墙钟自动计算。两页共用同一份账本与同一套统计。

## 下载

最新版本 v0.4.0，见 [Releases](https://github.com/seasoul694-del/realtime-salary/releases/tag/v0.4.0)。要求 Android 8.0（API 26）及以上。

- `realtime-salary-0.4.0-release.apk`（正式包，包名 `com.realtimesalary`，1,607,856 字节）
- `realtime-salary-0.4.0-debug.apk`（debug 包，包名 `com.realtimesalary.debug`，14,164,657 字节，可与正式包共存）

在手机上打开 Release 页面下载正式包并允许安装未知来源应用即可；首次启动按引导填写薪资、允许通知权限与电池优化。从 v0.1.0、v0.2.0 或 v0.3.0 升级可直接覆盖安装，versionCode 4，签名证书与此前各版相同。

历史版本：[v0.3.0](https://github.com/seasoul694-del/realtime-salary/releases/tag/v0.3.0)、[v0.2.0](https://github.com/seasoul694-del/realtime-salary/releases/tag/v0.2.0)、[v0.1.0](https://github.com/seasoul694-del/realtime-salary/releases/tag/v0.1.0)。

## 功能

- **实时计时**：开始、暂停、继续、结束，结束前二次确认；支持时薪、日薪、月薪、年薪四种模式与手动倍率 1.0、1.5、2.0、3.0，倍率记住上次选择。每日工时跟随排期设置的工作时段，排期未启用时取账本保存的工时（新装默认 8 小时）；薪资设置入口在设置页「排期设置」上方。
- **后台刷新**：前台服务维持通知栏金额，亮屏每秒刷新，熄屏每 10 秒刷新。
- **排期模式**（0.2.0）：自定义每日 1 至 6 段上下班时间，允许跨午夜，按系统墙钟每秒计算当日已赚，并实时同步到统计页。
- **周末排期**（0.3.0）：工作日（周一至周五）与周末（周六、周日）各可设一套时间段与每段倍率。周末未单独设置时沿用工作日的一套；打开「周末单独设置」但未设任何时间段时周末不工作、不计金额。只按周六周日区分，不识别法定节假日。跨午夜的段按自然日归属，每日的窗口、倍率与时薪都取该日所在的那一套。
- **统计页**：月合计、总工时、出勤天数、日均金额、最高单日；今日行的条纹比例与金额每秒跟随实时金额，超出其余最高日时满格并按最高日样式显示；条纹首次进入视野时以弹簧动画生长，右侧金额同步增长。
- **金额与记录**：金额小数位按时薪自适应，可固定为 2、3、4 位；签入落盘审计、30 秒心跳、启动恢复对话框、账本损坏时回退备份并提示；暂停中被关闭时恢复对话框区分暂停态，可继续计时或结束本次。
- **清除数据**（0.4.0）：设置页可按日期多选清除某天的排期记录与实时会话（含今天），排期设置页不再提供今日作废入口；另有清除全部数据。
- **数据与隐私**：记录只保存在本机，无账号、无云同步、无网络请求。
- **外观**：固定深色紫黑主题，纯黑背景，无浅色模式。

## 构建

需要 JDK 17、Gradle 9.6.0 与 Android SDK 37，平台与构建工具版本见 [app/build.gradle.kts](app/build.gradle.kts)。

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk17'
$env:ANDROID_HOME = 'C:\path\to\android-sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
gradle :app:assembleDebug
```

debug 包名带 `.debug` 后缀，可与 release 共存。release 包需要本机的 `.signing/` 与 `keystore.properties`，这两个文件不在仓库内。0.4.0 的完整构建命令、产物哈希与校验结果见 [产物与签名校验](docs/verification/release-artifacts.md)。

## 技术栈

Kotlin 2.5.0、Jetpack Compose、Material 3；DataStore 与 kotlinx.serialization 保存账本；前台服务类型 specialUse；单模块 `:app`，单 Activity，底部导航三入口。

## 后台留存

ColorOS 等系统可能限制后台运行，需确认通知权限已授予、电池优化允许后台运行、应用不在系统速冻名单中，并建议允许自启动与关联启动。菜单路径见 [ColorOS 留存引导](docs/adaptation/coloros-留存引导.md)。

## 已知边界

- 排期只按周六、周日区分，不识别法定节假日。
- 统计页条纹动画只在首次进入视野时播放，同日已播放过的行不重播。
- 本机无真机，0.4.0 的真机项未验证，已验证范围见 [0.4.0 独立验收报告](docs/verification/v4-独立验收报告.md)。

## 文档

- [项目计划书](docs/项目计划书.md)
- [排期模式实现计划书](docs/排期模式实现计划书.md)
- [0.3.0 实现规划与执行交接](docs/0.3.0-实现规划与执行交接.md)
- [变更记录](CHANGELOG.md)
- [产物与签名校验](docs/verification/release-artifacts.md)
- [0.4.0 独立验收报告](docs/verification/v4-独立验收报告.md)
- [0.3.0 独立验收报告](docs/verification/v3-独立验收报告.md)
- [排期模式验收报告](docs/verification/schedule-排期模式验收报告.md)
- [M1 第 3 章验收报告](docs/verification/m1-第3章验收报告.md)、[M6 第 6 章验收报告](docs/verification/m6-第6章验收报告.md)、[M3/M5 第 4/8 章验收报告](docs/verification/m3m5-第4章第8章验收报告.md)

## 许可

本项目暂未附开源许可证。
