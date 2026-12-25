# S24U 调度控制算法设计

## 1. 设计目标与两条固定规则

面向 Galaxy S24 Ultra（`SM-S9280` / `SM8650` / Android 17 / 内核 `6.1.162` / Qualcomm WALT / Samsung CFLM），按包名是否在游戏名单内执行两套固定规则：

| 规则 | 触发条件 | 控制动作 |
| --- | --- | --- |
| 普通规则 | 包名不在游戏名单内 | 恢复 GOS 与节点限制，对前台进程施加 400 ms 的 `uclamp.min = 384` 启动脉冲后归零 |
| 游戏规则 | 包名在游戏名单内 | 停用 GOS 并记录原状态；运行非对称帧时间反馈、关键线程亲和性收敛与双阈值温度保护 |

两套规则的全部参数均为固定常量，配置持久化 `version = 2` 与 `game_policies` 映射（键为游戏包名，值为该游戏独立的核心策略，默认 `BIG_TWO_MID`）。高通 Adreno GPU 保持原生调频，避免强锁最低频引发休眠唤醒异常。

## 2. 整体控制流程

```mermaid
flowchart LR
    Event["前台切换与息屏事件"] --> Mode{"当前场景"}
    Mode -->|"息屏"| Sleep["全部回滚并阻塞休眠"]
    Mode -->|"普通应用"| Pulse["400 ms 脉冲 uclamp.min = 384 后归零"]
    Mode -->|"游戏名单内"| Gos["停用 GOS 并记录原状态"]
    Gos --> Probe["采样帧间隔、停顿时长、Top 8 线程利用率、温度"]
    Probe --> Guard{"温度或系统热状态越界"}
    Guard -->|"否"| Inner["内环：非对称误差调节 uclamp.min 与关键线程亲和性"]
    Guard -->|"是"| Outer["外环：撤除 boost 并平滑下调 CFLM 上限"]
    Inner --> Write["预打开文件描述符写入并周期回读校验"]
    Outer --> Write
    Write --> Probe
```

## 3. 固定常量

| 常量 | 数值 | 用途 |
| --- | --- | --- |
| `SCHED_NORMAL_BOOST_MS` | `400` ms | 普通应用进入前台后的脉冲时长 |
| `SCHED_NORMAL_BOOST_UCLAMP` | `384` | 普通应用脉冲期间的 `uclamp.min` |
| `SCHED_GAME_TARGET_FPS` | `60` | 游戏规则目标帧率 |
| `SCHED_GAME_MARGIN_FPS` | `1.5` | 目标帧率裕度（目标帧周期约 `17.09` ms） |
| `SCHED_GAME_SOFT_LIMIT_C` | `42.0` °C | 进入热保护的表皮温度阈值 |
| `SCHED_GAME_RESUME_C` | `39.0` °C | 退出热保护的表皮温度阈值 |
| `SCHED_GAME_THERMAL_STATUS_TRIGGER` | `2` | 触发热保护的系统热状态（`THERMAL_STATUS_MODERATE`） |
| `SCHED_GAME_CFLM_STEP_INTERVAL_MS` | `2000` ms | CFLM 上限升降档最小间隔 |
| `SCHED_GAME_CFLM_MIN_RATIO` | `0.55` | CFLM 上限允许下调的最低频率比例 |
| `SCHED_GAME_K_UP` | `450.0` | 算力不足时的升幅系数 |
| `SCHED_GAME_K_DOWN` | `60.0` | 帧预算富余时的回落系数 |
| `SCHED_GAME_DEADZONE` | `0.04` | 归一化误差死区 |
| `SCHED_GAME_MAX_UCLAMP_MIN` | `1024` | 游戏规则 `uclamp.min` 上界 |

## 4. 核心算法

### 4.1 内环：带利用率门控的非对称帧时间反馈

每轮控制周期采集三个输入量：

- **有效帧间隔** $t_{\text{eff}}$：取最近一次实际帧间隔 $t_{\text{frame}}$ 与未提交停顿时长 $t_{\text{stall}} = t_{\text{now}} - t_{\text{last\_frame}}$ 的最大值，防止应用长时间卡在单帧时失去反馈。
- **目标帧周期** $T_{\text{target}}$：按固定目标帧率 `60` 与裕度 `1.5` 计算，$T_{\text{target}} = \frac{1000}{60 - 1.5} \approx 17.09\text{ ms}$。
- **关键线程最大利用率** $u_{\max}$：每 300 ms 采样目标进程耗时前 8 线程的 `/proc/<pid>/task/<tid>/stat`，得到最大单线程 CPU 利用率。

计算无量纲比例误差：

$$e = \frac{t_{\text{eff}}}{T_{\text{target}}} - 1$$

按以下四条分支更新关键线程的 `uclamp.min`（取值范围 `[0, 1024]`）：

1. **算力不足掉帧**（$e > 0.04$ 且 $u_{\max} \ge 0.55$，或 $e > 0.25$）：以 `450.0` 系数快速上调 `uclamp.min`；连续两次超时且 $e > 0.15$ 时叠加 `sched_boost = 1`。
2. **等待型掉帧**（$e > 0.04$ 且 $u_{\max} < 0.55$ 且 $e \le 0.25$）：耗时主要停留在锁等待、IO 或网络上，维持当前 `uclamp.min`，避免无效升频发热。
3. **帧预算富余**（$e < -0.04$）：以 `60.0` 系数保守回落 `uclamp.min`，并撤除 `sched_boost`。
4. **死区保持**（$|e| \le 0.04$）：保持当前输出不变，消除临界波动。

### 4.2 外环：双阈值温度回滞与 CFLM 单写者封顶

- **单写者互斥**：游戏前台期间记录 `com.samsung.android.game.gos` 原始启用状态并执行停用，退出后按原状态还原，确保 CFLM 上限由单一控制器写入。
- **常态放行**：在 `GAME_ACTIVE` 状态下释放 CFLM（写入 `-1`），定期回读校验写入结果。
- **高温收敛**：系统 `thermal_status >= 2`（`MODERATE`）或表皮温度（`TYPE_SKIN`）达到 `42.0°C` 时进入 `THERMAL_GUARD`：撤除 `sched_boost`（按进入前读取的原值还原），将 `uclamp.min` 限制至 `614` 并逐拍回落，同时每隔 `2000 ms` 最多下调一档 `cpufreq_max_limit`，最低不低于最高频的 `55%`。仅当 `thermal_status < 2` 且表皮温度回落至 `39.0°C` 以下时恢复 `GAME_ACTIVE`，并按 `2000 ms` 间隔逐档放开上限。

### 4.3 系统事件源

- **亮屏与息屏**：通过 `IDisplayManagerCallback` 监听显示事件，触发时查询 `IPowerManager.isInteractive()`，同步执行恢复或回滚。
- **热状态与表皮温度**：通过 `IThermalService` 注册 `IThermalStatusListener` 监听系统热状态变化，并在游戏前台期间每秒读取 `TYPE_SKIN` 温度；原生执行程序仅读取包含 `skin` / `SKIN` 的温度节点，不混入 CPU 结温传感器。
- **前台游戏帧耗时**：仅在亮屏且游戏活跃期间每 250 ms 采集 `dumpsys SurfaceFlinger --latency`（优先 `SurfaceView[...](BLAST)` 图层），对新增帧间隔取上四分位值上报；无新帧时不上报样本，由原生执行程序累计停顿时长。

### 4.4 关键线程识别与亲和性收敛

- 每次重扫描目标进程内耗时排名前 8 的线程，结合线程命名特征（如 `GLThread`、`UnityMain`、`RenderThread`、`GameThread`、`RHIThread`）以及亲和性掩码分布锁定 1–3 个关键渲染线程；排除出现次数最多的默认全核掩码以识别倾斜的核心集合。
- 游戏规则按包名独立选择以下四套关键线程核心策略（在管理界面点击对应游戏即可切换并实时下发）：
  - `PRIME_TWO_MID`（超大核 + 2 中核）：第 1 个关键线程绑定 `prime_mask`（S24U 为 `cpu7` / `0x80`），其余最多 2 个绑定 `mid_mask`（`cpu5-6` / `0x60`）。
  - `BIG_TWO_MID`（大核 + 2 中核，默认）：第 1 个关键线程绑定 `big_mask`（`cpu2-4` / `0x1c`），其余最多 2 个绑定 `mid_mask`（`cpu5-6` / `0x60`）。
  - `PRIME_TWO_BIG`（超大核 + 2 大核）：第 1 个关键线程绑定 `prime_mask`（`cpu7` / `0x80`），其余最多 2 个绑定 `big_mask`（`cpu2-4` / `0x1c`）。
  - `ALL_BIG`（全部大核）：全部已识别关键线程均绑定 `big_mask`（`cpu2-4` / `0x1c`）。
- 若首选集群与 `top-app` 集合交集为空，依次退回至备选高性能集群与 `top_app_mask & ~little_mask`。
- 所有 `sched_setaffinity` 目标掩码必须先与当前进程 `top-app` 的 `cpuset` 取交集，确保调用合法且不触发 `EINVAL`。

### 4.5 脉冲与采样节拍

- 普通应用切入前台时施加 400 ms 的 `uclamp.min = 384` 脉冲，到期自动归零。
- 游戏规则在稳态（$|e| \le 0.04$）或无帧样本时使用 500 ms 节拍；出现掉帧或进入 `THERMAL_GUARD` 时缩短至 100 ms。
- 息屏或待机期间执行器完全阻塞等待控制通道唤醒，CPU 唤醒次数为零。

## 5. 状态流转与异常回滚

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> SCREEN_OFF: 息屏或锁屏
    SCREEN_OFF --> IDLE: 亮屏解锁
    IDLE --> LAUNCH_BOOST: 普通应用进入前台
    LAUNCH_BOOST --> IDLE: 400 ms 到期归零
    IDLE --> GAME_ACTIVE: 游戏进入前台
    LAUNCH_BOOST --> GAME_ACTIVE: 游戏进入前台
    GAME_ACTIVE --> THERMAL_GUARD: 达到 42.0°C 或 thermal_status >= 2
    THERMAL_GUARD --> GAME_ACTIVE: 低于 39.0°C 且 thermal_status < 2
    GAME_ACTIVE --> RESTORE: 离开前台、锁屏或进程退出
    THERMAL_GUARD --> RESTORE: 离开前台、锁屏或进程退出
    RESTORE --> IDLE: 全部节点与 GOS 还原完成
```

以下任一事件发生时，执行器立即按启动快照完成完整回滚：

- `cpufreq_max_limit` 写入 `-1` 释放用户空间限制。
- `/proc/sys/walt/sched_boost`（兼容旧内核 `/proc/sys/kernel/sched_boost`）归零。
- 已修改线程的 `uclamp.min`、`uclamp.max` 与 `sched_setaffinity` 掩码恢复原值。
- 由控制器停用的 `com.samsung.android.game.gos` 按进入前记录的状态还原。
