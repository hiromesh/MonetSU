# S24U 调度控制算法设计

## 1. 设计目标与控制对象

面向 Galaxy S24 Ultra（`SM-S9280` / `SM8650` / Android 17 / 内核 `6.1.162` / Qualcomm WALT / Samsung CFLM），围绕三个实测瓶颈构建正交的三层控制结构，每一项机制只对应一个明确问题：

| 机制 | 解决的实测问题 | 作用控制面 |
| --- | --- | --- |
| 非对称帧时间反馈 | 渲染线程单帧耗时逼近或超出预算导致的出帧不齐 | 关键线程 `uclamp.min`（以及突发 `sched_boost`） |
| 关键线程收敛与日常脉冲 | `GLThread` 在中核与超大核间频繁迁移；WALT 窗口升频滞后 | `sched_setaffinity`（受限于 `top-app` `cpuset`） |
| 单写者温度封顶 | GOS 并发压低 CPU 上限；高温阶段系统断崖降频 | GOS 启停与 Samsung CFLM `cpufreq_max_limit` |

高通 Adreno GPU 保持原生调频，避免强锁最低频引发休眠唤醒异常；仅在 GPU 忙碌度持续高位且关键 CPU 线程未饱和时放宽 GPU 上限。

## 2. 整体控制流程

```mermaid
flowchart LR
    Event["前台切换与息屏事件"] --> Mode{"当前场景"}
    Mode -->|"息屏"| Sleep["全部回滚并阻塞休眠"]
    Mode -->|"普通应用"| Pulse["短时 uclamp.min 脉冲后归零"]
    Mode -->|"目标游戏"| Gos["停用 GOS 并记录原状态"]
    Gos --> Probe["采样帧间隔、停顿时长、Top 8 线程利用率、温度"]
    Probe --> Guard{"温度或系统热状态越界"}
    Guard -->|"否"| Inner["内环：非对称误差调节 uclamp.min 与关键线程亲和性"]
    Guard -->|"是"| Outer["外环：撤除 boost 并平滑下调 CFLM 上限"]
    Inner --> Write["预打开文件描述符写入并周期回读校验"]
    Outer --> Write
    Write --> Probe
```

## 3. 核心算法

### 3.1 内环：带利用率门控的非对称帧时间反馈

每轮控制周期采集三个输入量：

- **有效帧间隔** $t_{\text{eff}}$：取最近一次实际帧间隔 $t_{\text{frame}}$ 与未提交停顿时长 $t_{\text{stall}} = t_{\text{now}} - t_{\text{last\_frame}}$ 的最大值，防止应用长时间卡在单帧时失去反馈。
- **目标帧周期** $T_{\text{target}}$：按目标帧率（30 / 60 / 90 / 120 帧）与允许裕度 `margin_fps` 计算，$T_{\text{target}} = \frac{1}{\text{fps}_{\text{target}} - \text{margin}}$。
- **关键线程最大利用率** $u_{\max}$：每 300 ms 采样目标进程耗时前 8 线程的 `/proc/<pid>/task/<tid>/stat`，得到最大单线程 CPU 利用率。

计算无量纲比例误差，天然统一不同帧率档位：

$$e = \frac{t_{\text{eff}}}{T_{\text{target}}} - 1$$

按以下四条分支更新关键线程的 `uclamp.min`（取值范围 `[0, 1024]`）：

1. **算力不足掉帧**（$e > 0$ 且 $u_{\max} \ge 0.55$，或 $e > 0.25$）：以较高增益 $k_{\text{up}}$ 快速上调 `uclamp.min`：
   $$\Delta u = k_{\text{up}} \cdot e$$
   同时在连续突发超时时叠加短时 `sched_boost = 1`，促使 WALT 立即迁移至高性能核心并抬升频率。
2. **等待型掉帧**（$e > 0$ 且 $u_{\max} < 0.55$ 且 $e \le 0.25$）：当前耗时主要停留在锁等待、IO 或网络上，维持当前 `uclamp.min`，避免无效升频发热。
3. **帧预算富余**（$e < 0$）：以较低增益 $k_{\text{down}}$（显著小于 $k_{\text{up}}$）保守回落 `uclamp.min`：
   $$\Delta u = k_{\text{down}} \cdot e$$
   同时在稳态下依据当前频率与 $u_{\max}$ 维持约 50% 目标利用率对应的弹性下限，防止过早降频产生微卡顿。
4. **死区保持**（$|e| \le \varepsilon$）：保持当前输出不变，消除临界波动引起的反复调频。

### 3.2 外环：双阈值温度回滞与 CFLM 单写者封顶

- **单写者互斥**：托管游戏前台期间记录 `com.samsung.android.game.gos` 原始启用状态并执行停用，退出后严格按原状态还原，确保 CFLM 上限由单一控制器写入。
- **常态放行**：在 `GAME_ACTIVE` 状态下释放 CFLM（允许达到硬件探测的最高频率上限），由内环 `uclamp.min` 决定实际运行频点；定期回读 `scaling_max_freq` 校验写入是否生效，若发现其他系统组件回写则记录告警并保留原文件权限不变。
- **高温收敛**：系统 `thermal_status > 0` 或最高关键传感器温度达到 `soft_limit_c` 时进入 `THERMAL_GUARD`：立刻撤除 `sched_boost` 与激进 `uclamp.min` 抬高，并按周期逐步下调 `cpufreq_max_limit`（每次下调一档频率表步进）。仅当 `thermal_status == 0` 且温度回落至 `resume_c` 以下（回滞差值至少 `1.0°C`）时恢复 `GAME_ACTIVE` 并逐步放开上限。

### 3.3 关键线程识别与亲和性收敛

- 每次重扫描目标进程内耗时排名前 8 的线程，结合线程命名特征（如 `GLThread`、`UnityMain`、`RenderThread`）以及亲和性掩码分布锁定 1–3 个关键渲染线程；若存在多种掩码，排除出现次数最多的默认全核掩码以识别应用主动倾斜的核心集合。
- 所有 `sched_setaffinity` 目标掩码必须先与当前进程 `top-app` 的 `cpuset` 取交集，确保调用合法且不触发 `EINVAL`。
- 关键线程在配置为自动或性能模式时移出能效小核，仅当持续跨集群迁移且单帧耗时逼近预算时进一步收敛至中大核或超大核；其余线程保留系统默认调度域，避免互相抢占。

### 3.4 日常交互脉冲与采样节拍自适应

- 非游戏应用切换至前台时，复用进程监听事件触发 300–450 ms 的轻度 `uclamp.min` 脉冲以抵消 WALT 窗口迁移滞后，超时自动归零；不启动长期驻留定时轮询。
- 游戏活跃态下依据帧误差动态调整循环节拍：稳态（$|e| \le \varepsilon$）使用 500 ms 节拍，出现掉帧或进入热保护过渡期缩短至 100 ms。
- 息屏或待机期间执行器完全阻塞等待控制通道唤醒，CPU 唤醒次数为零。

## 4. 状态流转与异常回滚

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> SCREEN_OFF: 息屏或锁屏
    SCREEN_OFF --> IDLE: 亮屏解锁
    IDLE --> LAUNCH_BOOST: 普通应用进入前台
    LAUNCH_BOOST --> IDLE: 脉冲窗口到期归零
    IDLE --> GAME_ACTIVE: 目标游戏进入前台
    LAUNCH_BOOST --> GAME_ACTIVE: 目标游戏进入前台
    GAME_ACTIVE --> THERMAL_GUARD: 达到 soft_limit_c 或 thermal_status 大于 0
    THERMAL_GUARD --> GAME_ACTIVE: 低于 resume_c 且 thermal_status 等于 0
    GAME_ACTIVE --> RESTORE: 离开前台、锁屏、进程退出或停用
    THERMAL_GUARD --> RESTORE: 离开前台、锁屏、进程退出或停用
    RESTORE --> IDLE: 全部节点与 GOS 还原完成
```

以下任一事件发生时，执行器立即按启动快照完成完整回滚：

- `cpufreq_max_limit` 写入 `-1` 释放用户空间限制。
- `/proc/sys/kernel/sched_boost` 归零。
- 已修改线程的 `uclamp.min`、`uclamp.max` 与 `sched_setaffinity` 掩码恢复原值。
- 由控制器停用的 `com.samsung.android.game.gos` 按进入前记录的状态还原。
