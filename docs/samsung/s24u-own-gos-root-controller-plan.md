# S24U 自建 root 游戏性能控制器方案

> 用反编译的 GOS 当“规格书 + 策略库”，不把修改后的 GOS 当系统 GOS 安装。
> 真正的执行者：临时 root 下的自己的控制器 + 二进制/脚本。

- 日期：2026-12-22
- 机型：SM-S9280（`e3q`）
- 固件：`S9280ZHS6EZJ1`，Android 17 / One UI 9.0，内核 `6.1.162-android14-11-34343818-abS9280ZHS6EZJ1`
- 当前状态：bootloader locked，shell uid 2000，**无 root**
- 相关文档：
  - [s24u-sgzzlb-lag-diagnosis.md](./s24u-sgzzlb-lag-diagnosis.md)
  - [s24u-samsung-gos-root-research.md](./s24u-samsung-gos-root-research.md)
  - [s24u-gos-apk-decompile.md](./s24u-gos-apk-decompile.md)
  - [s24u-gos-rebuild-verification.md](./s24u-gos-rebuild-verification.md)

---

## 1. 目标与非目标

### 目标

在 **不替换、不重签系统 GOS** 的前提下，做出一个类似 GOS 中 CPU/GPU 调频部分的“自己的游戏性能控制器”：

1. 识别目标游戏在前台；
2. 用临时 root 的权限写内核频点/调度接口，控制 CPU 上限、WALT boost、GLThread 亲和性；
3. 根据温度和帧间隔决定升/降频或恢复；
4. 退出游戏/高温时恢复默认值；
5. 保留原厂内核和系统热保护。

### 非目标（明确不做）

- **不**反编译 GOS 后重打包、重签、安装成系统 GOS。
- **不**解锁 bootloader，不刷改 boot/内核/ROM。
- **不**修改系统 GOS 的 APK、签名、SELinux 域或平台权限。
- **不**尝试获取 Samsung 平台签名私钥。
- **不**把原版 GOS 的全部 feature（GFI、SIOP、GameSDK、GameManagerService 绑定等）一比一复刻；只做我们需要的调度/调频闭环。
- **不**改 GOS 的数据库；DB 仅作只读查询和经验来源。
- **不**追求跨重启持久化。临时 root 存活一次开机，重启后需重新操作。

---

## 2. 为什么这个方案可行

已确认的设备事实（来自本仓库前几份文档与真机只读检查）：

- S24U 的 e3q 内核不是主线 schedutil/EAS，而是：
  - `CONFIG_SCHED_WALT=m`（governor 名叫 `walt`）
  - `CONFIG_UCLAMP_TASK=y` / `CONFIG_UCLAMP_TASK_GROUP=y`
  - `CONFIG_SCHED_POWER_OPTIMIZE=y`
  - Samsung `cpufreq_limit`（CFLM）节点在 `/sys/devices/system/cpu/cpufreq_limit/`
- GOS 4.4.00.30 的 `libipm.so` 也引用同一组 CFLM 节点（`cpufreq_max_limit`、`cpufreq_min_limit`、`cpufreq_table`）、GPU 时钟节点和温度节点；`Ipm.setControllerMax(ControllerType.CPU_MAX/GPU_MAX, …)` 是其入口之一。
- GOS 的 `DevicePolicies.java` 里有 e3q 专用表（普通模式 allowed CPU_MAX 默认 1.1328GHz，Labs 1.3632GHz，GPU 231MHz 等；`addDefault` 两个 `OptionalLong` 的 min/max 顺序还没确认，只能当“allowed 默认参数”看）。
- 手机上的实际 GOS 状态（`dumpsys gamemanager` 导出的 `gos-db.db`）：
  - 两个三国志包 `com.aligames.sgzzlb` / `com.aligames.sgzzlb.aligames` 都是 `categoryCode=game`
  - `appliedDss=75.0`，`allowMoreHeatValue=0`，`ipmPolicy=null`，`siopModePolicy=null`
  - `allow_more_heat_value` 当前为 `0`；GameManager dump 的 Feature state 只有 `IPM: forcibly_enabled`（非 inherited 项）
- RootMyS24（截至 2026-12-19 main）把 `S9280ZHS6EZJ1` 列为**已实测**；路径为 CVE-2026-98260 + KernelSU 3.2.5，每次重启重新获得，不写 boot。
- 自己签名的 APK 能正常打包/签名，但**不能**覆盖系统 GOS：`INSTALL_FAILED_UPDATE_INCOMPATIBLE`；换包名也会因为失去平台签名、`platform_app_36` SELinux 域和 30 条安装权限而不能当 GOS 用。
- jadx 导出的 Gradle 工程不能直接编译（9-patch/资源/依赖都需大修）；反编译只适合做参考，不是现成 APP 源码。`libipm.so` 的 C++ 只有字符串/符号级认识。

**所以可行的组合是：** 临时 root 给权限，我们自己的程序写 `cpufreq_limit`/WALT/affinity；GOS 源码提供接口名、数值、字段和语义，省去从零逆向。

---

## 3. 总体架构

```text
┌──────────────────────────────┐
│  Root 引导（每次开机手动）       │
│  RootMyS24 → CVE-2026-98260   │
│  → KernelSU 3.2.5 临时 root   │
└──────────────┬───────────────┘
               │ su
┌──────────────▼───────────────┐
│  自己的控制器 App（普通签名）     │
│  - 检测前台游戏 / 屏幕状态        │
│  - 读取温度、帧间隔、当前 cap      │
│  - 状态机：IDLE → ACTIVE → RESTORE │
│  - 阈值/调频策略（我们自己的逻辑）   │
└──────────────┬───────────────┘
               │ 写 sysfs / proc、调 taskset
┌──────────────▼───────────────┐
│  内核现有接口（原厂保留）          │
│  cpufreq_limit / WALT sched_boost │
│  GLThread affinity / 温度节点       │
└──────────────────────────────┘
```

GOS 原版是否 `pm disable-user`：**在要验证我们控制器时建议停掉它**，避免 GOS 和我们的做法同时改同一组 cap。是否长期停用后面单独测；`pm disable-user` 可能被系统重新启用，需要看状态。

### 3.1 为什么用 root 写内核节点就不需要 GOS 的签名

`su` 写 `/sys/...` 时用的是 root 的权限和 KernelSU 的 SELinux 域，和安装包的签名无关。我们的 APK 只是“发命令的 UI/守护进程”，不依赖 `platform_app_36`、`WRITE_SECURE_SETTINGS`、`MANAGE_GAME_MODE` 等 GOS 平台权限。系统热管理依然生效，任何 thermal client 仍可按自己的策略压低频率——我们不覆盖它。

---

## 4. 从反编译 GOS 拿来什么

| 可复用/参考的东西 | GOS 4.4.00.30 中位置 | 我们怎么用 |
|---|---|---|
| 控制面/节点名 | `ipm/Ipm.java`、`strings-libipm.txt` | 直接用这些路径读写 sysfs；不靠猜 |
| e3q allowed frequency 表 | `ipm/DevicePolicies.java` 的 4 处 `e3q` | 当初始阈值/数值参考；注意 `addDefault` 参数顺序未确认，先自己实测 |
| ControllerType 枚举 | `ipm/ControllerType.java` | CPU_MAX/CPU_MIN/GPU_MAX/CPU_CLUSTER* 等命名对照 |
| 温控/Profile 概念 | `DevicePolicies`、`Policy` | 决定阈值和降频档位；先自己测，不照搬 |
| Labs 开关语义 | `ipm/Labs.java`、`Ipm.startNative()` | 验证 `allow_more_heat_value` 与 Labs 配置关系 |
| 数据库字段语义 | `GosDatabase_Impl`、实际 gos-db.db | 只读看 `allowMoreHeatValue`、`appliedDss`、`ipmPolicy` 等 |
| 调试命令名 | `ipm/CommonUtil.java` | 当“GOS 会想看/想改什么指标”的 checklist；不是我们的执行入口 |
| DSS | `feature/dss/a.java` | 确认 `DSS 0.75 = Dynamic Surface Scaling`，避免误解为时钟 |

**不直接复用的：**

- 整份 jadx 工程（不可直接编译，依赖/资源缺）；
- `libipm.so` 的完整决策模型（C++ 未反编译，字符串只能确认它控制什么）；
- GOS 的 `GosService` / `GosSystemService` / Binder 身份 / GameManagerService 绑定 / 平台签名权限；
- GOS 的 GameManager 回调、GameSDK 集成、GFI/SIOP 等完整 feature；
- 任何三星私有代码/资源原样打包。我们写的是自己的小控制器；GOS 只作研究和参考（尤其别把 GOS 的 APK/资源打进自己的产物）。

---

## 5. 最小实现（v0）

先不要写“完整 GOS”。第一版只验证一条最小链路：

```text
检测到 com.aligames.sgzzlb.aligames 在前台
  → 确认当前 root 可用
  → 保存 cpufreq_max_limit 原值
  → 写 cpuinfo_max_freq（本机 CPU7 3,398,400 kHz）到 cpufreq_max_limit
  → 每秒读温度；温度 ≥ 阈值时停止加压并恢复
  → 退出游戏/锁屏/切换 App 时 echo -1 释放
```

重要约定：

- 不直接写 `scaling_max_freq` 当主控制面；先走 `/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit`，因为 GOS 的 IPM 用的就是它，Samsung CFLM 会自己映射到 per-cluster 的 freq QoS。
- 写入前读 `cpu7/cpufreq/cpuinfo_max_freq`，不写死数值；建议先用 3,398,400 kHz（文档实测值）作候选。
- 恢复用 `-1`（CFLM 的 `LIMIT_RELEASE`），退出/异常都要恢复；失败就 `adb reboot`，重启会清掉临时 root 和我们的写入状态。
- 第一版只改 **一个变量**：CPU cap。`sched_boost`、线程亲和性、GPU 都不在 v0。
- 临时 root 每次开机手动跑 RootMyS24；root 后先只读确认节点存在、当前值、是否可写，再动。
- 控制 App 用普通签名即可；它通过 `su` 执行命令，或用 libsu 启动 root 服务。

### 5.1 建议的本地配置结构（v0）

```json
{
  "packages": ["com.aligames.sgzzlb.aligames", "com.aligames.sgzzlb"],
  "poll_ms": 1000,
  "cpu_max_limit_khz": 3398400,
  "temperature_stop_c": 43,
  "restore_on_exit": true,
  "sched_boost": 0,
  "glthread_affinity": null
}
```

这些默认值只是起点；尤其温度阈值不能照抄（先记录本机 A/B 的温度曲线，再看是否要设 43°C 或更低）。

---

## 6. 实施阶段与验收

### Phase 0：只读准备（不做任何写）

- 确认 build `S9280ZHS6EZJ1`、kernel 6.1.162、bootloader locked；
- 停 GOS 之前先保存现在的 GOS 设置/DB：`adb exec-out dumpsys gamemanager > gm.dump`，再 `python3 docs/extract_gos_db.py gm.dump -o gosdb`；
- 确认 `allow_more_heat_value=0`（`settings get secure allow_more_heat_value`）；
- 记录 CPU 节点原值：`cpuinfo_max_freq`、`scaling_max_freq`、`scaling_governor`、`/proc/sys/kernel/sched_boost`（root 后读）、`cpufreq_limit/*`；
- 基线 90 秒帧间隔 / 温度 / `GLThread` 时间。

### Phase 1：Root 冒烟测试

- 用 RootMyS24 对 exact build 获取临时 root（98260 + KernelSU 3.2.5，**不要点管理器安装/刷入**）；
- root 后只读确认 `/sys/devices/system/cpu/cpufreq_limit/` 可见、可读、可写；先备份原值；
- 不改 GOS 数据、不装模块。失败就完整重启再试；按 RootMyS24 的“一次开机只跑一次”规则。

### Phase 2：控制器 v0（单变量 A/B）

- 只停 GOS 对照：`pm disable-user --user 0 com.samsung.android.game.gos`，检查 `enabled=`、`pidof`、重启后是否复生（未验证）；
- v0 仅改 CPU cap：禁用 GOS → cap 提到 3.3984GHz → 90s 采样 → 恢复 `-1`；
- 对照组：GOS 原样、GOS 停用、GOS 停用+cap；
- 验收：帧间隔 p95/p99/max、`cpu7` cap 是否保持、温度、GLThread 平均单帧、是否重启/掉帧。

### Phase 3：再逐个加变量

1. `sched_boost`（1 = FULL_THROTTLE_BOOST，测完回 0）
2. GLThread 亲和性（cpu2–4、cpu7、cpu2–7 各测一轮）
3. 只有当 cap 被 GOS 覆盖或 `sched_boost` 有收益时才做这些；一次只变一个。

### Phase 4：产品化（可选）

- 自己的 APK/服务：识别游戏、状态机、温度守护、恢复；
- 界面：当前游戏、当前 cap、温度、是否 root；
- 日志：本地 CSV，方便回到原诊断脚本对照；
- 后续再考虑更复杂策略（温控曲线、per-cluster、DSS）；不要为了“像 GOS”而全搬。

---

## 7. 风险与回滚

- **临时 root 是概率性内核 exploit**：可能卡死/重启；按 RootMyS24 的规则：失败或不确定就完整重启，不要在同一开机连续重试。
- **root 每次开机重新拿**：重启后控制器不会自己回来；不要点 KernelSU 的“安装”来求持久化。
- **GOS 可能被系统重新启用**：`pm disable-user` 是否持久要验证；不持久就先接受，别改系统文件。
- **写错 CFLM 可能降频/耗电/发热**：只使用本机读到的硬件上限，不超上限；设温度阈值，超温立即 `echo -1` 恢复；发热异常就重启。
- **不要写 GOS DB**：只读分析；DB 写入会被同步覆盖，且可能触发未知状态。
- **不能覆盖系统 GOS**，也不应尝试绕过其签名校验；此方案完全不依赖它。
- **不会获得 GOS 的 platform 权限/SELinux 域**；不把这些作为目标，只使用 root 可用的内核接口。
- **回滚**：退出控制器 → `cpufreq_max_limit` 写 `-1`；`sched_boost` 写 `0`；`pm enable com.samsung.android.game.gos`；重启清除临时 root 和运行时状态。

---

## 8. 现在待验证的未知项

- `cpufreq_limit` 的 `cpufreq_max_limit` 写最高值后，有没有其他 client（热管理、三星 HAL）仍坚持 cap；如果被压回，谁在写？
- `pm disable-user` GOS 后，GOS 是否会自动复活？GameManager 是否还会重新拉起它？（S24U 未验证）
- S24U 的 `/proc/sys/kernel/sched_boost` 在临时 root 下是否可写、取值是否生效？
- `taskset` 在 Android 17 上有无；没有则需 NDK 小工具调用 `sched_setaffinity()`。
- 温度阈值/升降温策略需要真机数据；不要直接抄 e3q 表里的 39–40/44–45 当硬阈值。
- `addDefault`/`addSegment` 的两个 `OptionalLong` 顺序（min/max）未确认；数字只作参考，不叫硬上限。
- 控制器对帧间隔是否真的改善，需要 Phase 2 的 A/B；GLThread 22ms 的固定计算量不会因调度消失。

---

## 9. 一句话

**不要装魔改 GOS；临时 root + 自己的控制器 + GOS 反编译出的控制面/参数 = 目前最现实的“自己的 GOS”。**
