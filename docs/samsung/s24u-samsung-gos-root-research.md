# 三星 S24U（SM-S9280）GOS、临时 root 与调度改动调研

- 日期：2026-12-22
- 前置：[s24u-sgzzlb-lag-diagnosis.md](./s24u-sgzzlb-lag-diagnosis.md)（设备、帧间隔、CPU/GPU 实测都以那篇为准）
- 方法：公开页面、Samsung Open Source Release Center、GitHub 源码（含 commit/issue 文档）、APKMirror 上同版本 GOS APK 的静态检查。
- 后续：GOS 4.4.00.30 已用 jadx 完整反编译，源码级发现（`Labs` 开关、e3q 频点表、SPA 测试接口、DSS 全称等）见 [s24u-gos-apk-decompile.md](./s24u-gos-apk-decompile.md)。
- 对照机：后续连上的是一台备用 **S21U（SM-G9980，GOS 4.0.00.39）**，不是 S24U，只做了只读检查；还验证了 `dumpsys gamemanager` 可以在**不 root** 的情况下带出 Base64 编码的 GOS DB。详见 [s21u-gos-observation.md](./s21u-gos-observation.md)。
- S24U 后续也连上了（build `S9280ZHS6EZJ1`）：确认手机里的 GOS APK 与反编译包代码/资源逐条相同，但 jadx 导出的 Gradle 工程不能直接编译；apktool 回编 + 本地签名成功，安装被 Samsung 签名校验拒绝（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`），设备未变。详见 [s24u-gos-rebuild-verification.md](./s24u-gos-rebuild-verification.md)；S24U 的 `dumpsys gamemanager` 也成功导出了 GOS DB。
- 边界：初版调研未连接手机；S21U 只读检查未改设备设置、未停启包。文中“已实测”的 S24U 数据仍以 [s24u-sgzzlb-lag-diagnosis.md](./s24u-sgzzlb-lag-diagnosis.md) 和项目方公开记录为准，不是这份调研独立复测。

---

## 0. 结论摘要

1. **GOS（Game Optimizing Service）没有开源。** 三星 OSS 能搜到 `SM-S9280` 的 Android 17 内核和设备树源码包，但搜 `GameOptimizingService` / `Game Booster` / `GOS` 都是 0 条。GOS、Game Tools、Game Launcher、Good Lock / Game Booster+ 都是闭源。
2. **GOS 的闭源层直接管 CPU/GPU 最大频率。** 同版本 GOS APK（4.4.00.30）里的原生库 `libipm.so` 明确引用了 `/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit`、`/sys/power/cpufreq_max_limit`，以及 GPU 频率和温度节点；APK 里还有 `acquireDVFSLock`、`acquireSiopMaxlock` 一类事务。**日志里 cpu7 的 cap 在 3.40 / 2.80 / 2.30 / 1.82 GHz 间跳，和 GOS/IPM 直接调频的行为对得上。**
3. **S24U 的内核不是主线 EAS/schedutil。** 社区整理的 e3q 内核配置是 Qualcomm **WALT**（`CONFIG_SCHED_WALT=m`）+ uclamp + Samsung 的 `cpufreq_limit`（CFLM）。所以网上那种 `schedutil`、`scx_lavd`、`sched_ext` 教程基本不对口。
4. **最低成本的下一步不是 root。** 先按同一套 90 秒采样，测两个可逆开关：Game Booster 的 **Labs → Alternate game performance management**，以及用 ADB/Shizuku 只停用 `com.samsung.android.game.gos`。第二步可能被系统重新启用，必须看 `enabled=` 状态，不能只看命令退出码。
5. **临时 root 确实有公开可行路径，但对构建号极敏感。** 对 SM-S9280，截至 2026-12-22，RootMyS24 的已验证表里有 DZF2/DZH3/DZG1/DZJ3/EZIF/EZJ1 等构建（见 §3）；DZK2 只有未实测条目；SM-S9280 的 EZK1 没有已实测条目。先读 `ro.build.display.id`、`uname -r`、`/proc/version` 再选路径。
6. **99491 的 DZK2 移植现在不能当现成方案。** 仓库 README 明确说“只有源码、不含编译好的二进制”；同仓库的实测记录还写着首次真实提权触发 watchdog 复位，未给出成功报告。
7. **拿到临时 root 之后，值得先试的是 CFLM 上限、WALT `sched_boost`、`GLThread` 亲和性。** 不要改 governor 到 performance 就完事；GPU 不是瓶颈，不要先动 GPU。
8. **开源 OS / 第三方内核这条线目前不能解决问题。** One UI 8 起三星移除了 bootloader 解锁入口；现有 BORE 内核只支持 SM-S928B / EZK1，S24U 主线 Linux 仍是 SM-S928B 的 alpha 版本（没有基带、相机、扬声器等）。LineageOS 没有官方 e3q 支持。

---

## 1. GOS：哪些东西开源，哪些不开源

### 1.1 三星 OSS 里有什么

在 [Samsung Open Source Release Center 搜 SM-S9280](https://opensource.samsung.com/uploadSearch?searchValue=SM-S9280)（检索日期 2026-12-22）能看到 Android 17 的条目，例如：

- `SM-S928B_17_Opensource.zip`
- `SM-S9280_CHN_17_Opensource_dts.zip`
- `SM-S928B_17_Opensource_S928BXXS6EZJ1_S9280ZHS6EZJ1_...zip`
- `..._S9280ZHU6EZJD_...zip`
- `..._S9280ZHS6EZK1_...zip`

这些是内核、驱动、设备树一类 GPL 源码包。用 `GameOptimizingService`、`Game Booster`、`GOS` 搜 [三星 OSS](https://opensource.samsung.com/uploadSearch?searchValue=GameOptimizingService) 都是 **0 条**。所以：

- 可以看：内核调度器、`cpufreq_limit`、DVFS 接口、Samsung 的 kernel driver。
- 不能看：GOS 的策略决策、IPM 模型、`all_games.json` 之类的策略数据、Game Booster UI。
- 第三方 GitHub 上的 “GOS” 项目基本是禁用脚本、Magisk 模块、恢复模块或 SEO 工具，**没有官方源码镜像**。

### 1.2 公开介绍能确认它在干什么

[APKMirror 的 GOS 4.4.00.30 页面](https://www.apkmirror.com/apk/samsung-electronics-co-ltd/game-optimizing-service/)上的官方描述写得很直接：

- 游戏发热时调整系统性能；
- 游戏卡住时通过改分辨率优化；
- **调整当前 CPU/GPU 最大时钟**；
- 根据分辨率、FPS、CPU/GPU 时钟、温度等指标决定该游戏的优化值。

本机 GOS 版本在诊断文档里正是 4.4.00.30。为确认它到底碰什么，我下载了同版本 APK 做只读静态检查（来源 APKMirror，sha256 `9ea4a8f371293d9e10f569745b9e6a86f25c1b70bce5e663d363a8ab62373073`，6.3 MB）：

- `classes.dex` 里有 `com.samsung.android.game.gos.feature.ipm`、`feature.siopmode`、`feature.dss`、`feature.gfi_preferences`，以及 `ipm_mode`、`ipm_flags`、`ipm_target_power`、`ipm_target_temp`、`ipm_target_lrpst`、`siop_mode`、`available_dss` 等键名。
- `lib/arm64-v8a/libipm.so` 中有这些路径/符号（字符串）：
  - `/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit`
  - `/sys/devices/system/cpu/cpufreq_limit/cpufreq_min_limit`
  - `/sys/devices/system/cpu/cpufreq_limit/cpufreq_table`
  - `/sys/power/cpufreq_max_limit`
  - `.../cpu{}/cpufreq/scaling_governor`、`scaling_max_freq`、`stats/time_in_state`
  - GPU 的 `gpu_max_clock`、`gpu_load` 等
  - `CPU_CLOCK`、`GPU_CLOCK`、`THERMAL_MODEL`、`AllowedFrequencySettings`、`FrequencyTableSettings`
  - `TRANSACTION_acquireDVFSLock`、`TRANSACTION_acquireSiopMaxlock`
  - `frame_time_encoder.cpp`、`thermal_limiter.cpp`、`layer_metrics_connection.cpp`
- 它还引用 `SurfaceFlinger` 和帧时间相关代码。也就是说 **IPM 不只是按温度“一刀切”，它会读帧时间、温度、CPU/GPU 当前频率，再做升/降频决策**。

这不是源码级审计；后续已用 jadx 对同版本 APK 做 Java 反编译，`Labs` 开关、e3q 专用调频表和 `setControllerMax(CPU_MAX/GPU_MAX)` 路径都已读通，详见 [s24u-gos-apk-decompile.md](./s24u-gos-apk-decompile.md)。足以说明：**GOS 的 cap 是通过 CFLM/DVFS 这类系统接口下的，不只是改一个通用 governor。** 你想“把调度器改成 performance”或“写一次 `scaling_max_freq`”，很可能被 IPM 下一次决策覆盖。

### 1.3 那个 10,000 条清单是什么

2022 年 GOS 争议时流出的 10,000 条 App 列表被三星解释为“判断新装 App 是不是游戏的快速索引”，不是“限频名单”（[Android Authority 的 Samsung FAQ 报道](https://www.androidauthority.com/samsung-gos-faq-3130847/)）。

这次从 4.4.00.30 APK 的 `assets/databases/categoryInfo.db` 里查到：

- 总行数 **10,000**；`game` 3,281、`non-game` 6,525、`unknown` 185、`managed_app` 5、空值 4。
- 查不到本次的 `com.aligames.sgzzlb` 和 `com.aligames.sgzzlb.aligames`。
- 这能解释为什么你在手动归类前，`SemGameManager.isGamePackage()` 返回 false：**它不在随 APK 带的名单里，需要你手动标成 Game。**

2022 年事件本身：三星被指出对游戏限频、却不对跑分软件限频；后续通过更新在 Game Booster 里加了可关闭/替代 GOS 的选项（[Wikipedia: Samsung Galaxy S22](https://en.wikipedia.org/wiki/Samsung_Galaxy_S22)、[SamMobile](https://www.sammobile.com/news/gos-controversy-ends-samsung-ordered-to-pay-galaxy-s22-users/)）。该事件不直接告诉你怎么在 S24U/One UI 9 上关闭 GOS，但说明它的确会压低 CPU/GPU 上限。

### 1.4 公开“关 GOS”和“替代性能管理”不是一回事

- **Game Booster → Labs → Alternate game performance management**：这是三星在 2022 年更新里加入的“替代游戏性能管理”，会放宽温度/调频策略，**不是把 GOS 完全关掉**，温度继续升还是会降频。入口在 Game Booster 的设置 → Labs，不同 One UI 版本菜单名可能变（[SamMobile 操作说明](https://www.sammobile.com/news/want-the-best-game-performance-on-your-galaxy-heres-how-to-do-it/)、[SamMobile 的 Game Booster 设置介绍](https://www.sammobile.com/news/samsung-game-launcher-get-control-over-mobile-games/)）。
- 2024 年 S24 系列上曾出现“GOS 开/关对《原神》帧率无差别，只是关掉后更耗电”的 bug，三星后来用 Game Booster 更新修了（[SamMobile](https://www.sammobile.com/news/samsung-game-optimization-service-galaxy-s24-issue/)、[修复更新](https://www.sammobile.com/news/game-booster-update-fixes-genshin-impact-galaxy-s24-performance-issues/)）。所以你在 S24 上若开了 Labs 却没有收益，不一定是你不会设，也可能是这种路径的老问题。
- One UI 7 之后的 **Game Booster+**（Good Lock）有按键重映射、GPU 开关、Vulkan “Pre Transfer”、纹理过滤、手动把 App 标为游戏等；它不是开源调度的替代品（[SamMobile](https://www.sammobile.com/news/game-booster-plus-widely-available-one-ui-7-galaxy-store/)）。你现在已经完成“手动把三国志标为游戏”，这个已经做了。
- One UI 7 曾有开发者选项里关热节流的爆料，但当时没有正式确认，而且那只是系统热策略，不是 GOS（[SamMobile](https://www.sammobile.com/news/one-ui-7-0-completely-disable-thermal-throttling-option/)）。建议不要在 Android 17 上乱找这个当主线。

### 1.5 用 ADB 直接停 GOS（可逆，先试这个）

社区绕过 GUI 的方法是停用包；[`NyMaminiaina/galaxy-bypass-android`](https://github.com/NyMaminiaina/galaxy-bypass-android) 和 [`MNDL-27/galaxy-bypass-utility`](https://github.com/MNDL-27/galaxy-bypass-utility) 都这么做（前者用 Shizuku，执行 shell 的 `pm` 命令；后者还顺带停 Game Tools/Game Launcher，并改 `pass_through`）。**先只停 GOS 一个变量，不要同时停 Game Launcher/Game Tools 或开 Power Bypass**，否则无法判断是谁起效。

```bash
# 只停 GOS（不 root，ADB 或 Shizuku 的 shell uid 即可）
adb shell pm disable-user --user 0 com.samsung.android.game.gos

# 看是否真的变成了 disabled；建议过一两分钟、做完测量、重启后再看一次
adb shell dumpsys package com.samsung.android.game.gos | grep -E 'versionName|enabled='

# 恢复
adb shell pm enable com.samsung.android.game.gos
```

注意：

- 老模块 [`Nemris/gosdeleter`](https://github.com/Nemris/gosdeleter)（2022）的 README 说，GOS 被冻结或 `pm uninstall --user 0` 后，**系统会把它重新启用**，所以它用 Magisk 直接把 `/system/priv-app/GameOptimizingService` 盖掉。这个说法是老版本经验，**尚未在 S24U Android 17 上验证**；但足以说明“执行了命令”不等于“GOS 真的停了”。测的时候要看 `enabled=` 和 logcat/dumpsys 是否还在跑。别直接用 `pm uninstall`，用 `disable-user` 更好回滚。
- 停 GOS 后 Game Booster / Game Tools 的部分功能可能失灵或不显示，这是预期的；测完 `pm enable` 回来即可。
- GitHub 这两个 bypass 工具本身也有质量提醒：`MNDL-27` 仓库带一个 `AUDIT.md`，承认命令退出码未检查、`pass_through` 权限依赖 ROM、`pm disable-user` 可能静默失败；`galaxy-bypass-android` 的 README 写“Shizuku 路径还在真机验证”。**不要把它们的“最大性能”宣传语当实测结论。**

### 1.6 还有一个低成本线索：Enhanced processing / 处理速度

诊断文档记录 `sem_enhanced_cpu_responsiveness=0`。Oversecured 公开的一份 Samsung 漏洞报告 [Samsung_Vulnerabilities / 094. Device care — Changing CPU and enhanced processing values](https://github.com/oversecured/Samsung_Vulnerabilities) 里提到 Device care 的 `ProcessingSpeedDcTileBridge`、`enhanced_processing` 和 `sem_enhanced_cpu_responsiveness` 这两个全局设置：一条 `mode=2` 的 `com.samsung.android.sm.ACTION_ENHANCED_PROCESSING_TILE` 广播最终把 `enhanced_processing` 写为 1，报告正文还提到把 `sem_enhanced_cpu_responsiveness` 设为 1；报告里并没有给出这两个值的正式语义说明。

**线索是**：0 可能只是“增强处理”关闭时的值，设为 1 可能让 CPU 在短时间内保持更高频。但：

- 这是 2022 年 Device care 的研究，**不代表 One UI 9/Android 17 还有同一个开关或同样语义**；
- 不要用广播乱写。先在 设置/设备维护/性能配置 或快捷设置里找 “Enhanced processing / 处理速度”的 UI 开关；
- 如果找不到，也别用 `settings put` 硬写（shell 通常没有 `WRITE_SECURE_SETTINGS`，而且无法确定值域）。

**这条只作为“顺手查一下”，不要排在 Labs 和停 GOS 前面。**

---

## 2. 动 scheduler 前：先锁定具体固件和内核

诊断文档只写了 `SM-S9280 / Android 17`，**没有写 build 号、内核串和构建日期**。临时 root 的每个目标都是按具体内核镜像定标的，差一个构建串/日期就可能无效，甚至重启。先只读拿到：

```bash
adb shell 'getprop ro.product.model'
adb shell 'getprop ro.build.display.id'          # 例如 S9280ZCS6DZK2 / S9280ZHS6EZJ1
adb shell 'getprop ro.build.version.release'      # 17
adb shell 'getprop ro.build.version.oneui'
adb shell 'getprop ro.product.csc_country'        # 或 ro.csc.country_code
adb shell 'uname -r'                              # 6.1.162-...-abS9280Z...
adb shell 'cat /proc/version'                     # 构建日期也重要（RootMyS24 有按日期拦截）
adb shell 'getprop ro.boot.warranty_bit; getprop ro.boot.flash.locked; getprop ro.boot.vbmeta.device_state'
adb shell 'getprop ro.boot.bootloader; getprop ro.build.version.incremental'
```

关键点：

- **不能只看 “Android 17”**。同一个大版本有多个不同内核镜像，RootMyS24 明确记录过：同样是 `6.1.162` + 构建号 `34343818`，EZIF（9 月）、EZJ1（10 月）、EZK1（11 月）地址不同，旧 target 打错会 4 秒重启。
- `ro.boot.flash.locked`：如果仍是 `1`，说明 bootloader 锁着；后面自定义内核/ROM 都不适用。若 `0`（已解锁），说明这机器在锁之前就解过，另说。
- `ro.boot.warranty_bit`：这是 fuse 的只读状态，不是万用保险；在没写 boot 的情况下项目方声称保持 0。
- 把设备当前的“处理速度 / Enhanced processing”设置也记下：`settings get global sem_enhanced_cpu_responsiveness`、`settings get global enhanced_processing`。

其它只读探测（方便之后判断是不是 CFLM/WALT 在管）：

```bash
# 当前 governor / 频率 / 在线核（这一步不需要 root）
adb shell 'cat /sys/devices/system/cpu/cpu7/cpufreq/scaling_governor'
adb shell 'cat /sys/devices/system/cpu/cpu7/cpufreq/scaling_available_governors'
adb shell 'cat /sys/devices/system/cpu/cpu7/cpufreq/scaling_max_freq'
adb shell 'cat /sys/devices/system/cpu/cpu7/cpufreq/cpuinfo_max_freq'
adb shell 'cat /sys/devices/system/cpu/cpufreq/policy*/scaling_available_governors 2>/dev/null'

# 找 Samsung CFLM 节点、WALT 全局 boost（部分需要 root 读）
adb shell 'find /sys/devices/system/cpu -maxdepth 2 \( -name cpufreq_max_limit -o -name limit_stat -o -name over_limit \) 2>/dev/null'
adb shell 'cat /sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit 2>/dev/null'
adb shell 'cat /proc/sys/kernel/sched_boost 2>/dev/null'

# GOS 是否仍在跑、GOS 包是否启用
adb shell 'dumpsys package com.samsung.android.game.gos | grep -E "versionName|enabled="'
adb shell 'pidof com.samsung.android.game.gos'
```

---

## 3. 临时 root：SM-S9280 到 2026-12-22 的实际可用情况

### 3.1 三个漏洞、三套项目

| 漏洞 | 位置 | 大致适用 | 公开实现 | 对 SM-S9280 的判断 |
|---|---|---|---|---|
| [CVE-2026-43499](https://nvd.nist.gov/vuln/detail/CVE-2026-43499)（GhostLock） | `rtmutex` / futex waiter UAF，NVD 描述是 `remove_waiter()` 用 `current` 代替 `waiter::task` | 6.1.145 及更早的旧构建为主；6.1.162 已修（按 RootMyS24 的记录） | RootMyS24 的旧引擎；RootMyGalaxy 系列 | DZE2–DZH3、DZG1 等旧构建有实测；当前 One UI 9 的 EZ* 不应再用 |
| [CVE-2026-98260](https://nvd.nist.gov/vuln/detail/CVE-2026-98260) | `exec` / POSIX CPU timers UAF：`de_thread()` 与失败路径的 timer 清理 | One UI 9 / 6.1.162；DZJ3 等构建也仍可触发 | [RootMyS24](https://github.com/NanoTurtle1145/root-my-s24) 的默认新引擎；[SamTimer](https://github.com/RiosWesley/SamTimer) | EZIF / EZJ1 有 SM-S9280 实测；DZJ3 有实测；DZK2 有 target 但标 untested |
| [CVE-2026-99491](https://nvd.nist.gov/vuln/detail/CVE-2026-99491) | Wacom HID `touch_input` sibling UAF | [mense/S24U-99491-RootTimer](https://github.com/mense/S24U-99491-RootTimer) 只移植到 SM-S9280 / DZK2 | 只有源码，**不含成品二进制**；仓库文档记录过首次真实提权触发 watchdog 复位 | 现在不要当现成工具用；除非有人拿到成功实测并发布 |

> CVE 描述来自 NVD API；内核树里 `drivers/cpufreq/cpufreq_limit.c`、`kernel/sched/walt/*` 等是公开的，但 exploit 和适配 target 是另一回事。

### 3.2 RootMyS24 的已实测 / 未实测（截至 2026-12-19 的 main）

[RootMyS24 README](https://github.com/NanoTurtle1145/root-my-s24) 的「已实测成功」表包含 SM-S9280 的这些构建（以仓库表格为准，地区版本别混）：

- 这张表列的是 SM-S9280 可对应到的已实测构建；具体地区/构建串以仓库表格和 App 内显示为准：DZE2、DZF2、DZH3、DZG1、DZJ3、EZIF、EZJ1。README 对 EZIF 的地区写法本身略混（写成了“港版/国行 EZIF”），真正要匹配的是**完整构建串**。

未完成/要小心的：

- **DZK2**：`app/series_entries.json` 只把它放在 `all` / `exp`，support matrix 标在「未实测」；有 `S9280ZCS6DZK2` 的 98260 `libtimer` target，但作者没有实测通过。若你的 build 是 DZK2，**不要直接当已支持设备用**。
- **SM-S9280 的 EZK1**：三星 OSS 有 `S9280ZHS6EZK1` 包，但 RootMyS24 README 的 EZK1 条目只列 `S928B/W/U1/U`，且都标 `untested`（`tested = false`）；没有看到 SM-S9280 EZK1 实测。不要套 SM-S928B 的 target。
- **SM-S9280 的 EZJB/EZJD**：README 说和 EZIF/EZJ1 同内核构建号，按构建号可覆盖；但正式表格没逐个列。以你 App 内显示的可选目标为准。
- **SM-S9280 的 `EZJ1`** 是 README 里有真机报告的；**`EZIF`（S9280ZHU6EZIF）** 也有实测。两者都要 98260 引擎 + KernelSU 3.2.5，不要用 3.3.0 驱动。

> RootMyS24 的 README 里版本号/部分文字有滞后，而代码和 release 更新很快。**按当天 App 里的兼容性提示和 release 说明走**，别只照这篇文档的表格抄。

### 3.3 哪个工具

- **首选参考：[RootMyS24](https://github.com/NanoTurtle1145/root-my-s24)**。它是针对 S24 系列（含 SM-S9280 多版本）维护最细的一个，有双引擎、逐构建 target、在线/本地日志、明确标记 tested。不要装来历不明的二次打包 APK。
- [SamTimer](https://github.com/RiosWesley/SamTimer) 是 98260 的另一个开源实现，当前 README 主要验证 SM-S928B / EZIF，并说 XDA 用户报告 EZJ1 可用；SM-S9280 以 RootMyS24 的表为准。
- [Root My Galaxy](https://github.com/BuSung-dev/Root-My-Galaxy)（以及 fork 的 [Root-My-Galaxy-Next](https://github.com/rushiranpise/Root-My-Galaxy-Next)）是更大的 Samsung 通用家族；[Root My Galaxy Ultra](https://github.com/xorpix/Root-My-Galaxy-Ultra) 主要写 S26 Ultra。它们可作为备选，但**先确认它们当日是否有你的 SM-S9280 build**。
- [Dtumss/Root-My-Galaxy-Ultra](https://github.com/Dtumss/Root-My-Galaxy-Ultra) 的 S24 分支只验证 **SM-S928W / S928WVLU6EZK1**（不是 SM-S9280）；[0tax00/ghostwire](https://github.com/0tax00/ghostwire) 的 root 也只移植到 **SM-S928B / DZE1**。只能说明路径可行，不能说明适配你的机。
- [BakaSU-S9280](https://github.com/NanoTurtle1145/BakaSU-S9280) 只对 **SM-S9280 / DZH3 / 6.1.145** 实验验证，换构建不适用。
- `mense` 的 99491 仓库见上，当前不建议。

### 3.4 风险、限制和别踩的坑

按 RootMyS24 README 和仓库里的失败记录：

- 内核 UAF exploit 是**概率性**的；失败/不确定时必须完整重启再试。不要“失败后马上再跑”。
- 98260 引擎有「一次开机只跑一次」的硬规则；README 说失败/软重启后继续跑会造成脏状态、可能 panic。
- 拿到 root 后**只在当前开机有效**，每次重启要重跑；不要为了持久化去点 KernelSU 管理器里的「安装 / 刷入」。
- **驱动和管理器版本要匹配**：98260 默认用 3.2.5（32525）；README 明确说 3.3.0 在 6.1.162 上会让 system_server 崩溃循环。别装错。
- 项目方称不写 boot、KNOX e-fuse 不变（`ro.boot.warranty_bit` 仍 0、Verified Boot green）。这是项目方说法，不等于“零风险”：kernel panic、硬重启、数据损坏是 README 自己写的风险。
- 跑 exploit 期间建议熄屏、低负载、别切后台；完成实验就重启回到干净状态，**不要长期挂着 root 或一堆模块**。
- root 会破坏银行/Play Integrity，Google Messages 的 RCS 可能在 root/解锁环境中不可用（[SamMobile 2024](https://www.sammobile.com/news/google-messages-rcs-not-work-galaxy-phones/)）；这是临时 root，重启后理论上恢复。
- 如需模块，仅在清楚后果时加（Zygisk Next、LSPosed、KnoxPatch 等是 RootMyS24 社区提到的配套，不是本调研推荐你一开始就装）。

---

## 4. 有 root 之后，真正能动的调度相关旋钮

### 4.1 内核里是什么

我读了社区整理树 [`samsung-sm8650/android_kernel_samsung_sm8650`](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650)（commit `809f7ed`，**它是 CLO/Lineage 系的整理镜像，不是官方原封不动的源代码包**；结论请再对照官方 OSS zip）：

- [`arch/arm64/configs/oem/e3q_defconfig`](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650/blob/809f7edaad95be2f60ce09f577fe5104d8940214/arch/arm64/configs/oem/e3q_defconfig#L1067) 第 1067 行是 `CONFIG_SCHED_WALT=m`，第 1234 行是 `CONFIG_SCHED_POWER_OPTIMIZE=y`；前面的行里还有 `CONFIG_UCLAMP_TASK=y`（23）、`CONFIG_UCLAMP_TASK_GROUP=y`（29）、`CONFIG_ENERGY_MODEL=y`（77）、`CONFIG_PREEMPT=y`（9）。**没有看到 `CONFIG_SCHED_CLASS_EXT`（sched_ext）。**
- [`kernel/sched/walt/cpufreq_walt.c`](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650/blob/809f7edaad95be2f60ce09f577fe5104d8940214/kernel/sched/walt/cpufreq_walt.c#L1361) 注册的 governor 名是 **`walt`**，不是 `schedutil`。
- [`drivers/cpufreq/cpufreq_limit.c`](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650/blob/809f7edaad95be2f60ce09f577fe5104d8940214/drivers/cpufreq/cpufreq_limit.c#L1486) 在 `/sys/devices/system/cpu/cpufreq_limit/` 下建了 `cpufreq_max_limit`、`cpufreq_min_limit`、`over_limit`、`limit_stat`、`sched_boost_type` 等节点；`-1` 是释放（`LIMIT_RELEASE`）。
- [`kernel/sched/walt/sysctl.c`](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650/blob/809f7edaad95be2f60ce09f577fe5104d8940214/kernel/sched/walt/sysctl.c#L955) 有全局 `/proc/sys/kernel/sched_boost`；[`include/linux/sched/walt.h`](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650/blob/809f7edaad95be2f60ce09f577fe5104d8940214/include/linux/sched/walt.h#L22) 定义 1 = `FULL_THROTTLE_BOOST`、2 = `CONSERVATIVE_BOOST`、3 = `RESTRAINED_BOOST`、4 = `STORAGE_BOOST`，0 = 无，负数是关闭。
- 内核还有 `drivers/samsung/bsp/argos/`（ARGOS）和 touch input booster（`CONFIG_SEC_INPUT_BOOSTER=m`）。它们是 Samsung 的调频/调度生态的一部分，不能当作 GOS。

**这解释了为什么调 governor 不够。** 你看到的是 CFLM 的 cap 在变（`scaling_max_freq` 只是它当前显示出来的结果）；GOS 的 IPM 又正好在往同一组 CFLM/DVFS 接口写。它们会打架。

### 4.2 逐项实验（一次只改一个，改完能恢复）

> 以下所有写 sysfs/proc 的命令只在已取得临时 root 的当前开机有效，**不是永久方案**。先在 root shell 里只读确认真实路径和当前值。不同构建的节点/值可能不同。

#### A. CFLM CPU 最大频率（首选）

```bash
# 只读：找路径 + 看当前状态
su -c 'ls /sys/devices/system/cpu/cpufreq_limit/ 2>/dev/null'
su -c 'cat /sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit'
su -c 'cat /sys/devices/system/cpu/cpufreq_limit/limit_stat'
su -c 'cat /sys/devices/system/cpu/cpufreq_limit/over_limit'

# 明确记录原值之后，临时把上限提到本机 cpu7 的 cpuinfo_max_freq（不要照抄数字，先读）
su -c 'echo <cpuinfo_max_freq> > /sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit'

# 恢复/释放用户空间上限
su -c 'echo -1 > /sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit'
```

- 依据：CFLM 源码的 `cpufreq_max_limit_store()` 会写 `param.max_limit_val` 并更新 per-policy 的 freq QoS；`-1` 是释放。GOS APK 的 `libipm.so` 也直接引用这个节点（以及 `/sys/power/cpufreq_max_limit` 的旧路径）。
- **测试点**：写入后 1 分钟、3 分钟内每隔几秒再读；如果它又被压回 1.82/2.04 GHz，说明 GOS/其他 client 在覆盖。那这个办法不解决问题——应该停 GOS，或者继续追 IPM。
- 它可能影响所有 cluster（单值被映射到具体 cluster limits），不要无脑设太高，注意温度与功耗。

#### B. WALT `sched_boost`

```bash
su -c 'cat /proc/sys/kernel/sched_boost'
su -c 'echo 1 > /proc/sys/kernel/sched_boost'   # FULL_THROTTLE_BOOST
# 测完恢复
su -c 'echo 0 > /proc/sys/kernel/sched_boost'
```

- 它主要改变任务放置/boost 策略、频率聚合等，**不会自动解锁 CFLM 的频率 cap**。所以要在 A 观察清楚它是“cap 被压”还是“cap 正常但调度没选对核”的情况下再测。
- 全局设置会影响整个系统，发热/耗电会增加。**只用于短时间对照。**

#### C. 给 GLThread 单独做亲和性

诊断里 GLThread 在中核 cpu2–4 和超大核 cpu7 间来回迁移、迁移 1.2 万次；现在要测的是“是不是迁移/选核造成 30 帧出帧不齐”：

```bash
# 找 pid / tid（游戏运行时）
adb shell 'pidof com.aligames.sgzzlb.aligames'
adb shell 'ps -T -p <pid> | grep -i GLThread'

# 例：只看能否把 GLThread 放到 cpu7（先确认设备上有 taskset）
su -c 'taskset -pc 7 <tid>'
# 对照：放到 cpu2-4；或 cpu2-7 避开小核
su -c 'taskset -pc 2-4 <tid>'
su -c 'taskset -pc 2-7 <tid>'
```

- 如果 Android 没带 `taskset`，就用 NDK 写一个调用 `sched_setaffinity()` 的小工具；不要为此去安装来历不明的二进制。
- 单线程钉在 cpu7 可能让别的线程没大核可用，或让 IPM 认为负载异常；钉 2-4 也可能丢掉 3.4GHz 的 X4。**三种都测，别预设。**
- 这只能改变线程放哪，不能降低 GLThread 的 22ms 单帧 CPU 工作量。若 GLThread 的 22ms 大部分在等锁、等 I/O、等 GPU 同步，钉核/boost 很可能没用。

#### D. 不优先做的：GPU、governor、sched_ext

- **GPU**：你的数据 GPU 多在 231 MHz、忙碌 8–38%，主要瓶颈在 GLThread。把 GPU min freq 拉满/开 performance 只会更热，先不做。
- **governor**：别在没确认前把 `walt` 改成 `performance`。Samsung 的调频并不只按 governor 走，CFLM 的 QoS cap 可能仍在。
- **sched_ext / scx_lavd**：6.1 + WALT 的这棵树没有 `CONFIG_SCHED_CLASS_EXT`；没有找到支持 SM-S9280 的可刷内核。不要照着主线教程折腾。

### 4.3 单次实验的记录模板（沿用原诊断）

| 项目 | 基线 | 实验 A | 实验 B |
|---|---:|---:|---:|
| 90 秒平均 fps | 29.66 | | |
| 帧间隔 p95 / p99 / max | 49.9 / 74.9 / 674.3 ms（10:52 样本） | | |
| `cpu7` cap 最小/中位/最大 | 1.82–3.40 GHz 跳变 | | |
| `GLThread` 平均单帧 | ~21.7 ms（归类后） | | |
| GPU busy / 频率 | 18.2% / 231 MHz 左右 | | |
| 是否出现 CPU 过热/降频 | Thermal 0 | | |

判定标准（别只看均帧）：

1. 30 帧稳定线是 33.33ms，**p95 能不能回到 ~33ms、长帧是否明显减少**才算真的改善；
2. `cpu7 scaling_max_freq` 的 cap 在测试期间是否仍被压；
3. 开关必须能恢复，并记录恢复后的基线；
4. 如果只提升平均 fps、却把 p99 长帧拉大，不算赢。

**如果做了上述这些，GLThread 单帧仍在 ~22ms，那就接受“这是游戏客户端的 CPU 渲染开销”这个结论，下一步应该做 CPU profile（Perfetto/simpleperf 看 GLThread 的调用栈和等待）而不是继续换 governor。**

---

## 5. 自定义内核、开源系统：有东西，但对你现在这台不实用

### 5.1 bootloader 解锁门槛

[SamMobile 2025-07-27 报道](https://www.sammobile.com/news/say-goodbye-to-your-custom-roms-as-one-ui-8-kills-bootloader-unlock/)：One UI 8 起，三星移除了 bootloader 解锁入口（S25 One UI 8 beta、Fold7/Flip7 稳定版均有证据，且不按地区给）。

你的设备是 Android 17，按 RootMyS24 的对应关系属于 One UI 9 这一代；除非入手前就已经解锁，否则正常渠道已经不能解锁。即使能解，Samsung 解锁会熔断 Knox（Secure Folder、Wallet、Health 等受影响），而且当前 S24 的定制内核/ROM 都不是给你的型号。

**先读 `ro.boot.flash.locked`：1 就别往这条线投入时间了。**

### 5.2 有，但仅 SM-S928B 的 BORE 内核

[Astra Kernel for S24 Ultra（SM-S928B / EZK1）](https://github.com/Gaboxcore/Astra-Kernel-EZK1-BORE)：

- 只支持 One UI 9 的 **SM-S928B / S928BXXS6EZK1**；
- BORE 5.1.0 调度器、100Hz tick、APatch root、ZRAM Multi-Comp 等；
- 安装需要**解锁 bootloader**，通过带 TWRP/OrangeFox 的 zip 刷 boot。

它可以作为“S24 上改成 BORE 是什么样”的参考，但：
- 不是 SM-S9280；
- 不是 S9280 的任何 EZ*/DZK* 构建；
- 当前设备一般也无法解锁；
- APatch 是另一套 root 生态，仍需要先改 boot 分区，和临时 root 不共存。

其它仓库（如 `samsung-sm8650/android_kernel_samsung_sm8650`、`JeyKul/android_kernel_samsung_e3q` 等）也多是 SM-S928B 的 WIP，没有看到面向 SM-S9280 的可信已发布内核。

### 5.3 开源 OS：主线 Linux 和 LineageOS

- **[eltunx/s24ultra-linux](https://github.com/eltunx/s24ultra-linux)：Linux 7.2 直接启动到 Phosh**，不是 Android，也不是 GSI。当前 alpha 2：
  - 测试机 **SM-S928B / S928BXXU5DZDP**；
  - 需要**已解锁 bootloader**、Android 里有 root、**未加密的 F2FS userdata**；格式化/刷 BOOT，数据会丢；
  - 工作：显示（有双平面 workaround）、触摸、Adreno 750 的 Mesa Freedreno/Turnip、Wi-Fi、蓝牙、USB serial、电池监测、充电、关机重启；
  - **不工作/未支持**：蜂窝基带、相机、内置扬声器、NFC、S Pen、指纹、传感器、触觉等；亮度控制/面板开关还不行。
  - 所以它可能是很酷的折腾方向，**但不是能玩《三国志·战略版》的日常系统**，而且只给 SM-S928B。
- **LineageOS**：[官方设备列表](https://wiki.lineageos.org/devices/)里没有 e3q/S24 系列官方构建（检索日 2026-12-22）。有一个[非官方 device tree](https://github.com/samsung-sm8650/android_device_samsung_e3q)（2026-07 还在更新 blobs，仓库自己描述“messy … cleanup in progress”），但没找到稳定的官方/社区发布构建。GitHub 上那个标着 “Build LineageOS 22 for e3q” 的 repo 基本只有一个 workflow，不是 ROM。
- **GSI / DSU**：[Android 官方文档](https://developer.android.com/topic/dsu) 明确说 DSU 是厂商提供的功能，且要求 Google/OEM 签名；没有搜到 S24/Samsung 支持 DSU 的证据。即便能启，GSI 替换不了 vendor/kernel，Samsung 相机、基带、GOS 这些 vendor 组件也不会因此“开源”，不建议投入。
- **postmarketOS**：没有找到 S24U 的 supported port；GitHub 也没有对应主仓库。主线 Linux 那条是独立项目。

---

## 6. 建议的下一步顺序

1. **先做只读**：记录 §2 的 build 号 / 内核 / 构建日期 / 锁定状态；确认当前 GOS 包 enabled、`sem_enhanced_cpu_responsiveness` 值、governor。接上 S24U 后，优先试 `adb exec-out dumpsys gamemanager > gm.dump`（S21U 上已证明它会带 GOS DB；S24U 待确认），无需 root。
2. **无 root 对照 1**：Game Booster → Labs → Alternate game performance management；按原来的 90 秒协议测两次，再关回去。只改这个变量。
3. **无 root 对照 2**：只 `pm disable-user --user 0 com.samsung.android.game.gos`；确认 `enabled=`、重启后是否仍关着、GOS 进程是否还在；测完 `pm enable`。不要同时停 Game Tools / Game Launcher。
4. **顺手确认增强处理**：设置里有没有 Enhanced processing/处理速度 的 UI；有就测，别用广播或直接写 settings。
5. **如果 2–4 都不行，并且你的 build 在 RootMyS24 的已实测表里**：按 README 的版本匹配做一次临时 root；先用只读命令确认 `/sys/devices/system/cpu/cpufreq_limit/*` 和 `/proc/sys/kernel/sched_boost` 是否存在、值是什么。
6. **root 后逐个实验**：A. `cpufreq_max_limit` → 观察 cap 是否被 GOS 改回；B. `sched_boost=1`；C. `GLThread` 亲和性。每一项都做 A/B 对照、记帧间隔分布、能恢复。
7. **若仍无改善**：不要再换 governor 或调 GPU；用 Perfetto/simpleperf 看 GLThread 的 22ms 究竟花在哪里，或者回到用户设置层面（30 帧稳定优先）。
8. **不要**升级到会修补漏洞的新 build 之后再回头找 root；如果要用临时 root，就按 RootMyS24 的“停在已适配 build”提醒，但 OTA 和安全补丁是取舍，需你自己决定。

---

## 7. 仍未验证 / 下一步可补的数据

- 设备目前没有连接，**不知道 build 号**。没有这个，`root` 路线只能停在“候选工具”的层面。
- `pm disable-user` 在 S24U / Android 17 上是否持久、是否被系统重新启用，未验证。
- `IPM` / `SIOP` 全称没有找到官方文档；本文按 APK 源码/字符串和日志只认它们的行为，不硬猜缩写。`DSS` 已由 jadx 反编译确认是 **Dynamic Surface Scaling**（`SemPackageConfiguration.setDynamicSurfaceScaling(...)`），见 [s24u-gos-apk-decompile.md](./s24u-gos-apk-decompile.md)。
- 通过 `libipm.so` 字符串确认它引用 CFLM 节点；后续的 jadx Java 反编译又对上了 `Ipm.setControllerMax()`、`Labs`、`DevicePolicies` 和 SPA 调试命令。但 native C++ 的完整控制逻辑还没有用 Ghidra 反编译到位；真正执行前建议再结合一次真机 ftrace 验证。
- 我们读了社区整理的内核树，不是下载官方对应 build 的 `Opensource.zip` 逐文件 diff。真正执行前，建议把官方 OSS 包解开确认 build 的 config/节点。
- 诊断文档只给出了 `scaling_max_freq` 的 cap 和 GLThread 时间；缺 `time_in_state`、每次采样时的 governor、CFLM `limit_stat` 和线程 runnable 时间。做 A/B 时把这些补上，才能判断是“频率被限”还是“调度选错核”。

---

## 8. 主要来源

**三星 / 官方**

- [Samsung Open Source：SM-S9280 搜索结果](https://opensource.samsung.com/uploadSearch?searchValue=SM-S9280)
- [Samsung Open Source：GameOptimizingService 搜索结果（0 条）](https://opensource.samsung.com/uploadSearch?searchValue=GameOptimizingService)
- [Android：Dynamic System Updates (DSU)](https://developer.android.com/topic/dsu)
- [APKMirror：Samsung Game Optimizing Service 4.4.00.30](https://www.apkmirror.com/apk/samsung-electronics-co-ltd/game-optimizing-service/)

**GOS 背景与设置**

- [Android Authority：Samsung answers questions about throttling…（2022 FAQ）](https://www.androidauthority.com/samsung-gos-faq-3130847/)
- [Android Authority：Despite power upgrade, the Galaxy S23 series still has a GOS toggle](https://www.androidauthority.com/samsung-galaxy-s23-performance-3273777/)
- [SamMobile：Want the best game performance on your Galaxy? Here's how to do it](https://www.sammobile.com/news/want-the-best-game-performance-on-your-galaxy-heres-how-to-do-it/)
- [SamMobile：Samsung Game Launcher Week（Game Booster 与 Labs 说明）](https://www.sammobile.com/news/samsung-game-launcher-get-control-over-mobile-games/)
- [SamMobile：Game Optimization Service controversy is back… maybe（S24 问题）](https://www.sammobile.com/news/samsung-game-optimization-service-galaxy-s24-issue/)
- [SamMobile：Game Booster update addresses Genshin Impact Galaxy S24 performance issues](https://www.sammobile.com/news/game-booster-update-fixes-genshin-impact-galaxy-s24-performance-issues/)
- [SamMobile：Game Booster+ now widely available for One UI 7 devices](https://www.sammobile.com/news/game-booster-plus-widely-available-one-ui-7-galaxy-store/)
- [SamMobile：One UI 7.0 could let you completely disable thermal throttling](https://www.sammobile.com/news/one-ui-7-0-completely-disable-thermal-throttling-option/)
- [SamMobile：GOS controversy ends, Samsung ordered to pay Galaxy S22 users](https://www.sammobile.com/news/gos-controversy-ends-samsung-ordered-to-pay-galaxy-s22-users/)
- [Wikipedia：Samsung Galaxy S22（Performance throttling controversy）](https://en.wikipedia.org/wiki/Samsung_Galaxy_S22)

**临时 root**

- [RootMyS24（NanoTurtle1145/root-my-s24）](https://github.com/NanoTurtle1145/root-my-s24) — 详见 README 的已实测表、DZK2 untested 状态、98260 硬规则。
- [SamTimer（RiosWesley fork）](https://github.com/RiosWesley/SamTimer)
- [BakaSU-S9280](https://github.com/NanoTurtle1145/BakaSU-S9280)
- [S24U 99491 RootTimer（mense）](https://github.com/mense/S24U-99491-RootTimer) — README 和 `docs/experience/HANDOFF.md` / `UPLOAD_CHECKLIST_DZK2.md`
- [Root My Galaxy](https://github.com/BuSung-dev/Root-My-Galaxy) · [Root My Galaxy Next](https://github.com/rushiranpise/Root-My-Galaxy-Next) · [Root My Galaxy Ultra](https://github.com/xorpix/Root-My-Galaxy-Ultra)
- [Dtumss/Root-My-Galaxy-Ultra（SM-S928W / EZK1）](https://github.com/Dtumss/Root-My-Galaxy-Ultra)
- [0tax00/ghostwire（SM-S928B / DZE1）](https://github.com/0tax00/ghostwire)
- NVD：[CVE-2026-43499](https://nvd.nist.gov/vuln/detail/CVE-2026-43499) · [CVE-2026-98260](https://nvd.nist.gov/vuln/detail/CVE-2026-98260) · [CVE-2026-99491](https://nvd.nist.gov/vuln/detail/CVE-2026-99491)

**GOS 禁用 / 调优工具（读过代码，不是背书）**

- [NyMaminiaina/galaxy-bypass-android](https://github.com/NyMaminiaina/galaxy-bypass-android) — Shizuku 版本，README 说还在真机验证
- [MNDL-27/galaxy-bypass-utility](https://github.com/MNDL-27/galaxy-bypass-utility) — 带 AUDIT.md，自己列出若干静默失败风险
- [Nemris/gosdeleter](https://github.com/Nemris/gosdeleter) — 2022 年的 Magisk GOS 删除模块，README 提到系统会重新启用 GOS
- [Oversecured/Samsung_Vulnerabilities](https://github.com/oversecured/Samsung_Vulnerabilities) — 第 094 篇，Device care / `sem_enhanced_cpu_responsiveness`

**内核与开源 OS**

- [samsung-sm8650/android_kernel_samsung_sm8650](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650)（WALT/CFLM/ARGOS 源码）
  - [e3q_defconfig](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650/blob/809f7edaad95be2f60ce09f577fe5104d8940214/arch/arm64/configs/oem/e3q_defconfig#L1067)
  - [cpufreq_walt.c](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650/blob/809f7edaad95be2f60ce09f577fe5104d8940214/kernel/sched/walt/cpufreq_walt.c#L1361)
  - [cpufreq_limit.c](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650/blob/809f7edaad95be2f60ce09f577fe5104d8940214/drivers/cpufreq/cpufreq_limit.c#L1486)
  - [walt/sysctl.c（sched_boost）](https://github.com/samsung-sm8650/android_kernel_samsung_sm8650/blob/809f7edaad95be2f60ce09f577fe5104d8940214/kernel/sched/walt/sysctl.c#L955)
- [Gaboxcore/Astra-Kernel-EZK1-BORE（SM-S928B BORE 内核）](https://github.com/Gaboxcore/Astra-Kernel-EZK1-BORE)
- [eltunx/s24ultra-linux](https://github.com/eltunx/s24ultra-linux) · [eltunx/s24ultra-linux-kernel](https://github.com/eltunx/s24ultra-linux-kernel)
- [samsung-sm8650/android_device_samsung_e3q（WIP Lineage device tree）](https://github.com/samsung-sm8650/android_device_samsung_e3q)
- [LineageOS 官方设备列表](https://wiki.lineageos.org/devices/)
- [SamMobile：Say goodbye to your custom ROMs as One UI 8 kills bootloader unlock](https://www.sammobile.com/news/say-goodbye-to-your-custom-roms-as-one-ui-8-kills-bootloader-unlock/)
- [SamMobile：Google Messages RCS will not work on rooted Galaxy phones](https://www.sammobile.com/news/google-messages-rcs-not-work-galaxy-phones/)

---

## 附录 A：GOS 4.4.00.30 APK 静态检查如何复现

这里不是让你改 APK，只是让上面的字符串证据可复核。APK 来自 APKMirror 存档，设备自身的版本号相同。

```text
APK SHA-256       9ea4a8f371293d9e10f569745b9e6a86f25c1b70bce5e663d363a8ab62373073
classes.dex       14a4c827bef8ec345f323a818e49498fa5cdf7a10b71e71deca05cf0cd670ab7
libipm.so         15681ecf2c5d8cc6f6cc0a363a12053a90af7e0f23fe71de3daa888b5d20618f
categoryInfo.db   801d1a34b576b40b929fbfe9f8ddda832f4a564d3714fe05234a898921acde76
```

```bash
unzip -o <gos-4.4.00.30.apk> -d gos_apk
strings -a gos_apk/lib/arm64-v8a/libipm.so | grep -E 'cpufreq_limit|cpufreq_max_limit|acquireDVFSLock|frame_time'
sqlite3 gos_apk/assets/databases/categoryInfo.db \
  "select category,count(*) from CategoryInfo group by category order by 2 desc;"
sqlite3 gos_apk/assets/databases/categoryInfo.db \
  "select * from CategoryInfo where pkgName like '%sgzzlb%' or pkgName like '%aligames%';"
```

`categoryInfo.db` 的统计：`non-game 6525`、`game 3281`、`unknown 185`、`managed_app 5`、空值 4，总计 10000；`sgzzlb/aligames` 两个包均无结果。
