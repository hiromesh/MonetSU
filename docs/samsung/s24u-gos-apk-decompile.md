# 三星 GOS 4.4.00.30 APK 反编译记录

- 日期：2026-12-22
- APK：**Samsung Game Optimizing Service 4.4.00.30**，与诊断文档里的 SM-S9280 同版本
- 来源：[APKMirror 的 GOS 页面](https://www.apkmirror.com/apk/samsung-electronics-co-ltd/game-optimizing-service/)（4.4.00.30，2026-11-27 上传）
- SHA-256：`9ea4a8f371293d9e10f569745b9e6a86f25c1b70bce5e663d363a8ab62373073`
- 本地 APK：[com.samsung.android.game.gos_4.4.00.30.apk](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-4.4.00.30/com.samsung.android.game.gos_4.4.00.30.apk)（在 `.artifacts/` 下，未进 git）
- 注：初版从这里拿 APKMirror 的包；后来连上 S24U 做了逐条目比对：手机系统 APK 整体 SHA-256 是 `e0827915...d91f90`，与 APKMirror 的 `9ea4a8f3...73073` 不同，但 `classes.dex`、`resources.arsc`、`libipm.so`、`categoryInfo.db`、`AndroidManifest.xml` 的 SHA-256 全部相同，只有 `SEC-INF/buildinfo.xml` 和签名文件不同。详见下面的“验证状态”与 [s24u-gos-rebuild-verification.md](./s24u-gos-rebuild-verification.md)。

这次不是只 `strings` 了：已经用 **jadx 1.5.7** 完整反编译成 Java，并保留资源、Manifest、DEX 和 native 字符串。

---

## 0. 反编译结果

- 工具：jadx 1.5.7，JDK 用 Android Studio 自带 JBR。
- jadx 处理 1346 个类；输出 **1576 个 Java 文件**、约 19 MB；其中 **`com.samsung.android.game.gos` 下有 379 个 Java 文件**。
- 反编译目录：[jadx-src/sources](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-4.4.00.30/jadx-src/sources)
- jadx 退出码 3、报 4 次错误；详细日志列出两个失败方法：`androidx.coordinatorlayout.widget.CoordinatorLayout.t():void`（AndroidX UI 库）和 `com.google.gson.internal.bind.ReflectiveTypeAdapterFactory.a(...)`（Gson 库）。**两个都是第三方库，没有 GOS 自身类反编译失败**。GOS 代码可以正常读；jadx 生成的变量名如 `j2`、`f3844a` 不是三星原始命名。
- 自带 3.1 MB 的 `lib/arm64-v8a/libipm.so`，没有包含在 Java 里；下面对它的结论是**字符串/符号级**，不是把它完整反编译成 C++。
- App 的类名本身保留得很好：`ipm`、`feature`、`endpoint`、`data` 等包结构都在；很多辅助类仍被混淆成 `p036v0`、`A0.a.c` 之类。

复现命令、hash 和文件说明见 [artifact README](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-4.4.00.30/README.md)。

### 验证状态（补做）

| 检查 | 结果 |
|---|---|
| ZIP 完整性 `unzip -tq` | No errors |
| `apksigner verify --verbose --print-certs` | **Verifies**；APK Signature Scheme **v3**，1 signer |
| 签名证书 | `CN=Samsung Cert, OU=DMC, O=Samsung Corporation`，EMAIL `android.os@samsung.com`；证书 SHA-256 `34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42` |
| 与系统 GOS 证书对照 | 从当前 S21U 的 `/system/priv-app/GameOptimizingService/GameOptimizingService.apk` 拉出 4.0.00.39，`apksigner` 证书 SHA-256 **完全相同** |
| APK 元数据 | `versionName=4.4.00.30`，`versionCode=440000030`，minSdk 33，targetSdk 36，compileSdk 35 |
| S24U 设备端字节比对 | **已做（后补）**：S24U 系统 APK 整体 SHA-256 是 `e0827915...d91f90`，和 APKMirror 的 `9ea4a8f3...73073` 不同；逐 ZIP 条目比只有 `SEC-INF/buildinfo.xml`、`META-INF/CERT.SF`、`CERT.RSA`、`MANIFEST.MF` 四个不同。**`classes.dex`、`resources.arsc`、`libipm.so`、`categoryInfo.db`、`AndroidManifest.xml` 的 SHA-256 全部相同**，所以反编译的就是 S24U 上同一份代码/资源。 |
| 重新编译 / 安装验证 | **已尝试，失败**：jadx 导出的 Gradle 工程不能直接编译（98 个 `.9.png`、资源 enum/flag、缺依赖）；apktool 回编 + 本地签名成功，但 `adb install -r` 被 **`INSTALL_FAILED_UPDATE_INCOMPATIBLE`**（Samsung 签名不匹配）拒绝。详见 [s24u-gos-rebuild-verification.md](./s24u-gos-rebuild-verification.md)。 |

**所以：** 这是 Samsung 签名、ZIP 完整、版本号与 S24U 一致的 APK；逐条目比对确认代码/资源与 S24U 系统 APK 相同（只有 buildinfo 与签名文件不同）。**仍未通过 jadx Java 重编译，也没有在设备上运行验证过这些反编译结论。** S24U 上拉包与签名对照的命令：

```bash
GOS=$(adb shell pm path com.samsung.android.game.gos | sed 's/^package://')
adb pull "$GOS" s24u-gos.apk
shasum -a 256 s24u-gos.apk   # 与 9ea4a8f3... 对照；该机是 e0827915...
apksigner verify --print-certs s24u-gos.apk
```

---

## 1. 先说结论

1. **GOS 的反编译是成功的，它不是“完全看不懂的二进制”。** Java 控制层保留了很清楚的模块结构，连 SPA（GOS 内部的性能自适应代号）测试 API、e3q（S24U）专用频点表、数据库表结构都能读出来。
2. **GOS 在 Java 层通过 `Ipm.setControllerMax(ControllerType.CPU_MAX, ...)` / `GPU_MAX` 一类方法下 CPU/GPU 控制，最终由 native `libipm.so` 处理。** native 字符串里就是 `/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit`、`/sys/power/cpufreq_max_limit`、`gpu_max_clock`、`thermal_zone` 等路径。它是真的在改 CPU/GPU 上限。
3. **Game Booster 的 “Alternate game performance management” 开关，在代码里就是一个 Secure Settings 浮点数：`allow_more_heat_value`。**
   - `Labs.isEnabled()`：`Settings.Secure.getFloat(..., "allow_more_heat_value", 0.0f) > 0`；
   - `Ipm.startNative()`：开启 Labs 后切到 `mLabsAllowedFrequencySettings`、`mLabsDefaultIntelConfig` 和 Labs ProfileShape。
   - 所以你可以直接 `settings get secure allow_more_heat_value` 验证 Game Booster 的开关有没有写进去。
4. **e3q 的 GOS 策略表写死在 APK 里。** `DevicePolicies.java` 给 `e3q` 塞了专用 allowed-frequency 和 ProfileShape：
   - 普通模式默认 `CPU_MAX 1,132,800,000 Hz`、`GPU_MAX 231,000,000 Hz`；
   - 39–40°C 段 `CPU_MAX 1,017,600,000 Hz`；
   - **Labs 模式**默认 `CPU_MAX 1,363,200,000 Hz`，44–45°C 段 `CPU_MAX 1,017,600,000 Hz`，`GPU_MAX` 仍是 231 MHz。
   - 这解释了你实测 GPU 大多数时间在 231 MHz；但**这张表是 GOS 自己的 allowed/默认调频表，不等于最终唯一的上限**，服务端策略、目标温度、Profile、thermal 和 Samsung HAL 都还会叠上去。即便如此，“开 Labs 后 GOS 里 e3q 的 CPU_MAX allowed 默认值变高”在代码里是明明白白的。
5. **DSS 的全称找到了：Dynamic Surface Scaling（动态表面缩放）。** `feature.dss` 最终调用 `SemPackageConfiguration.setDynamicSurfaceScaling(x / 100f)`。你看到的 `DSS 0.7500` 就是 75% 的渲染缩放（和 1080×2340 → 1440×3120 的 0.75 对得上）。它确实不是帧率数值。
6. **GOS 确实有一个能改大量参数的后门式内部 API，但普通 ADB 用不了。** 导出的 `GosSystemService` 里有 `spa_commands`、`show_test_activity`、`test_features`、`get_global_data`、`get_encoded_database`；它先做 caller 签名/UID 检查：
   - UID 1000（system）或 5010（intelligenceservice），或
   - 平台签名/三星签名/与 GOS 留存签名一致的 App，或
   - `Build.TYPE == eng/userdebug` 的调试放行。
   普通 `adb shell` 的 UID 2000 不在名单；`TestActivity` 自己也是 `exported=false`，且 `onCreate()` 还要求 `TestDataManager` 的进程内 test-mode 为 true。**所以不是“`am start` 一个隐藏 Activity 就能关 GOS”的程度。**
7. **没有找到叫 `gos_enabled` 的普通开关设置。** 那个字符串只是 GOS 内部的事件标签；GOS 的 feature 状态在 Room DB `gos-db.db` 的 `FeatureFlag` / `GlobalFeatureFlag` 表里（`GlobalSettings.setIpmEnabled()` 最终写的就是名为 `ipm` 的 feature flag）。想彻底停 GOS，`pm disable-user` 包本身仍然是最直接的外部手段；想只停 IPM 不是一条 settings 命令，真正改 feature flag/DB 是 root 级高风险路径。**不过读取 DB 不用 root**：S21U 上已验证 `dumpsys gamemanager` 自带 Base64(zlib(ZIP)) 的 `gos-db.db`，见 [S21U 只读检查](./s21u-gos-observation.md)。
8. **这次检查没有看到“关了 GOS 就全局放开”的暗门。** `Ipm` 有大量 `set_controller_max` 之类的测试命令，但都被上面那个签名检查挡着；正常路径下就是按 mode / temperature / 帧时间不断重新设控制器上限。**GOS 不是只写一次上限，而是持续闭环控制**——这就是为什么单写一次 `scaling_max_freq` 很可能被覆盖。

---

## 2. 反编译目录怎么找

主入口：

```text
.artifacts/gos-4.4.00.30/
├── com.samsung.android.game.gos_4.4.00.30.apk
├── README.md
├── jadx.log
├── manifest.xmltree.txt
├── dexdump.txt
├── strings-classes.txt
├── strings-libipm.txt
└── jadx-src/
    ├── sources/com/samsung/android/game/gos/...
    └── resources/AndroidManifest.xml, res/...
```

最相关源码：

| 想看什么 | 文件（相对 `jadx-src/sources/com/samsung/android/game/gos/`） |
|---|---|
| 所有 GOS feature 怎么注册 | `controller/f.java` |
| IPM 顶层控制 | `ipm/Ipm.java` |
| 能力接口/JNI 封装 | `ipm/IpmJava.java`、`ipm/IpmWrapJNI.java` |
| Labs 开关实际读什么 | `ipm/Labs.java` |
| e3q 的内置频点/温控/Profile 表 | `ipm/DevicePolicies.java` |
| CPU/GPU 上限设置方法 | `ipm/Ipm.java` 的 `setControllerMax()` / `setControllerMin()`，`ipm/ControllerType.java` |
| SPA 测试命令 | `ipm/CommonUtil.java`（`processSpaCommands`、`processSpaSetCommands`） |
| DSS | `feature/dss/a.java`、`feature/dss/b.java` |
| GOS IPM 功能本体 | `feature/ipm/h.java`、`feature/ipm/j.java`、`feature/ipm/c.java` |
| 哪些 Binder/服务暴露 | `endpoint/GosSystemService.java`、`endpoint/GosService.java`、`endpoint/a.java` |
| 权限闸门 | `endpoint/a.java` 的 `b()`、`util/j.java` 的 `e()` |
| 数据库表 | `data/database/GosDatabase_Impl.java`（大字符串建表语句）、`data/database/GosDatabase.java` |

---

## 3. 源码证据

### 3.1 Feature 注册：IPM 是 GOS 的主要性能控制器之一

`controller/f.java` 的 feature map 里直接有：

- `ipm` → `feature.ipm.j`（IPM/SPA、自适应频率、温控）
- `gfi`、`dfs`（分辨率/滤波相关）
- `siop_mode`、`dss`（动态表面缩放）、`vrr`
- `resumeboost`、`touchboost`、`cmhstop`、`clearbgprocess`、`tsp`、`gamepad`、`dwd` 等

这说明 GOS 不只是“一个 throttle 开关”，而是把显示缩放、帧率、触控、后台清理、CPU/GPU 控制都并排放在一个 feature registry 里。

### 3.2 Labs 开关：`allow_more_heat_value`

`ipm/Labs.java`：

```java
public Optional<Float> getExtraAllowedTemperature() {
    float f = Settings.Secure.getFloat(
        this.mContentResolver, "allow_more_heat_value", 0.0f
    ) / 10.0f;
    return f != 0.0f ? Optional.of(Float.valueOf(f)) : Optional.empty();
}

public boolean isEnabled() {
    return getExtraAllowedTemperature().isPresent();
}
```

`ipm/Ipm.java` 的 `startNative()`（约 895 行起）选择了它：

```java
boolean zIsEnabled = this.mLabs.isEnabled();
String str = zIsEnabled ? this.mLabsDefaultIntelConfig : this.mDefaultIntelConfig;
...
allowedFrequencySettings = this.mLabs.isEnabled()
    ? this.mLabsAllowedFrequencySettings
    : this.mAllowedFrequencySettings;
...
mapProfileProfileShape = ...
    ? (zIsEnabled ? this.mLabsProfileShapes : this.mProfileShapes)
```

所以“替代游戏性能管理”不是虚的：它同时换了 allowed frequency 表、intel config 和 profile shapes，并把额外允许温度传进 native。

- 检查：`adb shell settings get secure allow_more_heat_value`
- 值 `0` / 空 → Labs 非启用；> 0 → 启用，额外温度值是 `值 / 10.0`。
- Game Booster 的 UI 改变这个 Secure 设置；代码里能看到这些历史值还会被写到 `allow_more_heat_history` 供诊断。
- **不要随手把任意值写进去**：合法范围看起来是设备配置/服务给的，`value` 还参与 native 的温控计算。要复制 UI 开关，先读出切换前后的两个值再比较。

### 3.3 e3q 专用策略表：数字确实是给 S24U 的

`ipm/DevicePolicies.java` 里 `e3q` 出现 4 次（就是 S24 Ultra 的设备代号）。普通模式：

```java
AllowedFrequencySettings allowedFrequencySettings4 = new AllowedFrequencySettings();
allowedFrequencySettings4.addDefault(controllerType2, OptionalLong.of(1132800000L), ...); // CPU_MAX
allowedFrequencySettings4.addSegment(controllerType2, 39.0f, 40.0f,
    OptionalLong.of(1017600000L), ...);
allowedFrequencySettings4.addDefault(controllerType, OptionalLong.of(231000000L), ...); // GPU_MAX
map.put("e3q", allowedFrequencySettings4); // 还有 e1q/e2q/q6q...
```

Labs 表（同文件 167–176 行）：

```java
allowedFrequencySettings.addDefault(controllerType, OptionalLong.of(1363200000L), ...); // CPU_MAX
allowedFrequencySettings.addSegment(controllerType, 44.0f, 45.0f,
    OptionalLong.of(1017600000L), ...);
allowedFrequencySettings.addDefault(controllerType2, OptionalLong.of(231000000L), ...); // GPU_MAX
deviceAllowedFrequencySettings.put("e3q", allowedFrequencySettings);
```

解读限制：

- `addDefault(ControllerType, OptionalLong, OptionalLong)` / `addSegment(..., OptionalLong, OptionalLong)` 这两个 `OptionalLong` 哪个是 min、哪个是 max，未从 JNI 签名里确认；上面只传了第一个（第二个是 `empty()`）。所以这里叫它 **allowed 默认参数**，不直接叫“硬上限”。
- 这是 GOS **内置的 allowed-frequency 默认配置**；`Ipm` 还会按 `ProfileShape`、目标温度、帧时间、服务端下发的 policy 实时调整。所以不能把 1.1328 / 1.3632 GHz 直接当你在 sysfs 里当前看到的 `scaling_max_freq`。
- 它至少能证明：**e3q 在 GOS 里有独立调频表；开 Labs 会把 e3q 的 CPU_MAX allowed 默认值提高 20.3%（1.1328→1.3632 GHz），温度分段也从 39–40°C 挪到 44–45°C。** GPU 默认值两者都是 231 MHz，这与你实测的 GPU 大多数 231 MHz 完全对上。

### 3.4 Java → native：CPU/GPU 上限怎么下

`ipm/ControllerType.java` 的枚举包含：

```
CPU_MAX, CPU_MIN, GPU_MAX, GPU_MIN, CORE_MAX, CORE_MIN,
BUS_MAX, BUS_MIN, RESOLUTION, QUALITY,
CPU_ALPHA, GPU_ALPHA, ...,
CPU_CLUSTER0_MAX ... CPU_CLUSTER3_MIN
```

`ipm/Ipm.java`：

```java
public void setControllerMax(ControllerType controllerType, Long l2) {
    ...
    this.mIpm.setControllerMax(controllerType, l2.longValue() * jGuessScaleFactor);
}
```

即 **有直接的 CPU_MAX / GPU_MAX 上限接口**。真正执行在 `IpmJava` 通过 JNI 调 `libipm.so`。`strings-libipm.txt` 里能看到：

```text
/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit
/sys/devices/system/cpu/cpufreq_limit/cpufreq_min_limit
/sys/devices/system/cpu/cpufreq_limit/cpufreq_table
/sys/power/cpufreq_max_limit
/sys/devices/system/cpu/cpu{}/cpufreq/scaling_governor
/sys/devices/system/cpu/cpu{}/cpufreq/scaling_max_freq
/sys/devices/system/cpu/cpu{}/cpufreq/stats/time_in_state
/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load
/sys/kernel/gpu/gpu_max_clock
/sys/kernel/gpu/gpu_min_clock
/sys/devices/virtual/thermal/thermal_zone*/temp
```

以及原生类/函数名：

```text
AllowedFrequencySettings
FrequencyTableSettings
CpuClusters::setMaxClockFrequency
CpuClusters::setMinClockFrequency
Gpu::...
TRANSACTION_acquireDVFSLock
TRANSACTION_acquireSiopMaxlock
thermal_limiter.cpp
frame_time_encoder.cpp
```

**这再次确认了上一份调研里的核心判断**：你看到的 cap 大概率就是这条链：`Ipm` 决策 → JNI → `cpufreq_limit` / Samsung DVFS → CPUFreq policy。只改 governor 或 hand-write 一次 `scaling_max_freq` 会和它打架。

`DevicePolicies.java` 之外，`ipm/Policy.java` 的键里还有 `cpuBottomFreq`、`minFreqGpu`、`targetLrpstMode`、`siopMode`、`defaultMode` 等。IPM 不是静态 cap，会按场景动态决策。

### 3.5 SPA 调试命令：能做的事很多，但入口被签名锁住

`CommonUtil.processSpaCommands()` 收到的 JSON 支持（在 `ipm/CommonUtil.java` 570 行往后）：

```text
set_ipm_mode                 set_ipm_force_mode
set_ipm_target_temperature   set_thread_control
set_controller_max           set_controller_min
set_enable_cpu_min_freq_control
set_enable_gpu_min_freq_control
set_enable_bus_freq / set_enable_bus_min_freq_control
set_target_fps / set_fixed_target_fps
set_thermal_control          set_custom_profile
set_profile / set_intel_mode
...
```

还有 `get`、`set_spa_capture_only`、`set_supertrain`、`set_verbose`、`set_fake_device_temperatures`、`set_frame_interpolation` 等。这个接口即使你想“把 GOS 从性能模式切到 ULTRA/强制覆盖温度目标/强制 CPU 上限”，技术上也有命令。

它挂在**导出**的 `GosSystemService`（binder `com.samsung.android.game.gos.IGosSystemService`）的 `requestOnlyForDumpOrTest` / `requestWithJsonNoReturn` 上：

```java
switch (str) {
    case "test_features": ...
    case "show_test_activity": ...
    case "get_global_data": ...
    case "spa_commands":
        return com.samsung.android.game.gos.feature.ipm.h.w(s0.a.a()).O(str2);
    case "get_encoded_database": ...
}
```

但前面一定先 `GosSystemService.this.b().first` 为 true。`endpoint/a.java` 的 `b()` 会检查：

- UID 1000 system、UID 5010 `android.uid.intelligenceservice`；
- 平台签名、Samsung 签名、或和 GOS 保存的签名相同；
- 调试绕过只在 `Build.TYPE` 为 `eng` 或 `userdebug` 时生效（`util/j.java` 的 `e()`）。

普通 ADB shell（UID 2000）和普通用户 App 都会被拒绝。Manifest 里 `TestActivity` 是 `exported=false`；它的 `onCreate()` 还检查 `com.samsung.android.game.gos.data.l.a()`（内存里的 test-mode），而它只能由上述受保护的 `GosSystemService.show_test_activity()` 设 true。

**结论：这个内部 API 值得知道它存在，不建议把它当“无 root 调 GOS”的入口。除非你真有 root 并愿意修改系统状态/调试属性，那已经是另一条高风险路径了。**

### 3.6 数据库：GOS 状态不是一个 Settings 开关，而是 Room DB

`GosDatabase` 的库名是 `gos-db.db`。建表语句（`data/database/GosDatabase_Impl.java`）能直接读到这些关键表：

- **`FeatureFlag`**：`name, pkgName, state, usingPkgValue, inheritedFlag, forcedFlag, enabledFlagByServer, enabledFlagByUser, enabled`
- **`GlobalFeatureFlag`**：`name, available, state, inheritedFlag, forcedFlag, enabledFlagByServer, enabledFlagByUser`
- **`Global`**：`performanceMode, defaultCpuLevel, defaultGpuLevel, eachModeDss, eachModeDfs, resolutionMode, customDss, ipmMode, ipmTargetPower, ipmTargetTemperature, ipmCpuBottomFreq, ipmFlag, siopMode, allowMoreHeatValue, ipmPolicy, siopModePolicy, ...`
- **`Package`**（每游戏）：`pkgName, categoryCode, performanceMode, eachModeDss, customDss, defaultCpuLevel, defaultGpuLevel, allowMoreHeatValue, shiftTemperature, ipmPolicy, cpuMaxLevel, gpuMaxLevel, siopModePolicy, customSiopMode, appliedDss, appliedCpuLevel, appliedGpuLevel, ...`
- **`GlobalFeatureFlag`、`Global`、`Package`** 都是普通 SQLite 表，字段名就是 GOS 内部用的 camelCase。

`GlobalSettings.setIpmEnabled(boolean)` 的实现（`feature/ipm/c.java`）是：

```java
this.f3812b.s("ipm", z2);
```

即写名为 `ipm` 的 feature flag。`data/dbhelper/f.java` 的 `n(String)` 会根据 flag 的 `enabled` 和状态决定该 feature 是否启用。**这里没有 `Settings.Global` 里的单一“gos_enabled”**. 所以：

- 想从 GOS 内部停 IPM，理论上要改 `FeatureFlag` / `GlobalFeatureFlag` 的 `ipm` 行（或调用受保护的 SPA API），不是 `settings put ... 0` 一条命令。
- 这类 DB 会被 GOS 的网络同步/启动流程重新计算，而且 GOS 运行时持有 WAL。**不建议在没做备份、没停 GOS 的情况下直接改。**
- 相反，**只读分析 DB** 很有价值：能知道三国志这条记录现在到底分到了什么 `ipmPolicy`、`siopModePolicy`、`customDss`、`allowMoreHeatValue`，以及 `ipm` 的 feature flag 是什么。**读 DB 不需要 root**：在备用 S21U 上已经验证，`dumpsys gamemanager` 会附带 Base64 → zlib 压缩的 ZIP（含 `gos-db.db`、`-wal`、`-shm`），用 [extract_gos_db.py](./extract_gos_db.py) 解出来即可；S24U 上待接机确认。详见 [S21U 只读检查](./s21u-gos-observation.md)。

`Data/local` 下的实际位置按 Room 默认应为：

```text
/data/user/0/com.samsung.android.game.gos/databases/gos-db.db
/data/user/0/com.samsung.android.game.gos/databases/gos-db.db-wal
/data/user/0/com.samsung.android.game.gos/databases/gos-db.db-shm
```

实际路径以设备 `find /data/user* -name gos-db.db` 为准；直接读需要 root。但先别拿 root：S21U 上已验证的 `dumpsys gamemanager` 导出法不需要 root，见下面 §4。

### 3.7 DSS 的真相

`feature/dss/a.java` 的 `g(h, SemPackageConfiguration)`：

```java
semPackageConfiguration.setDynamicSurfaceScaling(
    e(a(zD), hVar, zD) / 100.0f
);
```

因此：

- **DSS = Dynamic Surface Scaling**；
- 存的是百分数（例如 75.0），传给 `SemPackageConfiguration` 时除以 100；
- 日志里的 `DSS 0.7500` 就是 0.75 缩放，不是 GPU 时钟，也不是安兔兔之类的分数；
- `feature/dss/b.java` 的 `getMergedEachModeDss()` 会把全局模式、包级模式和默认 100 合并。

---

## 4. 对“我的手机我做主”的直接含义

### 不 root 就能做的（已验证路径 / 有代码依据）

1. **Labs 开关**：Game Booster → Labs → Alternate game performance management。代码证明它会切到 Labs 的 allowed frequency / intel config / profile。可以测量它。
   - 观察它是否写入：`adb shell settings get secure allow_more_heat_value`（应为 >0；关回去后重新读）。
   - Labs 不是禁用 GOS，也不会取消热管理——它只是换了 GOS 的另一套表。
2. **停 GOS 包对照**：`adb shell pm disable-user --user 0 com.samsung.android.game.gos`；测完 `pm enable`。这是最直接的“别管我”的方法，但系统可能会重新启用，测时看 `enabled=`、进程、logcat。上一份调研已写明。
3. **看 GOS 的日志/转储**：`adb exec-out dumpsys gamemanager` 已验证能带出 GameManager 状态、GOS Feature state、历史 RingLog 和整个 GOS DB（见下）。直接 `dumpsys activity service ...GosSystemService` 的 binder dump 另有 UID=1000 检查，普通 shell 看不到数据库内容。

### 先不用 root：从 `dumpsys gamemanager` 导出 GOS DB（S21U 已实测）

S21U（SM-G9980，GOS 4.0.00.39）实测：`adb shell dumpsys gamemanager` 的 `*** GameOptimizer dump starts ***` 段后，自带一段 **Base64(zlib(ZIP))**，ZIP 里正是 `gos-db.db`、`gos-db.db-wal`、`gos-db.db-shm`。

```bash
adb exec-out dumpsys gamemanager > gm.dump
python3 docs/extract_gos_db.py gm.dump -o gosdb
```

脚本会只读解析并在 local 目录解出 DB，顺便打印 `GlobalFeatureFlag` 中 `ipm`、`allow_more_heat`、`siop_mode`、`dfs` 的状态。S21U 上拿到的值是 `ipm=forcibly_enabled`、`allow_more_heat=disabled`、`siop_mode=inherited`、`dfs=inherited`。**S24U 上后面也连机验证了**：`dumpsys gamemanager` 同样带这段 Base64（提取成功，packages=131，game packages=2，schema 与 4.4.00.30 APK 对得上）。完整 S21U 数据见 [s21u-gos-observation.md](./s21u-gos-observation.md)，S24U 的见 [s24u-gos-rebuild-verification.md](./s24u-gos-rebuild-verification.md)。

拿到 DB 后可用 sqlite3 只读查询（列名来自 APK 的 Room schema，不是猜的）：

```sql
-- 全局 feature 状态：ipm / siop_mode / dss 是不是 enabled
select name, available, state, inheritedFlag, forcedFlag,
       enabledFlagByServer, enabledFlagByUser
from GlobalFeatureFlag
where name in ('ipm','siop_mode','dss','dfs');

-- 三国志这个包的 feature flag
select name, pkgName, state, enabled, enabledFlagByServer, enabledFlagByUser
from FeatureFlag
where pkgName like '%aligames%sgzzlb%';

-- 这个包被 GOS 记录成什么游戏、DSS 多少、温控/IPM 策略是什么
select pkgName, categoryCode, performanceMode, customDss, appliedDss,
       customSiopMode, allowMoreHeatValue, defaultCpuLevel, defaultGpuLevel,
       cpuMaxLevel, gpuMaxLevel, ipmPolicy, siopModePolicy
from Package
where pkgName = 'com.aligames.sgzzlb.aligames';

-- 全局当前状态
select performanceMode, ipmMode, ipmTargetPower, ipmTargetTemperature,
       ipmCpuBottomFreq, siopMode, allowMoreHeatValue, ipmPolicy
from Global;
```

> 注意：S24U 的 4.4.00.30 schema 与 S21U 的 4.0.00.39 不完全同：S21U 的 `GlobalFeatureFlag` 多 `userSettingOpen`，`FeatureFlag` 列顺序也不同。按实际 `.schema` 选列，别照抄全列查询。
>
> 如果 dumpsys 在别的版本拿不到，再考虑 root 后直接拉 DB。

### 真要改 DB 才需要 root（高风险，未实测）

如果要试：先完整备份 `.db`、`-wal`、`-shm`；停 GOS；只在副本改；保留 uid/权限/SELinux context；一次只改一个字段；改完再冷启动。**这是未实测的高风险路径，别拿主数据直接试。** 更省事的是先 `pm disable-user` 或直接用 `cpufreq_limit` 做临时实验。

若确实要用 root 直接拉库，Room 默认路径是 `/data/user/0/com.samsung.android.game.gos/databases/gos-db.db{,-wal,-shm}`；先 `am force-stop` 再复制。只在 `dumpsys` 拿不到时再用：

```bash
su -c 'am force-stop com.samsung.android.game.gos'
su -c 'mkdir -p /data/local/tmp/gosdb && cp /data/user/0/com.samsung.android.game.gos/databases/gos-db.db* /data/local/tmp/gosdb/ && chmod -R a+r /data/local/tmp/gosdb'
adb pull /data/local/tmp/gosdb ./gosdb
```

拿到 DB 后，查询结果能告诉我们：GOS 把三国志设成了什么档、是否真的启动了 IPM 策略、`DSS 0.75` 是这个包的 `customDss` 还是 `appliedDss`，以及 `allow_more_heat_value` 的实际值。

### root 后要调频，用现成内核接口，不要改 GOS

上一份报告已经列出：`cpufreq_limit/cpufreq_max_limit`、`sched_boost`、`GLThread` 亲和性。反编译的新证据只是更确认：**GOS 的 native IPM 正盯着同一组 `cpufreq_limit` 节点**。如果你写一次 max 上限并看到它被压回去，那说明是 GOS 在覆盖，不是内核不让写；这时要么停 GOS，要么走 GOS 受保护的 SPA API（不现实）或 DB 关 feature（高风险）。

---

## 5. 这次没有做完 / 不要过度解读的地方

- `libipm.so` 的 C++ 只做了字符串/符号查看和 Java JNI 壳对照，**没有用 Ghidra 把 `setControllerMax` 的决策逻辑完全反编译**。所以“e3q 的 1.1328GHz 是不是最终硬上限”还没证实；它只是 APK 内置表。
- 之前连过备用 **S21U**（SM-G9980，GOS 4.0.00.39，Android 15），后来连上了 **S24U**（SM-S9280，S24U build `S9280ZHS6EZJ1`，Android 17 / One UI 9.0）。S24U 上已对比 APK：代码/资源逐字节相同，但重建、安装失败（见 [s24u-gos-rebuild-verification.md](./s24u-gos-rebuild-verification.md)）。S21U 的只读检查见 [s21u-gos-observation.md](./s21u-gos-observation.md)。
- 没验证 `adb shell settings put secure allow_more_heat_value` 的写权限和合法值；优先用 Game Booster UI 切，读回值。
- S21U 上已验证 `dumpsys gamemanager` 自带 Base64 编码的 GOS DB；S24U / GOS 4.4.00.30 上待复验。`GosSystemService` 的 binder dump 另有 UID=1000 检查，不等同于 `dumpsys gamemanager`。
- `Ipm/SPA/SIOP` 的官方全称仍未找到；代码里就用这些代号。`DSS` 已经能从 `setDynamicSurfaceScaling` 确认为 Dynamic Surface Scaling。
- 这是 4.4.00.30 的代码。后续 GOS 更新可能改表、改设置键或修掉这个“测试模式放行”的条件（虽然那本来也不算普通用户的入口）。

---

## 6. 下一步最值得拿的一个数据

S24U 现在已连上并验证过：`adb exec-out dumpsys gamemanager > gm.dump`，再 `python3 docs/extract_gos_db.py gm.dump -o gosdb`，就能拿到 GOS DB 并查三国志的 `ipmPolicy`、`allowMoreHeatValue`、`customDss`。数据见 [s24u-gos-rebuild-verification.md](./s24u-gos-rebuild-verification.md)。如果只想改 Labs，就 `settings get secure allow_more_heat_value` 确认写入，开了测 90 秒、关回去再读一次。

这两个数据点能直接连接到反编译里看到的 `Labs.isEnabled()` 与 `Ipm.startNative()` 分支；比继续猜“调度是不是狗屎”更能把问题钉死。
