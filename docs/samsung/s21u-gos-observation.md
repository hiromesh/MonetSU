# 备用机 S21 Ultra 只读检查（SM-G9980 / GOS 4.0.00.39）

- 日期：2026-12-22
- 连接：`adb` serial `R5CR11622GJ`，`adb devices -l` 显示 product `p3qzhx`、model `SM_G9980`
- 操作性质：**只读**。未改设置、未停/启任何包、未改 GOS；临时 `dumpsys` 文件已从 `/data/local/tmp` 删除。
- 这不是 SM-S9280：CPU、内核、Android 版本、GOS 版本都不同，下面的结果不能直接等同 S24U。

---

## 1. 机器是什么

| 项 | 值 |
|---|---|
| 型号 / 代号 | SM-G9980 / `p3q`（Galaxy S21 Ultra，港版 `ZHS`，country HK） |
| SoC | SM8350（Snapdragon 888，`lahaina`） |
| Android / One UI | **15 / 7.0**（`ro.build.version.oneui=70000`） |
| 构建号 | `G9980ZHSGHZB1`（build date 2026-02-25，security patch 2026-01-01） |
| 内核 | `5.4.274-qgki-30957850-abG9980ZHSGHZB1` |
| Bootloader | `ro.boot.flash.locked=1`，warranty_bit=0，verified=true/green |
| shell | uid 2000，`context=u:r:shell:s0`；没有 `su`，也没看到 Shizuku / KernelSU / Magisk / APatch 包 |
| CPU | policy0 = cpu0–3 最高 1.8048 GHz；policy4 = cpu4–6 最高 2.4192 GHz；policy7 = cpu7 最高 2.8416 GHz |
| governor | **schedutil**（不是 S24U 的 WALT） |
| GPU | `msm-adreno-tz`，当前 315 MHz，上限 840 MHz |
| 温控 | Thermal Status 0，SKIN 32.7°C，AP 35.0°C |

## 2. GOS 和相关状态

| 项 | 值 |
|---|---|
| GOS | **4.0.00.39**（versionCode 400000039，minSdk 33，targetSdk 35），pid 23650，enabled |
| Game Tools | 7.0.01.73 |
| Game Launcher（`gamehome`） | 7.1.04.6；`mIsGameLauncherEnabled=false`，`enabled=3`（用户停用） |
| GameManager 服务 | `SERVICE_VERSION=150.012`（S24U 那台记录是 150.015） |
| `mSiopMode` | 1 |
| `mIsGosEnabled` | **true** |
| `mIsGameBoosterInstalled` | **true** |
| GameManager 里 Game feature 状态 | `IPM: forcibly_enabled`、`ALLOW_MORE_HEAT: disabled`、`SIOP_MODE: inherited`、`DFS: inherited`、`GFI: inherited`、`TSS Available: true` |
| PackageManager 的游戏分类 | **“There are no apps set as game categories in PM.”** |
| secure settings | `allow_more_heat_value=0`、`enhanced_processing=0`、`sem_enhanced_cpu_responsiveness=0`、`low_power=0` |
| `allow_more_heat_history` | 上次见到的记录是 2025-05-12 的 `0.0` |

也就是说：**这台 S21U 的 GOS 开着、IPM 是 forcibly_enabled，但 Game Launcher 被停用，PackageManager 里一个游戏分类都没有。**

## 3. 三国志在这台 S21U 上是什么状态

- 当前装的是官方包 **`com.aligames.sgzzlb`**，versionName `2086.1805`，versionCode 2086，targetSdk 30；安装/更新时间 **2026-12-03 16:48**。
- 九游包 `com.aligames.sgzzlb.aligames` 当前不在 `pm list packages` 里；只在 GOS 的历史日志里留有 2025-11 的记录。
- `adb shell cmd game list-modes com.aligames.sgzzlb`：
  `current mode: unsupported, available game modes: []`
- `adb shell cmd game list-configs com.aligames.sgzzlb`：
  `No intervention found for package com.aligames.sgzzlb`
- GOS 数据库里 `Package` 表有 `com.aligames.sgzzlb`，但：
  - `categoryCode = undefined`
  - `customDss = 100.0`，`appliedDss = 0.0`
  - `defaultCpuLevel = 0`，`defaultGpuLevel = 0`
  - `ipmPolicy = null`，`siopModePolicy = null`
  - `allowMoreHeatValue = 0`
- 数据库里 59 个包：33 `non-game`、23 `undefined`、3 `sec_game_family`，**`game` 0 个**；`FeatureFlag` 表 0 行。
- 历史 RingLog 的最后一条 `com.aligames.sgzzlb.aligames` 是 **2025-11-13**（旧九游包，`2065.1475`）：
  `IPM 13 : ... 42.0(LRPST),Ult,?,DVFSWU,QCF,SFF v3.44.5`
  当前官方包没有一条 IPM session。

**结论：这局在 S21U 上 GOS 也没开始管它。** 原因是官方包没有分类成 game（Game Launcher 还被停用了）；`IPM forcibly_enabled` 并不等于会对每个安装的 App 启动 IPM。

## 4. 从 `dumpsys gamemanager` 拿到了 GOS 数据库（不用 root）

这是本次最有用的新发现。

在 S21U 上直接运行 `adb shell dumpsys gamemanager`，输出里带：

```text
*** GameOptimizer dump starts ***
<巨长的一行 Base64>
IPM:
<另一段 Base64 的 IPM 数据>
...
ROOM.zip
*** GameOptimizer dump ends ***
```

第一段 Base64 解码后是 zlib 压缩的 ZIP；ZIP 里有：

- `gos-db.db`
- `gos-db.db-wal`
- `gos-db.db-shm`

我用脚本解出来得到 2.8 MB 的完整 GOS Room 数据库，并验证能直接用 SQLite 查询。**整个过程没有 root，也没有写任何文件到手机。** 命令：

```bash
adb exec-out dumpsys gamemanager > gm.dump     # 3.4 MB，主要都是 Base64 数据
python3 docs/extract_gos_db.py gm.dump -o gosdb
```

脚本见 [extract_gos_db.py](./extract_gos_db.py)。它会：

1. 找 `*** GameOptimizer dump starts ***` 到 `IPM:` 之间的 Base64；
2. `base64.b64decode` → `zlib.decompress` → 解压 ZIP；
3. 打印 `GlobalFeatureFlag` 中 `ipm`、`allow_more_heat`、`siop_mode`、`dfs` 的状态，以及游戏包数量。

**S21U 上验证到的数据库值：**

- `GlobalFeatureFlag`: `ipm` = `state=forcibly_enabled, enabledFlagByServer=1, enabledFlagByUser=0`；`allow_more_heat` = `state=disabled, userSettingOpen=1, enabledFlagByServer=0, enabledFlagByUser=0`；`siop_mode` / `dfs` = inherited。
- `Global`: `performanceMode=1`、`ipmMode=2`、`ipmTargetTemperature=520`、`siopMode=1`、`allowMoreHeatValue=0`、`ipmTrainingVersion=0.0`、`ipmCpuBottomFreq=0`。
- `Global.ipmPolicy` 是一段 JSON；能看到：
  `enableCpuMinFreqControl=0`、`ipm_allow_during_charging=1`、`ipm_revert_SIOP_if_high=0`、`ipm_start_wout_trining=1`、`ipm_target_pst_default=520`、`siop_modes=[false,true,true]`、`use_whitelist=false`。
- `Package` 行里 `com.aligames.sgzzlb` 就是上面第 3 节那些空值。

> 这是 **GOS 4.0.00.39** 的 schema；S24U 的 4.4.00.30 APK 建表语句里 `GlobalFeatureFlag` 没有 `userSettingOpen` 字段（多了 `available` 顺序差异），所以查询时按实际表结构看。**后续连上 S24U 也验证了**：S24U 的 `dumpsys gamemanager` 同样带这份 Base64，提取成功且 schema 与 4.4 APK 一致（packages=131，game packages=2）；见 [s24u-gos-rebuild-verification.md](./s24u-gos-rebuild-verification.md)。

### 导出文件的本地副本

- [gamemanager-dump.txt](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/s21u-gos-4.0.00.39-20261222/gamemanager-dump.txt)（3.4 MB）
- [gos-db.db](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/s21u-gos-4.0.00.39-20261222/gos-db.db)、`gos-db.db-wal` / `-shm`
- [cmd-game-list-modes.txt](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/s21u-gos-4.0.00.39-20261222/cmd-game-list-modes.txt)

## 5. 和 S24U 的差异（别拿 S21U 的数据替 S24U 下结论）

| 项 | S21U（本机） | S24U（诊断文档） |
|---|---|---|
| SoC | Snapdragon 888 / SM8350 | Snapdragon 8 Gen 3 / SM8650 |
| 内核调度 | 5.4 + **schedutil** | 6.1 + **WALT** |
| 集群 | 4×A55 @1.80 / 3×A78 @2.42 / 1×X1 @2.84 | 2+3+2+1，CPU7 3.40GHz，详见诊断文档 |
| GOS | **4.0.00.39** | **4.4.00.30** |
| CPU 频率限制节点 | **`/sys/power/cpufreq_max_limit` 存在但 shell 读不了**；没有 `/sys/devices/system/cpu/cpufreq_limit` | libipm 引用 `/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit` 与 `/sys/power/...` |
| Game Launcher | 被停用 | 诊断里也看到 `mIsGameLauncherEnabled:false` |
| 三国志包 | 官方包 `com.aligames.sgzzlb`，未分类 | 用户已手动分类九游包 `com.aligames.sgzzlb.aligames`，GOS ALIVE |
| root | 无 su / 无 Shizuku / BL locked | 诊断时无 root |

所以：S21U 可以拿来验证流程（如“用 `dumpsys` 导 GOS DB”“手动归类前后 GOS 是否启动”），不能把 S21U 的调度器/频点表当作 S24U 的依据。

## 6. 下一步可在这台 S21U 上做的（需要你确认，目前没动）

如果要拿它当实验机，最安全的三步是：

1. **手动把官方包标成 Game**（Game Booster / Game Launcher 里加游戏），启动一次游戏；再 `adb exec-out dumpsys gamemanager > gm2.dump`，看 `com.aligames.sgzzlb` 的 `categoryCode`、`ipmPolicy` 是否从空变成非空，以及 RingLog 是否出现新的 IPM session。
2. **切 Labs**：Game Booster → Labs → Alternate game performance management，读回 `settings get secure allow_more_heat_value`（0 → >0），再 `dumpsys gamemanager` 看 `allow_more_heat` state 从 disabled 变什么。这能验证 S24U 上同样的开关/数据库映射。
3. **只停 GOS**：`pm disable-user --user 0 com.samsung.android.game.gos`，看 `dumpsys gamemanager` 是否还报 `mIsGosEnabled=true`、重启会不会被系统重新启用；测完 `pm enable`。这样能验证“无 root 停 GOS”在这代上是否持久。

这些都会改设置，我没有擅自执行。S21U 的 `cmd game` 现在是 `unsupported`、available modes 为空，所以标准 `cmd game mode performance` 这条路对它也不可用（至少在当前未分类状态下）。
