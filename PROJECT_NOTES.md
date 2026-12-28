# Island Middle 项目总结

## 项目概述

- LSPosed 模块：让小米平板上的灵动岛走手机/折叠屏（非平板）逻辑，修复"缩小态"灵动岛样式问题
- 目标进程：`com.android.systemui`（MIUI SystemUI 17.03.260226.r，平板 muyu / Xiaomi Pad）
- 技术路线：LSPosed hook，不修改 APK、不改签名
- UI：Jetpack Compose + miuix 0.9.5-rc01 + navigationevent
- 模块 API：libxposed API 102（modern），2026-11-28 从 legacy XposedBridge / New XSharedPreferences 迁移

## 关键信息

| 项 | 值 |
|---|---|
| 源码仓库 | https://github.com/YueLingYL/Island-Middle |
| 发布仓库 | https://github.com/Xposed-Modules-Repo/io.github.yuelingyl.islandmiddle |
| applicationId | `io.github.yuelingyl.islandmiddle` |
| 源码 namespace | `com.soul.islandmiddle` |
| 启动组件 | `io.github.yuelingyl.islandmiddle/com.soul.islandmiddle.MainActivity` |
| 版本 | versionCode 1 / versionName "1.0" |
| 签名 | `keystore/island-middle.jks`（备份于 `D:\重要\IslandMiddle-keystore\`），SHA-256 `0337750d...` |
| 模块页 | https://modules.lsposed.org/module/io.github.yuelingyl.islandmiddle/ |
| 设备 | Xiaomi Pad（serial `eee79c85`），WiFi `192.168.3.162` |

## libxposed API 102 迁移（2026-11-28）

- 入口：`com.soul.islandmiddle.HookEntry : XposedModule()`，生命周期用 `onModuleLoaded` / `onPackageReady`
- Hook：`hook(executable).intercept { chain -> ... }`；改参用 `chain.proceed(args)`，改返回值用 lambda return，吞异常用 try/catch
- 现代模块声明：`app/src/main/resources/META-INF/xposed/` 下 `java_init.list`、`module.prop`、`scope.list`
- `AndroidManifest.xml` 不再有 `xposedmodule` / `xposeddescription` / `xposedminversion` / `xposedscope` meta-data；改用 `android:description`
- 配置通道：`IslandApp` 接收 `XposedService`，App 写 `RemotePreferences(group="config")`；SystemUI 侧 Hook 只读。本地 `shared_prefs/config.xml` 为 `MODE_PRIVATE`，仅供 UI
- 迁移原因：LSPosed 2.2 对“legacy 模块 + `xposedminversion>=93` + others 可读 xml”显示废弃警告，New XSharedPreferences 计划 2.3 移除

## Hook 实现（HookEntry.kt）

1. **SystemProperties.get 单参 / 两参 hook**：`ro.build.characteristics` → `ro.build.characteristics.island_middle_off`（去掉 tablet 特征）
2. **FORCE_ON_LOAD 类 patch**（`ClassLoader.loadClass` hook 捕获所有 ClassLoader，回调入口纯 Java 原生避免死锁；`Application.attach` 时再 forceAll 兜底）：
   - `miui.systemui.util.CommonUtils`：`getIS_TABLET`/`getForceVertical` → false；`IS_TABLET`/`USING_LARGE_SCREEN` 字段强制 false
   - `miui.systemui.dynamicisland.DynamicIslandUtils`：`isDynamicIslandPadNoPropOnce` → false
   - `miuix.os.Build` / `miui.os.Build`：`IS_TABLET`
   - `com.miui.utils.configs.MiuiConfigs`：`IS_PAD`
3. **Application.attach 后**：forceAll 多个 ClassLoader + `findClass(DynamicIslandWindowAnimController)` → patchIslandAnim（吞 `freeformAnimDoing` 的 IllegalArgumentException）
4. **SurfaceControl.Transaction.setScale 修正**：NaN/Infinity/负数 → 替换为 0.01（极小正数）后放行，不跳过、不设 0，避免转场卡在中间态
5. **设备逻辑切换（手机 / 折叠屏）**：RemotePreferences 组 `config` 的 `device_mode`（`phone` / `fold`），SystemUI 启动 Hook 时读取；App 本地 SharedPreferences 只是 UI 副本
   - 折叠屏模式额外 hook `SystemProperties.getInt`：`persist.sys.muiltdisplay_type` → 2、`persist.sys.multi_display_type` → 0x13
   - 折叠屏模式额外强制字段 true：`MiuiConfigs.IS_FOLD`、`miuix.os.Build.IS_FOLD_INSIDE` / `IS_FOLDABLE`
   - 效果：`MiuiConfigs.isFoldLargeScreenAndNotPad()` 在平板大屏上返回 true → 灵动岛走折叠屏大屏分支（如 `supportIslandTranslation` 返回 false、`setMaxIslandWidth` 走折叠屏宽度）
   - ⚠️ MIUI 属性名有历史拼写错误：`persist.sys.muiltdisplay_type`（muilt）是 MiuiConfigs 用的；`persist.sys.multi_display_type`（multi）是 miuix.os.Build 用的，低位 nibble == 3 表示内折
6. **SystemUI 独立折叠开关**（`systemui_fold`，2026-11-29）：新增第三个标签页「SystemUI」，开关与岛的 `device_mode` 解耦；任一为真即启用折叠属性/字段 hook。开关单独打开时额外 hook `SystemProperties.getBoolean` 伪造 `persist.miui.is_fold_with_large_aspect_ratio=1`，并短路 `MiuiConfigs.isFoldableDevice()` / `isFoldLargeScreenAndNotPad()` / `isPadOrFoldLargeScreen()` 返回 true（这三个 getter 在 SystemUI dex 里被状态栏/控制中心直接调用，且读 static 字段，Android 17 反射强制可能失败）。反编译核实：`MiuiConfigs.<clinit>` 在 `getInt("persist.sys.muiltdisplay_type")` 上算 `IS_FOLD`，所以岛选折叠屏时 SystemUI 核心折叠分支本来就已跟着走；新开关用于独立控制与兜底。

## 重要注意事项（踩过的坑）

### ⚠️ LSPosed loadClass hook 死锁（最严重）

- `ClassLoader.loadClass` 的 afterHook 里**绝不能调用任何可能触发类加载的 Kotlin stdlib API**
- `name.contains("DynamicIsland")` 会触发加载 `kotlin.text.StringsKt__StringsKt` → 递归进 loadClass hook → 等待自己正在加载的类 → **自死锁**
- 症状：SystemUI 启动卡死在 `LoadedApk.getClassLoader` 阶段，10~16s 后 ANR "failed to complete startup"，反复重启 → LSPosed 安全模式
- 正确做法：loadClass hook **必须保留**（MIUI 的 `miui.systemui.*` 类在 SystemUI 插件 ClassLoader 里，attach 时那几个固定 loader 找不到，只有 loadClass hook 能捕获所有 ClassLoader），但**回调入口必须纯 Java 原生**
- 2026-11-28 API 102 迁移后**再次踩坑**：loadClass hook 里 `chain.args.firstOrNull()`（`Chain.args` 是 `java.util.List`，`firstOrNull` 是 Kotlin 扩展）触发加载 `CollectionsKt___CollectionsKt` → 递归死锁。ANR 栈（`/data/system/dropbox/system_app_anr@*.txt`）显示 main 线程卡在 `installLoadClassHook$lambda$0`，系统连续 7 次 ANR 后重启
- **两次修复的最终结论**：
  1. 不能删 loadClass hook——删了虽然不死锁，但 `CommonUtils.getIS_TABLET` / `isDynamicIslandPadNoPropOnce` / `USING_LARGE_SCREEN` 等核心 hook 全部失效（功能“不生效”），日志里只剩 framework 层的 `miui.os.Build.IS_TABLET force failed`
  2. 正解：loadClass 回调入口只用 `args.get(0)` / `instanceof` / `HashSet.contains` / `chain.proceed()` 这些不触发新类加载的原生操作；只有命中 `FORCE_ON_LOAD` 才调 `patchClass`（此时 stdlib 已初始化完，安全）
  3. 其余 hook 回调也把会加载 stdlib 类的 Kotlin 扩展换成 Java 原生：`firstOrNull`→按 index 取、`result == true`→`Boolean.TRUE == result`、`contains(ignoreCase)`→`indexOf(s,0,true)`、`isFinite/coerceIn/abs`→`java.lang.Float.isFinite`/`Math.min/max/abs`
- 2026-11-28 20:30 实机验证：SystemUI 稳定无 ANR，且日志出现 `hooked CommonUtils.getIS_TABLET -> false` / `hooked isDynamicIslandPadNoPropOnce -> false` / `USING_LARGE_SCREEN forced false via Field`，核心功能恢复
- 排查手法：`adb shell su -c 'ls -lt /data/system/dropbox'` 看 ANR；`adb logcat -d | grep LSPosedFramework.*IslandMiddle` 或 `su -c 'grep IslandMiddle /data/adb/lspd/log/verbose_*.log'` 看模块日志；模块日志走 `LSPosedFramework` 标签而非 `IslandMiddle`，格式 `(pkg)[...,IslandMiddle,<id>,0,1] message`
- ⚠️ 诊断页“模块关键日志”：App 内 `buildDebugInfo()` 抓的是 `/data/adb/lspd/log/modules_*.log` 且 grep 旧格式 `IslandMiddle: xxx`，API 102 下为空；已改为 grep 新格式并 `sed` 提取（2026-11-28）

### ⚠️ setScale NaN 崩溃

- 原崩溃：`IllegalArgumentException: Negative value passed in for scaleX`（实际值是 NaN——`checkArgument` 对 NaN 判 false，但报错文案是 Negative）
- NaN 来源：小窗打开转场时 `MiuiDecorationDot.updateCaptionContainerSurface`（MIUI 小窗装饰）算出 NaN/Infinity
- 检测必须用 `!a.isFinite() || a < 0`（`NaN < 0 == false`，单纯比较大小会漏掉 NaN）
- 处理方式：**替换为 0.01 后放行**。不能钳 0（窗口 scale=0，出现"难以形容的状态"），也不能跳过（动画状态机缺帧，卡在中间态），也不能用 1（起点让装饰点全尺寸闪现）

### ⚠️ LSPosed 安全模式

- 连续崩溃几次后 LSPosed 自动停用模块（表现为模块不生效、systemui 启动无模块日志）
- 恢复：LSPosed 管理器重新启用模块 + 重启设备

### ⚠️ 模块更新后必须重启

- 安装新 APK 后需要 `killall com.android.systemui` 或完整重启，模块代码才会重新加载
- LSPosed 修改启用状态/作用域后建议完整重启设备

### ⚠️ 无线调试

- `adb pair` 的配对端口和 6 位码是**一次性**的：配对会话过期/被占用后再试会报 `protocol fault (couldn't read status message)`
- 每次都要重新打开平板「无线调试 → 使用配对码配对设备」拿新端口 + 新码
- 配对成功 ≠ 连接成功，还要 `adb connect <ip>:<无线调试端口>`（连接端口与配对端口不同）
- adb server 冲突/挂起时：`taskkill /F /IM adb.exe` 后重新 `start-server`
- 设备 USB 连接不稳（低电量/线材问题），优先无线调试

### ⚠️ 构建与日志

- 构建：`JAVA_HOME` 指 Android Studio jbr，gradle 8.13 wrapper，`assembleRelease`
- adb 路径：`C:\Users\Soul\Documents\ADB调试工具-R36最新版\adb.exe`（不在 PATH，路径含中文需 Get-ChildItem 获取）
- 模块日志：`/data/adb/lspd/log/modules_*.log`（文件名轮换，`ls -t` 取最新）
- ANR：`/data/anr/`（会被秒删，需紧循环抢拷）或 `/data/system/dropbox/system_app_anr@*.txt`
- 崩溃：`logcat -b crash`；MIUI 另写 `/data/system/dropbox/system_app_crash@*.txt`

### ⚠️ 发布注意

- modern API 不再使用 `xposeddescription` meta-data；模块描述用 `android:description`，入口/作用域用 `META-INF/xposed/*`
- 包名必须 `io.github.yuelingyl.*` 风格（Xposed-Modules-Repo 命名规则）
- 发布必须用同一签名（更新时签名不一致会安装失败）
- 发新版流程：改 versionCode/versionName → `assembleRelease` → push `origin main` + push `meta main` → 目录仓库建 Release（tag `版本号-versionName`，如 `1-1.0`）

## 当前状态 / 待办

- ✅ 缩小态平板岛修复（用户实测成功）
- ✅ 启动死锁修复（loadClass hook 移除 Kotlin stdlib 调用）
- ✅ setScale NaN/Infinity 修正（0.01 放行）
- ✅ 手机 / 折叠屏逻辑切换（`device_mode`，UI 单选，需强停 SystemUI 生效）
- ✅ SystemUI 独立折叠开关（`systemui_fold`，新标签页，需强停 SystemUI 生效；Release 编译通过）
7. **控制中心横屏像平板**（2026-11-29 下午）：用户反馈开关已开但横屏仍是手机样式。反编译定位：控制中心 `ControlCenterEventHandlerImpl.getCtrlHotZoneShare()` 读 `IS_PAD || (IS_FOLD && isFolded)`，真值 0.25f（平板热区）/0.5f（手机）；`isFolded` 来自 `MiuiFoldStateRepositoryImpl.isFolded` flow，由 `FoldStateListener` 经 `DeviceStateManager` 硬件回调驱动，平板上永远 false → 全是手机布局。新增 `installFoldedStateHook`：A) hook `MiuiFoldStateRepositoryImpl$isFolded$1$listener$1.onFoldStateChanged(ZZ)` 把首参（folded）改 true；B) 非折叠设备不创建 listener 而是 `MutableStateFlow(false)`，hook 仓库构造函数后反射找到 `StateFlowImpl` 调 `setValue(TRUE)` 兜底。仅 `systemUiFold` 开启时生效，岛插件不受影响。
8. **横屏仍是手机布局的真正根因 = 大屏字段被全局改 false**（2026-11-29 晚，实机 muyu 平板验证）：折叠状态 flow 修好后横屏仍不对。日志显示 `USING_LARGE_SCREEN forced false via Field`、`CommonUtils.IS_TABLET force failed` —— 模块为修岛把 `BOOL_FALSE` 里的 `MiuiConfigs.IS_PAD`/`CommonUtils.IS_TABLET`/`USING_LARGE_SCREEN`/`miui(os|ux).Build.IS_TABLET` 全部强制 false，这套字段被 SystemUI 主体的控制中心/状态栏直接读取（`sget-boolean`，不走 getter），所以 header、磁片容器（`CurrentTilesInteractorImpl`/`MiuiDefaultTilesRepository`）、`StackScrollAlgorithm` 等全按手机布局。修复：`patchClass` 里改为 `if (!systemUiFold) forceBoolFields(clazz)` —— 开关打开时跳过这些 false 强制，让大屏字段保留平板真实值；岛插件不受影响（岛继续走 `getIS_TABLET` / `isDynamicIslandPadNoPropOnce` 的 false hook）。实机验证：关掉这段强制后，横屏控制中心从手机样式恢复为平板样式（左侧壁纸 + 右侧独立面板 + 4 列磁片）。
9. **岛被改成平板样 = getIS_TABLET 被整体跳过**（2026-11-29 晚）：第 8 条只跳过 `forceBoolFields` 还不够——`hookTabletGetters` 里 `systemUiFold` 时把 `CommonUtils.getIS_TABLET`/`getForceVertical` 的 false hook 也整个跳过了，导致岛插件读到平板真值，灵动岛变成桌面大卡片（平板样式）。修复：这两个 getter 无条件安装 hook，但回调里按 `systemUiFold` 分流——`systemUiFold` 时用 `isIslandCaller()` 查调用栈（Thread.currentThread().stackTrace，纯 java.lang 原生 API，避免 loadClass hook 链里触发 Kotlin stdlib 类加载死锁），岛相关包（dynamicisland / notification.island / DynamicIslandController / DynamicIslandWindowAnim）返回 false，其余保留设备真实值；`systemUiFold` 关闭时无条件 false。关键认知：岛的手机样其实由 `isDynamicIslandPadNoPropOnce -> false` 兜底保证，与 `getIS_TABLET` 是否命中无关——日志里没有 `island -> false` 不代表岛变平板。实机 muyu 平板验证：`device_mode=fold` + `systemui_fold=true` 时，状态栏中间是手机小药丸岛，横屏控制中心是右侧平板大面板 + 4 列磁片，两者同时成立。
   - ⚠️ 调试教训：`am force-stop com.android.systemui` 杀不掉系统进程（PID 不变），必须 `su -c "kill -9 <pid>"`，约 2-9s 自动重启。Git Bash 下 `/data/data/...` 路径会被 MSYS 转换，需 `MSYS_NO_PATHCONV=1`；app 私有目录 root 也不可直接 `cat >` 重定向（SELinux），要先 push 到 `/sdcard` 再 `su -c cp`，或用 `sed -i`。
- ✅ libxposed API 102 迁移（Release 构建通过；APK 含 `META-INF/xposed/*`；无 `de.robv.android.xposed` 引用）
- ⏳ API 102 实机验证（需 LSPosed 2.x，安装后确认模块启用、配置同步与 Hook 日志）
- ⏳ 折叠屏模式实机验证（切换后确认灵动岛宽度 / 动画 / 下拉行为）
- ⏳ 小窗转场视觉仍异常（`MiuiDecorationDot` NaN 只是被修正，装饰计算 bug 未根治；主线程还有每帧 NaN 来源未定位）
- ⏳ 无线调试配对未完成（需新的配对码）
