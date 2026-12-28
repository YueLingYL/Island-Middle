# Island Middle

LSPosed 模块：让平板（HyperOS）的灵动岛缩小态 / 展开态走手机、折叠屏路径。

## 功能

- 拦截 `ro.build.characteristics`（单参 / 两参 `SystemProperties.get`），使插件侧 `IS_PAD = false`
- 兜底写入 `MiuiConfigs.IS_PAD = false`
- Hook 插件 `CommonUtils.getIS_TABLET` / `getForceVertical`（岛插件调用方返回 `false`，SystemUI 主体保留设备真实值）与 `isDynamicIslandPadNoPropOnce`（强制 `false`）
- Hook `ClassLoader.loadClass` 与 `Application.attach`，在类加载后强制刷新，覆盖 `static final` 缓存
- 支持「手机逻辑 / 折叠屏逻辑」切换：折叠屏模式伪造 `persist.sys.muiltdisplay_type=2`、`persist.sys.multi_display_type=0x13`，并强制 `IS_FOLD` / `IS_FOLDABLE = true`
- 「SystemUI」新标签页提供独立开关「SystemUI 也走折叠屏」：与岛的模式解耦，额外伪造 `persist.miui.is_fold_with_large_aspect_ratio`、短路 `MiuiConfigs` 折叠判定方法，并把 `MiuiFoldStateRepositoryImpl.isFolded` 强制为已展开；**同时不再把 `IS_PAD`/`IS_TABLET`/`USING_LARGE_SCREEN` 强制成 false**（这些字段原本为修岛而全局改 false，会让 SystemUI 主体横屏退回手机布局），让控制中心横屏保持平板大屏布局；`getIS_TABLET` 改为按调用栈区分，岛插件读 `false`（手机岛），控制中心读真实值（平板布局），两者同时成立
- 模块 App 提供开关、设备逻辑切换、状态查看与 root 强停 SystemUI（使 Hook 立即重载）
- 配置通过 XposedService 的 RemotePreferences 传递，不再依赖 New XSharedPreferences / 全局可读 XML

## 要求

- LSPosed 2.x（libxposed modern API 101/102）
- HyperOS 3 及以上
- 作用域：`com.android.systemui`
- `settings get global support_dynamic_island` 返回 `1`

## 安装

1. 安装 Release 中的签名 APK
2. 在 LSPosed 中启用模块并勾选作用域 `com.android.systemui`
3. 强停 SystemUI（模块 App 内置按钮，或自行 `killall com.android.systemui`）

## 构建

```bash
./gradlew assembleDebug     # 调试
./gradlew assembleRelease   # 签名 Release（需 keystore.properties）
```

签名配置见 `keystore.properties`（不入库），字段：`storeFile` / `storePassword` / `keyAlias` / `keyPassword`。

## 贡献者

- 感谢 Agent！

## 说明

- 仅处理给定 `MiuiSystemUI.apk` / 插件逻辑，不改包签名
- 岛窗口由 `miui.systemui.plugin` 绘制，本模块在 SystemUI 进程内影响插件分支

## 许可证

Copyright (C) 2026 YueLingYL

本项目采用 GNU General Public License v3.0（GPL-3.0）开源，完整条款见 [LICENSE](LICENSE)。
SPDX-License-Identifier: GPL-3.0-only

分发基于本项目的修改或衍生作品时，须同样以 GPL-3.0 开源。项目所使用的第三方依赖与构建脚本各自遵循其原有许可证。
