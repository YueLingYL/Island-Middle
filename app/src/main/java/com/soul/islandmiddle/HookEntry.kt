package com.soul.islandmiddle

import android.content.Context
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * libxposed API 102 模块入口。
 *
 * 与旧版 XposedBridge 的区别：
 * - 不再使用 de.robv.android.xposed.*（API 102 明确禁止）。
 * - Hook 用 chain.proceed() 的环绕模型；改参走 proceed(args)，改返回值走 return。
 * - 配置通过 RemotePreferences 读取，由模块 App 端经 XposedService 写入。
 */
class HookEntry : XposedModule() {

    companion object {
        private const val TAG = "IslandMiddle"
        private const val FAKE_PROP = "ro.build.characteristics.island_middle_off"
        private const val ISLAND_ANIM_CONTROLLER =
            "com.android.systemui.statusbar.notification.DynamicIslandWindowAnimController"
        private const val CONFIG_GROUP = "config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_DEVICE_MODE = "device_mode"
        private const val KEY_SYSTEM_UI_FOLD = "systemui_fold"

        private val FORCE_ON_LOAD = setOf(
            "miui.systemui.util.CommonUtils",
            "miui.systemui.dynamicisland.DynamicIslandUtils",
            "miuix.os.Build",
            "miui.os.Build",
            "com.miui.utils.configs.MiuiConfigs"
        )
        private val BOOL_FALSE = mapOf(
            "miui.systemui.util.CommonUtils" to listOf("IS_TABLET", "USING_LARGE_SCREEN"),
            "miuix.os.Build" to listOf("IS_TABLET"),
            "miui.os.Build" to listOf("IS_TABLET"),
            "com.miui.utils.configs.MiuiConfigs" to listOf("IS_PAD")
        )
        // 折叠屏模式需要为 true 的字段（手机模式强制 false）
        private val FOLD_FIELDS = mapOf(
            "com.miui.utils.configs.MiuiConfigs" to listOf("IS_FOLD"),
            "miuix.os.Build" to listOf("IS_FOLD_INSIDE", "IS_FOLDABLE"),
            "miui.os.Build" to listOf("IS_FOLD", "IS_FOLD_INSIDE", "IS_FOLDABLE")
        )
        // MIUI 折叠屏判定依据（注意 muilt 是 MIUI 的历史拼写错误）：
        //   MiuiConfigs.IS_FOLD      <- persist.sys.muiltdisplay_type == 2
        //   miuix.os.Build.IS_FOLD_INSIDE <- persist.sys.multi_display_type & 0xf == 3
        private const val PROP_MUILT_DISPLAY = "persist.sys.muiltdisplay_type"
        private const val PROP_MULTI_DISPLAY = "persist.sys.multi_display_type"
        // SystemUI 侧「折叠屏大宽高比」开关，SystemUI dex 中确有读取。
        private const val PROP_FOLD_LARGE_ASPECT = "persist.miui.is_fold_with_large_aspect_ratio"
        private const val FOLD_DISPLAY_TYPE = 2
        private const val FOLD_MULTI_DISPLAY_TYPE = 0x13
        private const val MODE_FOLD = "fold"

        private var foldMode = false
        private var systemUiFold = false
        // 折叠属性/字段的实际生效状态：岛选折叠屏 或 SystemUI 开关打开，任一为真即生效。
        private var foldEffective = false
        private val HOOKED = Collections.synchronizedSet(HashSet<String>())
    }

    private data class Config(
        val enabled: Boolean,
        val fold: Boolean,
        val systemUiFold: Boolean
    ) {
        val foldEffective: Boolean get() = fold || systemUiFold
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        log(
            Log.INFO,
            TAG,
            "loaded in ${param.processName}, framework=$frameworkName($frameworkVersionCode), api=$apiVersion"
        )
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != "com.android.systemui") return

        val config = readConfig()
        if (!config.enabled) {
            log(Log.INFO, TAG, "disabled by user, skip")
            return
        }
        foldMode = config.fold
        systemUiFold = config.systemUiFold
        foldEffective = config.foldEffective
        log(
            Log.INFO,
            TAG,
            "device mode = ${if (foldMode) "fold" else "phone"}, " +
                "systemui fold = ${if (systemUiFold) "on" else "off"}, " +
                "effective fold props = $foldEffective"
        )

        val cl = param.classLoader
        installSystemPropertiesHooks(cl)
        installFoldPropsHook(cl)
        // 控制中心 / 通知栏横屏是否按平板布局，取决于硬件折叠状态 flow（平板上永远 false）。
        // 只在 SystemUI 独立折叠开关打开时伪造「已展开大屏」状态，岛插件逻辑不受影响。
        installFoldedStateHook(cl)
        installScaleClamp()
        // MIUI 的 miui.systemui.* 类在 SystemUI 插件 ClassLoader 里，attach 时那几个
        // 固定 loader 找不到，必须靠 loadClass hook 捕获所有 ClassLoader。
        // 回调入口已改为纯 Java 原生写法，不会递归死锁（详见函数注释）。
        installLoadClassHook()
        installApplicationAttachHook(cl)

        log(Log.INFO, TAG, "hooks installed for com.android.systemui (libxposed API 102)")
    }

    private fun readConfig(): Config = try {
        val prefs = getRemotePreferences(CONFIG_GROUP)
        Config(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            fold = (prefs.getString(KEY_DEVICE_MODE, "phone") ?: "phone") == MODE_FOLD,
            systemUiFold = prefs.getBoolean(KEY_SYSTEM_UI_FOLD, false)
        )
    } catch (t: Throwable) {
        log(Log.WARN, TAG, "read config failed, use defaults: $t")
        Config(enabled = true, fold = false, systemUiFold = false)
    }

    // ------------------------------------------------------------------
    // Hook 安装
    // ------------------------------------------------------------------

    private fun installSystemPropertiesHooks(cl: ClassLoader) {
        val props = findClass("android.os.SystemProperties", cl) ?: run {
            log(Log.WARN, TAG, "android.os.SystemProperties not found")
            return
        }
        // hook 回调内只用 java.lang / List 原生 API：Kotlin stdlib 扩展（toTypedArray、
        // firstOrNull 等）首次调用会加载 CollectionsKt 类，若此时正处于其它模块的
        // ClassLoader.loadClass hook 链中，会造成主线程死锁（实机 ANR 已证实）。
        val fakeCharacteristics = XposedInterface.Hooker { chain ->
            val args = chain.args.toTypedArray()
            if (args.size > 0 && "ro.build.characteristics" == args[0]) {
                args[0] = FAKE_PROP
            }
            chain.proceed(args)
        }
        hookMethod(props, "get", fakeCharacteristics, String::class.java)
        hookMethod(props, "get", fakeCharacteristics, String::class.java, String::class.java)
    }

    private fun installFoldPropsHook(cl: ClassLoader) {
        if (!foldEffective) return
        val props = findClass("android.os.SystemProperties", cl) ?: return
        hookMethod(
            props,
            "getInt",
            XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                val args = chain.args
                val name = if (args.size > 0) args[0] else null
                if (PROP_MUILT_DISPLAY == name) {
                    FOLD_DISPLAY_TYPE
                } else if (PROP_MULTI_DISPLAY == name) {
                    FOLD_MULTI_DISPLAY_TYPE
                } else {
                    result
                }
            },
            String::class.java,
            java.lang.Integer.TYPE
        )
        // 独立的 SystemUI 折叠开关额外伪造大宽高比属性；SystemUI dex 中
        // com.miui.clock.utils.DeviceConfig 等类会读它决定折叠屏布局。
        if (systemUiFold) {
            hookMethod(
                props,
                "getBoolean",
                XposedInterface.Hooker { chain ->
                    val args = chain.args
                    val name = if (args.size > 0) args[0] else null
                    if (PROP_FOLD_LARGE_ASPECT == name) {
                        java.lang.Boolean.TRUE
                    } else {
                        chain.proceed()
                    }
                },
                String::class.java,
                java.lang.Boolean.TYPE
            )
        }
        log(
            Log.INFO,
            TAG,
            "fold props faked (muilt=2, multi=0x13${if (systemUiFold) ", large_aspect=1" else ""})"
        )
    }

    // 控制中心 / 通知栏横屏是否按平板布局，最终看的是 MiuiFoldStateRepositoryImpl.isFolded
    // 这个 flow。真折叠屏由硬件 DeviceStateManager 回调驱动；平板永远是 false，所以即使
    // 伪造了 IS_FOLD 属性，控制中心仍按手机横屏渲染。这里把该 flow 强制成 true（展开态）。
    // 只在「SystemUI 走折叠屏」开关打开时启用，岛插件逻辑完全不受影响。
    private fun installFoldedStateHook(cl: ClassLoader) {
        if (!systemUiFold) return

        // A) 有回调 listener 时：把 onFoldStateChanged 的第一个参数（folded）改成 true。
        //    精确 hook MiuiFoldStateRepositoryImpl 内部那个 listener，不影响别的折叠监听。
        val listener = findClass(
            "com.miui.systemui.unfold.data.repository.MiuiFoldStateRepositoryImpl\$isFolded\$1\$listener\$1",
            cl
        )
        if (listener != null) {
            try {
                val m = findMethod(
                    listener, "onFoldStateChanged",
                    java.lang.Boolean.TYPE, java.lang.Boolean.TYPE
                )
                if (m != null) {
                    hook(m).intercept { chain ->
                        val args = chain.args.toTypedArray()
                        if (args.size > 0) args[0] = java.lang.Boolean.TRUE
                        chain.proceed(args)
                    }
                    log(Log.INFO, TAG, "hooked fold state listener -> folded=true")
                }
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "hook fold state listener failed: $t")
            }
        }

        // B) 兜底：非折叠设备（IS_FOLDABLE 强制失败时）根本不创建 listener，
        //    而是直接 MutableStateFlow(false)。在构造后反射把 flow 当前值设成 true。
        val repo = findClass(
            "com.miui.systemui.unfold.data.repository.MiuiFoldStateRepositoryImpl",
            cl
        ) ?: run {
            log(Log.WARN, TAG, "MiuiFoldStateRepositoryImpl not found")
            return
        }
        val ctors = repo.declaredConstructors
        for (ctor in ctors) {
            try {
                hook(ctor).intercept { chain ->
                    val result = chain.proceed()
                    try {
                        val obj = chain.thisObject
                        val field = repo.getDeclaredField("isFolded")
                        field.isAccessible = true
                        val flow = field.get(obj)
                        if (flow != null) {
                            val fields = flow.javaClass.declaredFields
                            var i = 0
                            while (i < fields.size) {
                                val d = fields[i]
                                d.isAccessible = true
                                val state = d.get(flow)
                                if (state != null && state.javaClass.name.indexOf("StateFlowImpl") >= 0) {
                                    val setValue = state.javaClass.getMethod("setValue", Any::class.java)
                                    setValue.invoke(state, java.lang.Boolean.TRUE)
                                    log(Log.INFO, TAG, "forced isFolded flow -> true")
                                    break
                                }
                                i++
                            }
                        }
                    } catch (t: Throwable) {
                        log(Log.WARN, TAG, "force isFolded flow failed: $t")
                    }
                    result
                }
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "hook MiuiFoldStateRepositoryImpl ctor failed: $t")
            }
        }
    }

    // 大岛转小窗动画会把非法 scale（负值 / NaN / Inf）传给
    // SurfaceControl.Transaction.setScale，framework 对 scale <= 0 直接抛
    // IllegalArgumentException，导致 SystemUI 崩溃。
    //
    // 在 setScale 调用前只修正非法参数并放行，让每一帧的 scale 都能正常应用，
    // 动画状态机也能走完；不能用 1（起点闪现），也不能用 0（framework 抛异常）。
    private fun installScaleClamp() {
        val txn = findClass("android.view.SurfaceControl\$Transaction", null) ?: run {
            log(Log.WARN, TAG, "SurfaceControl.Transaction not found")
            return
        }
        val methods = txn.declaredMethods.filter { it.name == "setScale" }
        log(Log.INFO, TAG, "setScale methods: ${methods.map { it.toString() }}")
        for (m in methods) {
            val firstFixLogged = AtomicBoolean(false)
            try {
                hook(m).intercept { chain ->
                    // setScale 签名为 setScale(SurfaceControl, sx, sy[, pivotX, pivotY])。
                    // 只处理前两个数值参数（真正的 sx/sy）；后面的 pivot 合法时可为 0 或负数，绝不能动。
                    // 全程 java 原生：避免 Kotlin stdlib 扩展在 hook 链中首次加载类。
                    val args = chain.args.toTypedArray()
                    var cnt = 0
                    val idx = IntArray(2)
                    var k = 0
                    while (k < args.size && cnt < 2) {
                        if (args[k] is Float || args[k] is Double) {
                            idx[cnt] = k
                            cnt++
                        }
                        k++
                    }
                    if (cnt == 0) return@intercept chain.proceed()

                    var fixed = false
                    var j = 0
                    while (j < cnt) {
                        val i = idx[j]
                        val a = args[i]
                        val raw: Float = if (a is Double) a.toFloat() else a as Float
                        if (java.lang.Float.isFinite(raw) && raw > 0f) {
                            j++
                            continue
                        }
                        // 实机栈证实：非法值来自 MiuiDecorationDot.updateCaptionContainerSurface，
                        // 小窗打开动画在进度 scale=0 的首帧用「值/进度」算出 NaN/Inf。
                        val replacement = if (java.lang.Float.isFinite(raw))
                            Math.min(1000f, Math.max(0.01f, Math.abs(raw)))
                        else
                            0.01f
                        args[i] = if (a is Double) replacement.toDouble() else replacement
                        fixed = true
                        if (firstFixLogged.compareAndSet(false, true)) {
                            log(
                                Log.INFO,
                                TAG,
                                "setScale fixed ${chain.executable}[$i]=$raw -> $replacement"
                            )
                        }
                        j++
                    }
                    if (fixed) chain.proceed(args) else chain.proceed()
                }
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "hook setScale ${m.name} failed: $t")
            }
        }
    }

    // ⚠️ 极度敏感：ClassLoader.loadClass 的回调对「每一次类加载」都会执行，包括
    // Kotlin stdlib 自身的类。回调入口若调用 Kotlin 扩展（firstOrNull / contains /
    // isNotEmpty / map 等），首次调用会加载 CollectionsKt___CollectionsKt 等类，
    // 这些类又要走 loadClass → 递归进本 hook → 等自己正在初始化的类锁 → 主线程死锁。
    // 实机已证实（20:06–20:10 连续 7 次 ANR → 系统重启）。
    // 因此入口只用 java.util.List.get / instanceof / String.equals / HashSet.contains
    // 这些不触发新类加载的原生操作；只有命中 FORCE_ON_LOAD 时才调用 patchClass，
    // 而那时 stdlib 早已初始化完毕，patchClass 内的 Kotlin 代码是安全的。
    private fun installLoadClassHook() {
        val clz = ClassLoader::class.java
        val afterLoad = XposedInterface.Hooker { chain ->
            val args = chain.args
            val name = if (args.size > 0) args[0] else null
            if (!(name is String) || !FORCE_ON_LOAD.contains(name)) return@Hooker chain.proceed()
            val result = chain.proceed()
            if (result is Class<*>) patchClass(result)
            result
        }
        hookMethod(clz, "loadClass", afterLoad, String::class.java)
        hookMethod(clz, "loadClass", afterLoad, String::class.java, java.lang.Boolean.TYPE)
    }

    private fun installApplicationAttachHook(cl: ClassLoader) {
        val app = findClass("android.app.Application", cl) ?: run {
            log(Log.WARN, TAG, "android.app.Application not found")
            return
        }
        hookMethod(
            app,
            "attach",
            XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                try {
                    val args = chain.args
                    val ctx = if (args.size > 0) args[0] as? Context else null
                    forceAll(cl)
                    forceAll(HookEntry::class.java.classLoader)
                    forceAll(ClassLoader.getSystemClassLoader())
                    if (ctx != null) forceAll(ctx.classLoader)
                    val loaders = arrayOf(cl, HookEntry::class.java.classLoader, ClassLoader.getSystemClassLoader())
                    var i = 0
                    while (i < loaders.size) {
                        val c = findClass(ISLAND_ANIM_CONTROLLER, loaders[i])
                        if (c != null) patchIslandAnim(c)
                        i++
                    }
                } catch (t: Throwable) {
                    log(Log.WARN, TAG, "Application.attach post hook failed: $t")
                }
                result
            },
            Context::class.java
        )
    }

    // ------------------------------------------------------------------
    // 类 patch
    // ------------------------------------------------------------------

    private fun patchIslandAnim(clazz: Class<*>) {
        val key = clazz.name + "#anim"
        if (!HOOKED.add(key)) return
        val targets = clazz.declaredMethods.filter {
            it.name == "freeformAnimDoing" || it.name.startsWith("access\$freeformAnimDoing")
        }
        for (m in targets) {
            try {
                hook(m).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept { chain ->
                    try {
                        chain.proceed()
                    } catch (t: Throwable) {
                        if (t !is IllegalArgumentException) throw t
                        val msg = t.message ?: ""
                        if (msg.indexOf("scale", 0, true) < 0) throw t
                        log(Log.INFO, TAG, "swallowed '$msg' in ${chain.executable.name}")
                        val executable = chain.executable
                        val returnType = if (executable is Method) executable.returnType else null
                        if (returnType == java.lang.Boolean.TYPE) {
                            false
                        } else if (returnType == java.lang.Integer.TYPE) {
                            0
                        } else if (returnType == java.lang.Long.TYPE) {
                            0L
                        } else {
                            null
                        }
                    }
                }
                log(Log.INFO, TAG, "hooked ${clazz.simpleName}.${m.name} swallow")
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "hook ${m.name} failed: $t")
            }
        }
        if (targets.isEmpty()) {
            log(
                Log.INFO,
                TAG,
                "no freeformAnimDoing in ${clazz.name}: ${clazz.declaredMethods.map { it.name }}"
            )
        }
    }

    private fun forceAll(loader: ClassLoader?) {
        if (loader == null) return
        for (name in FORCE_ON_LOAD) {
            val clazz = findClass(name, loader) ?: continue
            patchClass(clazz)
        }
    }

    private fun patchClass(clazz: Class<*>) {
        // SystemUI 折叠/大屏开关打开时，不再把大屏字段强制成 false ——
        // 保留设备真实的大屏值（平板为 true），让 SystemUI 主体（控制中心 /
        // 状态栏）横屏走平板/折叠大屏布局。岛插件继续由 getIS_TABLET() 的
        // 按调用方 hook 读到 false，保证岛的修复不受影响。
        if (!systemUiFold) forceBoolFields(clazz)
        if (foldEffective) forceFoldFields(clazz)
        hookTabletGetters(clazz)
    }

    private fun hookTabletGetters(clazz: Class<*>) {
        val key = clazz.name + "#patched"
        if (!HOOKED.add(key)) return

        // getIS_TABLET / getForceVertical 是岛插件与 SystemUI 主体共用的全局方法：
        //   岛插件必须读 false → 保持手机灵动岛；
        //   控制中心横屏布局必须读 true → 平板/折叠大屏样式（磁片铺开 + 媒体横排）。
        // 两者不能统一成一个值。systemUiFold 打开时按调用栈区分：岛相关包返回 false，
        // 其余保留设备真实返回值。systemUiFold 关闭时按旧逻辑无条件 false。
        // 回调只用 java.lang 原生 API（Thread.getStackTrace / String.indexOf），不加载
        // Kotlin stdlib 新类，避免在 loadClass hook 链中递归死锁（见 installLoadClassHook）。
        if (clazz.name == "miui.systemui.util.CommonUtils") {
            val islandHit = AtomicBoolean(false)
            val tabletHooker = XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                if (java.lang.Boolean.TRUE != result) {
                    result
                } else if (!systemUiFold || isIslandCaller()) {
                    if (systemUiFold && islandHit.compareAndSet(false, true)) {
                        log(Log.INFO, TAG, "getIS_TABLET by caller: island -> false")
                    }
                    java.lang.Boolean.FALSE
                } else {
                    result
                }
            }
            hookMethod(clazz, "getIS_TABLET", tabletHooker)
            hookMethod(clazz, "getForceVertical", tabletHooker)
            log(
                Log.INFO, TAG,
                if (systemUiFold) "hooked CommonUtils tablet getters by caller (island->false)"
                else "hooked CommonUtils tablet getters -> false (always)"
            )
        }

        // isDynamicIslandPadNoPropOnce = getIS_TABLET() && ...
        if (clazz.name == "miui.systemui.dynamicisland.DynamicIslandUtils") {
            val m = clazz.declaredMethods.firstOrNull {
                it.name == "isDynamicIslandPadNoPropOnce" && it.parameterTypes.size == 1
            }
            if (m != null) {
                try {
                    hook(m).intercept { chain ->
                        val result = chain.proceed()
                        if (java.lang.Boolean.TRUE == result) java.lang.Boolean.FALSE else result
                    }
                    log(Log.INFO, TAG, "hooked isDynamicIslandPadNoPropOnce -> false")
                } catch (t: Throwable) {
                    log(Log.WARN, TAG, "hook padNoPropOnce failed: $t")
                }
            }
        }

        // SystemUI 独立折叠开关：这三个 getter 在 SystemUI dex 里被状态栏 / 控制中心
        // 直接调用，且读的是 static 字段（Android 17 上反射强制可能失败）。直接短路返回
        // true，保证 SystemUI 侧折叠分支一定生效，不依赖字段写入是否成功。
        if (systemUiFold && clazz.name == "com.miui.utils.configs.MiuiConfigs") {
            val alwaysTrue = XposedInterface.Hooker { _ -> java.lang.Boolean.TRUE }
            hookMethod(clazz, "isFoldableDevice", alwaysTrue)
            hookMethod(clazz, "isFoldLargeScreenAndNotPad", alwaysTrue, Context::class.java)
            hookMethod(clazz, "isPadOrFoldLargeScreen", alwaysTrue, Context::class.java)
            log(Log.INFO, TAG, "hooked MiuiConfigs fold getters -> true")
        }
    }

    private fun forceBoolFields(clazz: Class<*>) {
        val names = BOOL_FALSE[clazz.name] ?: return
        for (n in names) forceField(clazz, n, false)
    }

    private fun forceFoldFields(clazz: Class<*>) {
        val names = FOLD_FIELDS[clazz.name] ?: return
        for (n in names) forceField(clazz, n, true)
    }

    private fun forceField(clazz: Class<*>, name: String, value: Boolean) {
        val field: Field = try {
            clazz.getDeclaredField(name)
        } catch (_: NoSuchFieldException) {
            return
        }
        field.isAccessible = true
        val cur = try {
            field.getBoolean(null)
        } catch (_: Throwable) {
            return
        }
        if (cur == value) return

        // 去掉 final 后再 set（部分系统可用）
        try {
            val modifiersField = Field::class.java.getDeclaredField("modifiers")
            modifiersField.isAccessible = true
            modifiersField.setInt(field, field.modifiers and Modifier.FINAL.inv())
        } catch (_: Throwable) {
        }
        try {
            field.setBoolean(null, value)
            if (field.getBoolean(null) == value) {
                log(Log.INFO, TAG, "${clazz.name}.$name forced $value via Field")
                return
            }
        } catch (_: Throwable) {
        }

        // 反射 Unsafe 兜底
        try {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val theUnsafe = unsafeClass.getDeclaredField("theUnsafe")
            theUnsafe.isAccessible = true
            val unsafe = theUnsafe.get(null)
            val offset = unsafeClass
                .getMethod("objectFieldOffset", Field::class.java)
                .invoke(unsafe, field) as Long
            unsafeClass
                .getMethod(
                    "putBoolean",
                    Any::class.java,
                    Long::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                )
                .invoke(unsafe, null, offset, value)
            val now = try {
                field.getBoolean(null)
            } catch (_: Throwable) {
                value
            }
            if (now == value) {
                log(Log.INFO, TAG, "${clazz.name}.$name forced $value via Unsafe")
                return
            }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "${clazz.name}.$name unsafe failed: $t")
        }
        log(Log.WARN, TAG, "${clazz.name}.$name force failed")
    }

    // ------------------------------------------------------------------
    // 调用方判定
    // ------------------------------------------------------------------

    // getIS_TABLET() 被岛插件和控制中心共用，按调用栈里是否出现岛相关类来区分。
    // 只用 java.lang 原生 API：回调运行在 loadClass hook 链中，任何 Kotlin stdlib
    // 首次类加载都会递归死锁（实机 ANR 已证实），这里绝不能调用 Kotlin 扩展。
    private fun isIslandCaller(): Boolean {
        val stack = Thread.currentThread().stackTrace
        var i = 0
        while (i < stack.size) {
            val n = stack[i].className
            if (n.indexOf("dynamicisland", 0, true) >= 0 ||
                n.indexOf("DynamicIsland", 0, true) >= 0 ||
                n.indexOf("notification.island", 0, true) >= 0 ||
                n.indexOf("DynamicIslandController", 0, true) >= 0 ||
                n.indexOf("DynamicIslandWindowAnim", 0, true) >= 0
            ) {
                return true
            }
            i++
        }
        return false
    }

    // ------------------------------------------------------------------
    // 反射小工具
    // ------------------------------------------------------------------

    private fun findClass(name: String, loader: ClassLoader?): Class<*>? = try {
        if (loader == null) Class.forName(name) else Class.forName(name, false, loader)
    } catch (_: Throwable) {
        null
    }

    private fun findMethod(clazz: Class<*>, name: String, vararg types: Class<*>): Method? {
        var c: Class<*>? = clazz
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, *types)
            } catch (_: NoSuchMethodException) {
                c = c.superclass
            }
        }
        return null
    }

    private fun hookMethod(
        clazz: Class<*>,
        name: String,
        hooker: XposedInterface.Hooker,
        vararg types: Class<*>
    ) {
        val m = findMethod(clazz, name, *types) ?: run {
            log(Log.WARN, TAG, "method ${clazz.name}.$name not found")
            return
        }
        try {
            hook(m).intercept(hooker)
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "hook ${clazz.name}.$name failed: $t")
        }
    }
}
