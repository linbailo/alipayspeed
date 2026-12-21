# 极速支付宝（TokClaimLSP）v1.3

独立 LSPosed 模块，包名 `com.dsh.tokclaim`，支付宝作用域。

v1.3 按“极速支付宝”的定位整理了界面和命名：

- 应用/模块名改为 **极速支付宝**
- 隐藏首页、隐藏日志
- 设置页只保留 **功能** 区块；原来的“定时与唤醒”“模块信息”隐藏
- “性能”改名为“功能”
- 删除设置界面的“参考强开支付宝极速模式”文字
- 设置界面的吱口令编辑已在 v1.2 删除，继续使用内置的已测试口令

## 界面

模块 App 打开后直接进入设置页，只显示：

- 顶部栏：极速支付宝 + Hook 状态
- **功能**：强制开启支付宝极速模式开关

首页、日志、底部导航、定时与唤醒、模块信息、吱口令编辑均已隐藏或移除。隐藏的 DOM 仍存在，便于后续恢复；界面不会展示。

极速模式开关默认 **开**；修改后需要重启支付宝生效，界面会提示。

## 极速模式

- 参考/嵌入用户提供的“强开支付宝极速模式 1.0.0”代码；本版把它作为 `classes2.dex`（源码包里的 `qj_classes.dex`）打包，开启时在支付宝主进程调用其 `MainHook.handleLoadPackage`。
- 它会在支付宝的 degrade 判定、系统状态、SharedPreferences、冷启动复查等层强制极速模式；关闭时不加载这段代码。
- 开关状态保存在模块 App，并通过 `ACTION_SPEED` 同步到支付宝进程的 `tokclaim_speed` prefs。
- 支付宝冷启动时会直接读取自己的 `tokclaim_speed` prefs（模块 App 的开关状态）决定是否加载；因此修改后需要重启支付宝。
- 日志里会显示 `[speed] 极速模式：已启用/关闭`；嵌入代码内部日志走 `AlipaySpeed` logcat。
- 嵌入代码原来是独立 LSPosed 模块，min Xposed API 93；本模块 `xposedminversion` 已提升到 93。

## 后台仍保留的功能

为了保持原有使用方式，本版**只隐藏界面**，代码里仍保留：

- 吱口令自动领取（搜索 → sns.sign → receiveWithBenefits）
- 每天 01:00 / 07:00 的 App 滚动闹钟 + 支付宝进程内 60 秒心跳、启动补签和失败退避
- 模块 App 的日志落盘与广播

如果这个“极速支付宝”版本要提交到 LSPosed 模块仓库，请确保 README/描述和源码如实说明这些后台功能；如果需要**纯极速版本**，应另做一个移除吱口令/定时后台的构建。

## 安装

1. 安装 `TokClaimLSP-1.3-20261221-release.apk`。
2. 当前安装的 `com.dsh.tokclaim` 是旧调试签名 1.0，换签名需先卸载旧版；卸载会清掉 App 内日志。
3. LSPosed 管理器启用“极速支付宝”；`xposedscope` 已声明，作用域默认预选支付宝。
4. 强停支付宝后重新打开。支付宝冷启动时会按极速模式开关加载。
5. 到 01:00 / 07:00 后台定时领取仍会运行（界面已隐藏，日志在 App 内部 `tokclaim.log`）。

## 上传 LSPosed 仓库

按 Xposed-Modules-Repo / LSPosed 模块仓库的要求，公开源码仓库和模块仓库需要：

- `README.md`
- `SUMMARY`（一行简介）
- `SOURCE_URL`（公开源码仓库 URL）
- `LICENSE`
- 一个有效 GitHub Release，tag 名为 `VersionCode-VersionName`（本版为 **`4-1.3`**），Release 附件包含 APK
- 包名 `com.dsh.tokclaim`；提交到 `https://modules.lsposed.org/submission/`

本源码包已放 `SUMMARY`、`LICENSE`、`SOURCE_URL` 和 `UPLOAD_CHECKLIST.md`。源码仓库：https://github.com/linbailo/alipayspeed 。

注意：嵌入的 `qj_classes.dex` 来自“强开支付宝极速模式 1.0.0”附件；上传前请确认该部分的源码/授权也能随仓库提供或注明来源。仓库如果要求全部源码，需要把该部分源码一并公开。

## 专属签名

已用同一专属 release 密钥签名：

- Keystore：`tokclaim-release.jks`，alias `tokclaim`，PKCS12，RSA 4096，SHA256withRSA，10000 天
- 证书：`CN=TokClaimLSP, OU=DSH, O=DSH, L=Beihai, ST=Guangxi, C=CN`
- SHA-256：`19:9D:BA:C2:E1:28:67:FD:05:E0:7C:F9:3F:C7:D4:BE:F3:E4:FD:B8:B5:1B:BF:35:2A:34:48:1E:8F:64:88:CE`
- 密码与说明在签名包 `SIGNING.md` / `keystore.pass`

从 1.0 release 以后升级都必须继续使用这个 keystore、alias 和密码，否则不能覆盖安装。

## 本机测试背景

LSPilot 的 `TokClaimHook` 在 2026-12-21 00:34 本机测试过：uid `2088022798346603`，搜索到“赚钱红包”，`sns.sign` 返回 SUCCESS，`receiveWithBenefits` 返回 `00104058 有券未核销`。本模块的 Java 代码按该链路移植；设置界面隐藏后仍使用内置的已测试口令。

## 注意

- 本模块只在支付宝主进程执行吱口令领取逻辑；极速模式代码由支付宝进程加载。
- 吱口令卡片可能返回“同人校验”“有券未核销”“用户手机号为空”等业务失败，这些是支付宝返回。
- 建议停用 LSPilot 里旧的 `TokClaimHook`；`QrClaimHook` 如果保留，不要删除它的 `claim_done.flag`。
- 源码包使用 Android SDK 34、传统 Xposed API 82 编译；APK 的 `xposedminversion` 为 93。
