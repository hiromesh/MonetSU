# S24U 上验证 GOS 反编译：重打包、签名、安装结果

- 日期：2026-12-22
- 设备：SM-S9280，`S9280ZHS6EZJ1`，Android 17 / One UI 9.0，内核 `6.1.162-android14-11-34343818-abS9280ZHS6EZJ1`
- 状态：bootloader locked，shell uid 2000，无 root。
- 结论：**反编译的代码确实就是 S24U 手机上那份 GOS 的代码；apktool 回编和本地签名能成功；但安装被系统签名检查拒绝，不能在未 root 的原厂系统上作为 GOS 使用。**

---

## 1. 先把“反编译的是不是手机里的包”钉死

S24U 连上后，从手机直接拉系统 APK：

```bash
GOS=$(adb shell pm path com.samsung.android.game.gos | sed 's/^package://')
adb pull "$GOS" s24u-gos-system.apk
```

路径：`/system/priv-app/GameOptimizingService/GameOptimizingService.apk`

| 项目 | 之前 decompile 的 APKMirror 包（4.4.00.30） | S24U 手机里的包（4.4.00.30） |
|---|---|---|
| 文件大小 | 6,623,093 B | 6,623,093 B |
| 文件 SHA-256 | `9ea4a8f371293d9e10f569745b9e6a86f25c1b70bce5e663d363a8ab62373073` | `e0827915e4734204e4d6b600cfaa6fdc1c9e84c22ea0d9153a3fec3753d91f90` |
| versionName / versionCode | 4.4.00.30 / 440000030 | 4.4.00.30 / 440000030 |
| 签名 | v3，Samsung Cert，SHA-256 `34df0e...a42` | **同一证书，完全一致** |
| ZIP 条目数 | 462 | 462 |

文件整体的 SHA-256 不同，但逐条目对比只有 4 个文件不同：

- `SEC-INF/buildinfo.xml`（只是编译日期/版本 token：20260919/115060796 与 20261021/116373175）
- `META-INF/CERT.SF`
- `META-INF/CERT.RSA`
- `META-INF/MANIFEST.MF`

**其余全部逐字节相同**，尤其是：

| 条目 | SHA-256 |
|---|---|
| `classes.dex` | `14a4c827bef8ec345f323a818e49498fa5cdf7a10b71e71deca05cf0cd670ab7` |
| `resources.arsc` | `ec823c4c761e632baee6d5489953618bbcbdfb8af3016272f376fa87d543a1c7` |
| `lib/arm64-v8a/libipm.so` | `15681ecf2c5d8cc6f6cc0a363a12053a90af7e0f23fe71de3daa888b5d20618f` |
| `assets/databases/categoryInfo.db` | `801d1a34b576b40b929fbfe9f8ddda832f4a564d3714fe05234a898921acde76` |
| `AndroidManifest.xml` | `57484ce6e269fdc38708e67d7211469cda4b09b4a42ee9387d7acc9a74e70ed8` |

所以：**之前 jadx 反编译的源码/资源对应的就是 S24U 4.4.00.30 的同一份代码**。整体 hash 不同只来自构建元数据和签名块（APKMirror 是另一批签名/打包的同一个版本）。

本地文件：

- [S24U 系统 APK](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-s24u-20261222/s24u-gos-system.apk)
- [APKMirror 同版本 APK](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-4.4.00.30/com.samsung.android.game.gos_4.4.00.30.apk)

---

## 2. 尝试 1：jadx 导出的 Gradle 工程直接编译 —— 失败

jadx 1.5.7 有一个 `--export-gradle` 选项，我试了：

```bash
/tmp/jadx157/bin/jadx --show-bad-code -e --export-gradle-type auto \
  -d /tmp/gos-gradle <S24U-GOS.apk>
gradlew -p /tmp/gos-gradle :app:assembleDebug
```

结果：**工程不是可编译状态**。过程里遇到的阻塞：

1. jadx 导出的 `app/build.gradle` 最后是 `dependencies { // TODO: dependencies }`，没有任何 androidx / Gson / OkHttp 等依赖声明。
2. 第一次 Gradle 构建在 `mergeDebugResources` 失败：**98 个 `.9.png` 全部 AAPT2 编译失败**（jadx 导出时丢了 NinePatch 信息）。
3. 从 apktool 解码结果里把这 98 个 `.9.png` 换回有效的之后再构建，`processDebugResources` 失败：jadx 解出来的 `values.xml` 里一堆 enum/flag 属性是裸十六进制（`0x20`、`0x800013` 等），AAPT2 报 `expected flags/enum but got raw string`。
4. 把 `res/` 和 Manifest 整个换成 apktool 的合法解码后，AGP 又在 `$avd_hide_password__0.xml` 这种 `$` 文件名的资源上报错（file-based resource name 不允许 `$`），还没走到 Java 编译。
5. 即使资源全修好，也还没开始处理缺失依赖、反编译代码的重编译问题。

日志：

- [jadx-gradle-build-1.log](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-rebuild-20261222/jadx-gradle-build-1.log)
- [jadx-gradle-build-2-9patch-fixed.log](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-rebuild-20261222/jadx-gradle-build-2-9patch-fixed.log)
- [jadx-gradle-build-3-apktool-res.log](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-rebuild-20261222/jadx-gradle-build-3-apktool-res.log)

**这一步的结论：反编译源码能读，不等于能直接编译成 APK。** jadx 的 Gradle export 只是“给你一个能打开看的工程骨架”，不是可复现构建。

---

## 3. 尝试 2：apktool 回编 + 本地签名 —— 成功打包

apktool 不经过 Java 源码，它沿 smali/resources 的原路回去，能保留 9-patch 和资源表结构：

```bash
java -jar apktool_3.0.3.jar d -f -o gos-apktool s24u-gos-system.apk
java -jar apktool_3.0.3.jar b gos-apktool -o gos-apktool-unsigned.apk
zipalign -p -f 4 gos-apktool-unsigned.apk gos-apktool-aligned.apk

# 临时测试 key（不是 Samsung 的）
keytool -genkeypair -keystore gos-test.keystore -alias gostest \
  -keyalg RSA -keysize 2048 -validity 3650 \
  -storepass android -keypass android -dname 'CN=GOS Test Repack, OU=Local, O=Local'
apksigner sign --ks gos-test.keystore --ks-pass pass:android \
  --ks-key-alias gostest --out gos-apktool-debugsigned.apk gos-apktool-aligned.apk
```

结果：

- apktool 解码：成功（baksmali classes.dex、资源解码）。
- apktool 回编：成功，生成 `gos-apktool-unsigned.apk`。
- zipalign、apksigner：成功。
- 测试签名证书：`CN=GOS Test Repack, OU=Local, O=Local`，证书 SHA-256
  `ef90c3b46a3a8451f63cb68d2f9da247896a5a0bc66f74e6a0229f3c7374581e`。
- `apksigner verify`：Verifies，v3 scheme（1 signer）。

产物（本地、测试签名，不能装进系统）：

- [gos-apktool-unsigned.apk](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-rebuild-20261222/gos-apktool-unsigned.apk)
- [gos-apktool-debugsigned.apk](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-rebuild-20261222/gos-apktool-debugsigned.apk)
- [apktool-build.log](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-rebuild-20261222/apktool-build.log)

注意：这是 **apktool smali 回编**，不是 jadx Java 源码重编译。它证明“原始字节码/资源能被解码再打回一个可签名 APK”，不证明 jadx Java 能编译，也不证明它能在系统里当 GOS 跑。

---

## 4. 安装尝试 —— 被原厂签名挡住

在 S24U 上执行：

```bash
adb install --no-incremental -r gos-apktool-debugsigned.apk
```

输出：

```text
Performing Streamed Install
adb: failed to install gos-apktool-debugsigned.apk:
Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package
com.samsung.android.game.gos signatures do not match newer version; ignoring!]
```

第一次用默认增量安装还先报了 `INSTALL_FAILED_SESSION_INVALID: Incremental installation of this package is not allowed.`，随后 fallback 的 streamed install 同样是上面的签名不匹配。完整输出保存在 [install-attempt.txt](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-rebuild-20261222/install-attempt.txt)。

装完后核对，手机状态没有变化：

- GOS 仍然 `versionName=4.4.00.30`、`enabled=0`、`installed=true`；
- 系统 APK 的 SHA-256 仍为 `e0827915...d91f90`；
- `pidof com.samsung.android.game.gos` 仍能返回进程；
- `sys.boot_completed=1`。

**为什么无法绕过：**

- 系统 GOS 是 **Samsung 平台签名**的 system/priv-app；这份 APK 带的只是证书，**私钥不在我们手里**。
- Android 的包更新必须先通过同一证书的签名校验。`-r` 不是 root 安装；它只是普通 update install，仍要核对既有包。S24U 没有 root、bootloader locked、build 是 user，`adb root` 也不可用。
- 就算用临时 root 把文件硬塞进 `/system/priv-app`，APK 的签名也没变，系统给的 platform 签名权限、`WRITE_SECURE_SETTINGS`、与 GameManagerService 的信任关系都会失效；这比“能用”更不可能。不要走这条路。

**所以“安装后验证能不能用”的答案是：不能。** 当前能验证到的最远一步是：apktool 回编成功、测试签名 APK 通过 `apksigner verify`；安装被 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` 拒绝，手机未被改动。

---

## 5. 顺带拿到 S24U 真实 GOS 状态（不用 root）

连上 S24U 后，在 S24U 上也验证了上一轮在 S21U 上发现的路径：

```bash
adb exec-out dumpsys gamemanager > gm.dump
python3 docs/extract_gos_db.py gm.dump -o gosdb
```

S24U 的 `gamemanager-dump.txt` 也带 Base64 → zlib → ZIP 的 GOS DB，提取成功（`packages=131`，`feature flags=44`，`game packages=2`）。这验证了：

- S24U 的 `GlobalFeatureFlag` 表确实是 4.4.00.30 的 schema（没有 S21U 4.0 的 `userSettingOpen`），和 jadx 反编译出来的 `GosDatabase_Impl` 对得上；
- 两个三国志包 `com.aligames.sgzzlb` 与 `com.aligames.sgzzlb.aligames` 现在都是 `categoryCode=game`；
- 两个包的 `appliedDss=75.0`、`allowMoreHeatValue=0`、`ipmPolicy=null`、`siopModePolicy=null`；
- 全局 `allowMoreHeatValue=0`、`ipmMode=2`、`siopMode=1`；
- `GameManager` dump 的 Feature state 只有 `IPM: forcibly_enabled`（非 inherited 项）；
- 工作状态仍为 `mIsGosEnabled=true`、`mIsGameLauncherEnabled=false`。

这跟“`DSS 0.75` = 75% Dynamic Surface Scaling”“`allow_more_heat_value=0`”的源码结论一致。S24U 的 dump 和 DB 在：

- [gamemanager-dump.txt](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-s24u-20261222/gamemanager-dump.txt)
- [gos-db.db](/Users/hiro/sentiguard/sentiguard-mobileuse/.artifacts/gos-s24u-20261222/gosdb/gos-db.db)

---

## 6. 真正能用上的下一步

如果想改 GOS 的行为，当前这台未 root、锁 BL 的 S24U 上可行的是：

1. `pm disable-user --user 0 com.samsung.android.game.gos`（仍需验证系统会不会重新启用）；
2. 改 Game Booster Labs（`allow_more_heat_value`）；
3. 用之前的研究里的临时 root，在**当前开机内**改 `cpufreq_limit` / WALT / GLThread affinity 等运行时状态；
4. 读 GOS DB 分析策略（现在不用 root 了）。

“把 GOS 反编译、重新编译、改一改再装回去”这条路在当前设备上走不通：**编译链**（jadx 导出的工程）需要大量修复，**安装链**（Samsung 私有签名）又根本不通。除非哪天拿到 Samsung 的签名私钥或 root 能绕过系统签名（且还要处理签名权限），否则别把时间投在这条路。

---

## 7. 自己签名会怎样？功能会不会失效？

### 7.1 已经试过的结论

自己签名得到的 APK `apksigner verify` 是通过的，所以“包本身合法”；但是 `adb install -r` 比的是**已安装 GOS 的证书**，不是“有没有签名”。同包名换签名 = `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。Android 没有面向普通用户的“忽略签名差异”选项，修改签名校验需要 root 级框架修改（Xposed/Core Patch 之类）才有理论可能。

### 7.2 就算强行换成我们的签名，也不是原来的 GOS 了

在 S24U 上读到的系统事实（`dumpsys package com.samsung.android.game.gos`）：

```text
appId=10080
pkgFlags=[ SYSTEM HAS_CODE ALLOW_CLEAR_USER_DATA ]
privateFlags=[ ... PRIVILEGED ... ]
进程的 SELinux 域：u:r:platform_app_36:s0:c512,c768
install permissions: 30 条，全部 granted=true
```

这 30 条里包括（不完整列举）：

- `android.permission.WRITE_SECURE_SETTINGS`
- `android.permission.MANAGE_GAME_MODE`
- `android.permission.INTERACT_ACROSS_USERS_FULL`
- `android.permission.INTERACT_ACROSS_USERS`
- `android.permission.SET_PROCESS_LIMIT`
- `android.permission.FORCE_STOP_PACKAGES`
- `android.permission.SET_ACTIVITY_WATCHER`
- `android.permission.HARDWARE_TEST`
- `android.permission.WRITE_SETTINGS`
- 以及 `com.samsung.android.permission.SSRM_NOTIFICATION_PERMISSION`、`com.samsung.android.game.gametools.permission.UI_REQUEST` 等 Samsung 自定义权限

这些不是普通 App 能拿到的权限。它们来自 **Samsung 平台签名 + `/system/priv-app` + `PRIVILEGED`/`SYSTEM` 标记**（以及对应的 SELinux `platform_app_36` 域）。重新用我们的 key 签名后：

- 安装成普通 App：拿不到这些平台签名权限，也不在 `platform_app_36` 域；GOS 的 `Ipm.startNative()`、修改系统设置、强停进程、GameManagerService 绑定等核心功能无法工作。
- 同包名覆盖：Android 连安装都不允许（已实测）。
- 用 root 硬改 `/system/priv-app` 并绕过签名校验：安装问题或许能 hack，但签名变了以后权限/SELinux 域不会自动给；你会得到一个“看起来叫 GOS、实际上是普通 App”的东西，有高风险且不值得。

**结论：** 自己签名可以做“静态分析的测试包”或独立的 companion app，但 **不能当成系统 GOS 使用**。想真正改 GOS 的行为，现实的路径是：

1. 不替换 APK，使用运行时控制：`pm disable-user --user 0 com.samsung.android.game.gos`、Game Booster Labs 的 `allow_more_heat_value`（以及未来验证过是否持久的开关）；
2. 用这台 S24U 已适配的 RootMyS24 临时 root，在当次开机里用受支持的内核接口（`cpufreq_limit` / WALT `sched_boost` / 线程 affinity）做实验；
3. 或在有 root 的架构下用运行时 hook（LSPosed/Zygisk 等）改 GOS 行为——那属于定制 ROM/高级折腾，不是“改 APK 装回去”；
4. 写一个用 Shizuku/ADB 权限工作的 companion 工具（自己签名可安装，但它只能做 `settings`、`pm` 之类公开操作，不能变成 GameManagerService 的 GOS）。
