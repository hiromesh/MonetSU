# 三星 S24U 玩《三国志·战略版》卡顿实测记录

- 日期：2026-12-22
- 方式：USB ADB 只读排查。未改手机设置、未清数据、未重启、未改 GOS。
- 设备：`SM-S9280`，序列号 `R5CY42XF2LR`
- 游戏：用户实操；排查脚本只采样

本文只记录结论和实测数字，方便后续对照。

---

## 1. 结论

这台旗舰跑《三国志·战略版》卡，主因不是 GPU 算力不够。

1. 用户把游戏帧率设成 **30**，因为 **60 太卡**。这个设定本身合理。
2. 渲染线程 `GLThread` 在 30 帧时大约占用 **58%–64% 单核**，单帧大约 **19–24 ms**。60 帧预算只有 **16.7 ms**，所以开 60 会持续掉帧。
3. 30 帧平均能靠近 30，但出帧不齐。120Hz 屏上经常出现 40–50 ms 帧，归类成游戏之后仍抓到 **116 ms** 长帧。
4. GPU（Adreno 750）多数时间在 **231 MHz**，忙碌大约 **8%–38%**，上限 1000 MHz。GPU 很闲。
5. 前期系统**没有**把三国志当成游戏。用户后来手动归类后，`isGamePackage()` 变为 `true`，GOS 开始接管。体感略顺，但仍不像正常旗舰。
6. 归类之后，GOS / IPM 处于 **ALIVE**。超大核 `cpu7` 上限在 **1.82–3.40 GHz** 之间来回变。硬件上限是 **3.40 GHz**。
7. 排查开始时整机 swap 很重，游戏进程一度有 **300–430 MB** 在 swap。游戏重开后，该进程 swap 降到大约 **23 MB**，但卡顿仍在。所以后期主因不再是“这个进程被大量换出”。
8. 客户端偏旧：九游包 `2066.1493`，最后更新 `2025-05-22`，`targetSdk=30`，系统是 Android 17。

一句话：**卡在游戏渲染线程耗时、30 帧出帧不齐，以及归类后 GOS 对 CPU 上限的动态限制。GPU 和“完全没被当成游戏”都不是后期的主因。**

---

## 2. 环境

| 项 | 实测 |
|---|---|
| 型号 | SM-S9280 |
| SoC | SM8650 / pineapple，Adreno 750 |
| Android | 17 |
| 屏幕 | 物理 1440×3120，刷新率模式 120Hz |
| 内存 | MemTotal 约 11.1 GB |
| Swap | zram0，12 GB，算法 lzo-rle |
| ADB | `uid=2000(shell)`，无 root |
| 开机时长 | 排查期间约 5 天，`uptime` 约 429312–430258 秒 |
| 省电 | `low_power=0` |
| 性能相关设置 | `restricted_device_performance=1, 1`，`sem_enhanced_cpu_responsiveness=0` |
| 刷新率 | `refresh_rate_mode=1` |
| 电池 | 排查初期约 49%，USB 调试供电 |

CPU 硬件上限：

| 核 | 硬件上限 |
|---|---|
| cpu0–1 | 2.2656 GHz |
| cpu2–4 | 3.1488 GHz |
| cpu5–6 | 2.9568 GHz |
| cpu7 | 3.3984 GHz |

---

## 3. 游戏包

| 包名 | 渠道 | 版本 | 最后更新 |
|---|---|---|---|
| `com.aligames.sgzzlb.aligames` | 九游，本次前台 | 2066.1493 | 2025-05-22 01:46:59 |
| `com.aligames.sgzzlb` | 官方包，后台仍在 | 2066.1489 | 2025-05-22 01:46:32 |

前台 Activity：`com.ejoy2dx.s3client.S3Activity`  
引擎日志前缀：`[EJOY]`  
游戏自报分辨率：`2244*1080`  
实际 Surface：`1080×2340`，再被放大到 `1440×3120`，`scale=1.3333` / `0.75`

用户确认：游戏内帧率设为 **30**。

---

## 4. 时间线

### 4.1 10:49–11:05  未归类为游戏

- 前台已是九游包。
- `SemGameManager.isGamePackage(com.aligames.sgzzlb.aligames)` 返回 **`false`**。
- PackageManager：`category=manifest: -1, override: -1, by user: -1`
- GameManager 当时写着：`There are no apps set as game categories in PM.`
- GOS 历史配置里只有 Master Duel、王者荣耀，没有三国志。
- 游戏启动器关闭：`mIsGameLauncherEnabled: false`
- GOS 开关本身是开的：`mIsGosEnabled: true`

这一阶段已经测到：

- 平均帧率约 30
- GPU 很闲
- 渲染线程偏重
- 整机 swap 重
- CPU 上限低于硬件上限

### 4.2 11:06 之后  已归类为游戏

用户操作后，状态变成：

- `isGamePackage()` 返回 **`true`**
- `by user: 0`，即用户标成 Game
- Game 列表出现两个包，均带 `DSS 0.7500`
- 11:06:33 日志：`SET_PKG [com.aligames.sgzzlb.aligames] DSS OFF`
- 11:06:42 / 11:07:54 IPM 开始记录三国志
- 之后 IPM 状态为 **`ALIVE`**
- 屏幕出现 `GameBooster Shortcut Bar`
- 进程：`com.samsung.android.game.gos`、`com.samsung.android.game.gametools`

用户体感：略有流畅，但还是很卡，不像正常旗舰。

---

## 5. 实测数据

### 5.1 帧率

游戏按 30 帧运行。SurfaceFlinger 帧计数采样：

| 时段 | 结果 |
|---|---|
| 10:51，连续 8 秒 | 29.0–31.0 fps，均值约 30 |
| 10:52–10:54，90 秒脚本 | 平均 29.66，最低 26.52，最高 30.40 |
| 11:00 前后，8 秒窗口 | 一度掉到 25.96 |
| 11:10，归类后 8 秒 | 29.54 |
| 11:11，归类后 16 秒 | 平均 30.3，最低 27.3，最高 34.0 |

说明：最高 34 来自 1 秒采样抖动，不能理解成游戏在跑 60。

### 5.2 帧间隔

120Hz 的 vsync 周期是 8.33 ms。稳定 30 帧应对齐到 33.33 ms，也就是 4 个 vsync。

| 采样 | p50 | p90 | p95 | p99 | max | >40 ms |
|---|---|---|---|---|---|---|
| 10:52 前后，126 帧 | 33.29 | 41.61 | 49.93 | 74.89 | 74.90 | 41 / 126 |
| 10:55 前后，126 帧 | 33.29 | 41.61 | 41.61 | 49.94 | 49.94 | 16 / 126 |
| 11:00 前后，112 帧 | 33.29 | 49.93 | 66.62 | 141.48 | **674.30** | 34 / 112 |
| 11:01 前后，126 帧 | 33.29 | 41.61 | 41.62 | 49.94 | 49.94 | 23 / 126 |
| 11:10 归类后，126 帧 | 33.29 | 41.61 | 49.94 | 91.55 | **116.51** | 26 / 126 |

归类后 126 帧的 vsync 分布：

- 4 个周期：80 帧
- 5 个周期：18 帧
- 3 个周期：11 帧
- 其余散落在 1–2、6–8、11、14 个周期

结论：平均帧率可以看起来像 30，但大约两成帧超时。120Hz 会把这种不齐放得更明显。

### 5.3 渲染线程

| 项 | 实测 |
|---|---|
| 主渲染线程 | `GLThread 391` |
| 30 帧时 CPU | 大约 33%–64%，多次落在 58%–64% |
| 单帧耗时 | 约 19–24 ms；归类后一次 8 秒窗口为 **21.70 ms** |
| 30 帧预算 | 33.3 ms |
| 60 帧预算 | 16.7 ms |
| 线程数 | 约 219–240 |
| 迁移次数 | 排查中后期超过 1.2 万次 |
| iowait 累计 | `GLThread` 上约 9.8 秒 |
| 所在核 | 中核 cpu2–4 和超大核 cpu7 之间切换 |

单帧已经超过 16.7 ms，所以 60 帧会卡。GPU 空闲，说明这 19–24 ms 主要耗在 CPU 侧渲染/提交，不是 GPU 画不完。

### 5.4 GPU

| 项 | 实测 |
|---|---|
| 型号 | Adreno 750 |
| 当前频率 | 多数 231 MHz，归类后偶发 310–366 MHz |
| 上限 | 1000 MHz |
| 忙碌 | 大约 8%–38%，90 秒脚本平均 18.2% |
| thermal_pwrlevel | 0 |
| 游戏 GPU 内存 | 前期约 574 MB |

GPU 不是这局的瓶颈。

### 5.5 CPU 频率上限

硬件上限和运行上限经常不一致，而且会在几秒内跳变。

前期未归类时见过：

- cpu7 上限 2.04 / 2.38 / 2.50 / 2.63 GHz，低于 3.40 GHz
- 也有一段时间回到 3.40 GHz，但帧率仍停在 30 附近

归类后 16 秒连续采样，cpu7 上限出现过：

- 3.398 GHz：6 / 16
- 2.803 GHz：若干秒
- 2.304 GHz
- 2.035 GHz：5 / 16 的上限不超过 2.304 GHz

11:14 再读一次：`cpu7 hw=3398400 cap=1824000 cur=902400`

也就是说，归类成游戏之后，超大核上限仍会被压到 **1.82 GHz**。

散热：

- Thermal Status 一直是 0
- 表皮温度大约 36.2–37.8°C
- SKIN 第一档热阈值是 38.0°C
- CPU 热点大约 43–50°C
- GPU 大约 43–47°C

没有看到系统级 Thermal Status 升级，但频率上限确实在动。

### 5.6 内存和 swap

排查开始时：

- MemAvailable 大约 2.8 GB
- Swap 已用大约 5.7–6.6 GB / 12 GB
- 游戏 `VmSwap` 大约 310–438 MB
- 游戏 `majflt` 超过 17 万
- 开机约 5 天
- `kswapd0` 累计 CPU 时间约 48 分钟

11:07 再读：

- 游戏进程已换成新 pid
- 该进程 `VmSwap` 约 23 MB
- zram 原始数据约 3.36 GB，压缩后约 1.08 GB

普通 ADB 清不掉 swap：`/proc/swaps` 无权限，`/sys/block/zram0/reset` 仅 root 可写。可行办法是重启，本次没有执行。

### 5.7 显示和缩放

- 物理屏：1440×3120 @ 120Hz
- 游戏缓冲：1080×2340
- SurfaceFlinger：`scale x=1.3333 y=1.3333`
- 归类后窗口：`scaleFactor=0.75`，`contentSize=2340x1080`
- GameManager 列表仍写着 `DSS 0.7500`
- 11:06:33 动作日志写过 `DSS OFF`

1080p 缓冲一直在，GPU 仍然很闲。分辨率缩放会增加合成成本，但解释不了“旗舰跑不满 30 帧还掉到 27”。

---

## 6. 已排除和仍成立的点

已排除或降级：

- GPU 算力不够
- 游戏被锁死在 30 帧：这是用户自己的设置
- 后期“系统完全不把它当游戏”
- 后期“当前游戏进程占了几百 MB swap”

仍成立：

- 渲染线程单帧约 22 ms，60 帧预算不够
- 30 帧出帧不齐，存在 50–116 ms 帧，早期还抓到 674 ms
- CPU 上限低于硬件上限，且会跳变
- 归类后 GOS / IPM 正在管理这局
- 客户端旧，targetSdk 30，跑在 Android 17
- 官方包和九游包同时安装，官方包进程曾在后台

---

## 7. GOS 相关记录

GOS = Game Optimizing Service，包名 `com.samsung.android.game.gos`。  
本机版本 `4.4.00.30`，路径 `/system/priv-app/GameOptimizingService`，系统预装。

配套：

- `com.samsung.android.game.gametools` 9.0.00.40
- GameManager `SERVICE_VERSION: 150.015`
- `mSiopMode: 1`
- IPM：`forcibly_enabled`
- IPM 行格式示例：  
  `com.aligames.sgzzlb.aligames (2066.1493) 42.0(LRPST),Ult,?,DVFSWU,QCF,SFF 3.46.32`

这些组件都是闭源的。SAM Helper、Good Guardians、Good Lock 也是闭源。  
三星开源站不包含 GOS 源码。

后续如果改 GOS，建议先固定对照这几项，避免改完无法判断有没有生效：

1. `isGamePackage()` 是否仍为 true
2. IPM 是否仍为 ALIVE
3. `cpu7` 的 `scaling_max_freq` 是否还能被压到 1.82 / 2.04 GHz
4. 30 帧下的 p95 / p99 / max 帧间隔
5. `GLThread` 单帧耗时是否仍在 20 ms 附近
6. GPU 频率和忙碌是否仍偏低

---

## 8. 只读复查命令

```bash
adb shell dumpsys window | grep mCurrentFocus
adb shell dumpsys gamemanager | head -n 40
adb logcat -d -t 50 | grep isGamePackage
adb shell 'echo cpu7 hw=$(cat /sys/devices/system/cpu/cpu7/cpufreq/cpuinfo_max_freq) cap=$(cat /sys/devices/system/cpu/cpu7/cpufreq/scaling_max_freq)'
adb shell cat /sys/class/kgsl/kgsl-3d0/clock_mhz
adb shell cat /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage
adb shell dumpsys SurfaceFlinger --latency "7971647 SurfaceView[com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity]@0(BLAST)#<id>"
```

本机只读脚本：

```bash
python3 /tmp/s24u_sgzzlb_diag/readonly_diag.py --seconds 90 --out /tmp/s24u_sgzzlb_diag
```

`/tmp` 重启后可能丢失。需要长期保留的话，把脚本和本文一起拷走。

---

## 9. 原始采样位置

- 90 秒 CSV：`/tmp/s24u_sgzzlb_diag/samples-20261222-105243.csv`
- 90 秒摘要：`/tmp/s24u_sgzzlb_diag/summary-20261222-105243.json`
- 帧间隔：`/tmp/s24u_sgzzlb_diag/latency_*.txt`
- 脚本：`/tmp/s24u_sgzzlb_diag/readonly_diag.py`

---

## 10. 后续调研

- [S24U GOS、临时 root 与调度改动调研](./s24u-samsung-gos-root-research.md)（2026-12-22）：GOS 开源状态、停 GOS 的可逆测试、SM-S9280 临时 root 支持矩阵、WALT/CFLM 可调项、自定义内核与开源系统现状。
