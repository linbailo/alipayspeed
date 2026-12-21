# 极速支付宝（TokClaimLSP）v2.0

独立 LSPosed 模块，包名 `com.dsh.tokclaim`，支付宝作用域。

> 版本规则：版本号从 **2.0** 起采用 `主版本.次版本`；次版本范围 **0~10**，到 10 后进位到下一个主版本（如 2.10 → 3.0），不再出现 1.17 这种右侧超过 10 的版本号。

v2.0 从 2.0 重新编号（右侧次版本最多 10）；功能沿用 v1.17：

- 删除定时任务，改为打开支付宝/回首页/切换账号时执行
- 成功码 00104063/00104058 及原有成功；同账号当日成功后跳过

v1.17 按你的要求删除定时任务，改为打开支付宝/切换账号时执行：

- 删除 App 侧 01:00/07:00/16:00/22:00 定时闹钟、恢复/重排链、支付宝内 60 秒心跳和定时补签
- 打开支付宝主进程时、或从后台切回首页时自动尝试领取一次；切换支付宝账号时再尝试一次
- 每个账号每天只成功一次：同账号当天已成功则后续打开/换号回来都跳过
- 成功判断：原 `success=true` / `00100000`，以及你指定的 **00104063、00104058**
- 成功记录保存在支付宝进程的 `tokclaim_daily` prefs，按 `yyyyMMdd + 账号 uid` 区分；午夜自动失效
- 账号切换检测改为被动 hook `CommonUtils.getUserId()/TLCommonUtils.getUserId()` 的返回值，不主动调用（避免 v1.12 的白屏）
- 旧版本残留闹钟会在 App 打开/收到日志/覆盖安装/开机时取消

v1.16 按本地 BYD 项目补“到点真正拉起支付宝”：

- 之前 AppAlarm 只给支付宝旧导出接收器发广播；12.12.66 的 `ButtonBroadcastReceiver` 已不存在（LSPosed 日志里是 ClassNotFoundException），所以不打开支付宝时定时任务不会被唤醒
- 参考 BYD 的 `AppAlarm` + `WebBridge.bringWechatToFront`：闹钟先唤醒模块 App，然后 App 用 `getLaunchIntentForPackage()` + `startActivity` 拉起支付宝
- 另外在 `ScheduleReceiver` 收到定时点后，额外排一个 1 秒后的 `AlarmManager` + `PendingIntent.getActivity`，直接指向支付宝启动 Activity。这样即使 App 在后台被 ROM 拦截 startActivity，系统闹钟 PendingIntent 仍会把支付宝拉起来
- 广播唤醒支付宝的旧链路仍保留作为备份
- 定时点仍为 01:00 / 07:00 / 16:00 / 22:00；启动 Activity 的闹钟在定时点 +1 秒触发

v1.15 进一步修复开启简洁后闪烁：

- 你提供的 LSPosed 日志显示 `Tab3Helper.init`、`prepareWidgetGroupDefinitions` 在约 2.5 秒内被反复调用（同一个支付宝进程），不是 Tab 刷新一次，而是 Tab 初始化循环
- 这个循环来自 v1.7 后加入的 `Tab3Helper.queryIsLifeTabUserClose()` Hook：它把本地判断强制为 true，而服务端 `AlipayLifeTabControlFlag` 仍是 T（开启视频），两者不一致时支付宝 Tab3Helper 反复重新初始化
- LSPilot 的 AlipaySimplify ④ 只调用 `saveUserSwitchConfig(F)`，**没有** hook `queryIsLifeTabUserClose`；v1.15 按参考插件删除这个 Hook
- 视频页仍通过服务端 F/T 控制；Tab 裁剪/刷新和 BizConfig 优化分支保留

v1.14 按 LSPilot 项目解决“开启简洁后首页消息卡片闪烁”：

- LSPilot 的原解决方式：不要让启动中途/运行中重建 TabHost；只在 `Tab3Helper.init`（启动完成）后走 `reloadTabHost(false,true,true)` 优化分支，并 hook `BizConfig.isOptimizeTabRefresh()` 为 true，避免 `refreshTabBar()` 全量重建导致首页「最近消息」卡片重复
- 之前的 v1.13 虽然已经有优化分支和 `isOptimizeTabRefresh` Hook，但模块 App 运行时切换简洁模式会立刻 `armAndRefresh`/裁剪 Tab，绕过了“启动完成”这个闸门；运行中重建仍然会让首页卡片闪动
- v1.14 运行中开关简洁模式时不再立即裁剪/重建 TabHost，也不立即恢复 Tab；Tab 裁剪/恢复和视频 F 统一在下次支付宝启动时按启动逻辑执行（启动时仍走优化分支）
- 我的页管理恢复仍保留；运行中开启时我的页/视频 Hook 先更新，Tab 和视频页管理 UI 下次启动完全生效

v1.13 回滚 v1.12 的换号检测：

- v1.12 在 Tab 构建、MyTab hook、视频 hook 和启动阶段调用 `CommonUtils.getUserId()` / `TLCommonUtils.getUserId()`，导致打开支付宝白屏
- v1.13 撤掉全部换号检测和相关状态清理，回到 v1.11 的稳定逻辑
- 仍保留 v1.11 的 16:00 / 22:00 定时任务，以及 v1.10 的我的页 allAppIds 全关/全开、v1.9 的视频恢复和 Tab 优化刷新
- 换号闪烁问题先不在这版处理，等确认安全方案后再做

v1.12 修复支付宝换号后界面异常闪烁：

- 简洁模式的“我的页/视频”原状态、原始 MyTab 模型、待恢复视频标记原来是按支付宝进程保存的，换号后仍沿用旧账号数据，导致新账号我的页/视频相关 Hook 反复套用旧 ID，表现为换号后界面闪动/异常
- v1.12 通过 `CommonUtils.getUserId()` / `TLCommonUtils.getUserId()` 检测支付宝账号；账号变化时清空旧账号的我的页原始开关、allAppIds 集合、原始 MyTab 模型、视频原状态和待恢复视频标记，并用新账号重新抓取/应用
- App 侧的定时任务、简洁模式总开关不变；换号后不需要重启模块

v1.11 定时任务新增 **16:00 / 22:00** 两个时段：

- App 侧滚动闹钟：01:00 / 07:00 / 16:00 / 22:00
- 支付宝内模块心跳：同一组四个时段，每个时段按 `日期+时段` 独立记录状态；即使前一个时段失败/正在重试，下一个时段到点仍会执行一次
- 启动补签、失败退避仍保留（单个时段 1 小时重试窗口；失败不会阻止下一个时段）

v1.10 修“我的页管理”越改越不全的问题：

- v1.6 当时能工作是因为 `showAppIds` 里还保留着当前显示的开关；反复开关后，已关闭的开关离开 `showAppIds`，只留在 `hideAppIds`/`allAppIds`
- v1.6~v1.9 都优先使用 `showAppIds`，所以一旦部分开关关闭，后续就无法再知道那些已消失的开关，导致越改越不全部关闭/打开
- v1.10 不再用 `showAppIds` 作为完整集合，改用 `allAppIds` 作为完整开关集合；同时对 `showAppIds` 和 `allAppIds` 里的 `appSwitch` 都强制 false
- 反复开关时每次都能把全部开关关闭/全部打开

v1.9 修复 v1.7 的视频频道 Hook 在关闭时强制打开视频 Tab，导致首页消息卡片被重建/闪烁、无法点击：

- `queryIsLifeTabUserClose()` 只在简洁模式开启时强制 true（关闭视频频道）；关闭简洁模式时不再强制 false，不在当前进程立刻重建视频 Tab
- 关闭简洁模式时不再立即发 `AlipayLifeTabControlFlag=T`，改为写入 `video_restore_pending`，在**下次支付宝启动**后再恢复视频页管理开启
- 保留 v1.8 的 `BizConfig.isOptimizeTabRefresh()` 始终 true，Tab 刷新走优化分支
- 保留 v1.6 的我的页管理全关/全开修复

v1.8 修复 v1.7 关闭简洁模式后首页消息卡片闪烁/界面异常：

- v1.7 只新增了视频频道 hook 和 `restoreVideo` 发 T；没有改首页消息卡片代码
- 关闭简洁模式时视频/生活 tab 重新出现，支付宝会刷新 TabHost；v1.6 里 `BizConfig.isOptimizeTabRefresh()` 只在简洁模式开启时强制 true，关闭后走全量刷新，首页「最近消息」卡片被重建/重复，表现为闪一下/界面异常
- v1.8 按参考 AlipaySimplify 的做法，`BizConfig.isOptimizeTabRefresh()` 始终强制 true，刷新走复用首页/我的实例的优化分支

v1.7 修视频频道入口（生活/视频 tab）不能全部关闭/打开：

- 参考插件 ④ 的 `AlipayLifeTabControlFlag` 服务端开关：开启发 F，关闭发 T
- 额外 hook `Tab3Helper.queryIsLifeTabUserClose()`：简洁模式开 → true（视频频道关闭），关闭 → false（视频频道打开）
- 关闭时除恢复 Tab 列表、撤掉视频强制外，还会把视频页管理服务端恢复为开启
- 底部 Tab 裁剪/恢复逻辑不变

v1.6 继续修“我的页管理”全部关闭/全部打开问题：

- 除了参考插件的 `String.valueOf` 正则，还读取 `QueryAppConfigInfoResp.showAppIds/allAppIds` 的对象字段，抓全所有开关项
- 打开时对 `showAppIds` 的 `appSwitch` 也强制为 false，并同时写本地模型 + 调 `modifyAppConfigInfo`
- `getMyTabSetting` 本地模型也可触发一次全关，避免只等 `queryAppConfigInfo` 时开关没全灭
- 关闭时用抓到/保存的完整开关列表，恢复 `openAppIds` 全部并清空 close/hide；同时恢复原始模型
- `getMyTabSetting` / RPC 钩子增加延迟重试，避免早期类还没加载导致钩子没挂上

v1.5 修复默认值和恢复逻辑，并严格按本机 LSPilot 的 AlipaySimplify 插件实现简洁模式：

- 简洁模式默认 **开**（旧版升级也一次性迁移为开）
- “我的页管理”只在真正抓到 `queryAppConfigInfo` 的开启项后才同时强制本地显示；不再在启动时提前把本地 `getMyTabSetting` 改成全关，避免“设置显示关闭但「我的」页还显示更多服务”
- 关闭时优先恢复查询时保存的**原始 MyTab 模型**（含原开关/原 openAppIds/showAppIds），不是只发 openAppIds
- 视频页恢复开启前读到的原始状态；Tab/AI 恢复原状

v1.4 新增 **简洁模式** 开关（参考本机 LSPilot 的 AlipaySimplify 插件）：

- 开启：底部 Tab 只保留首页/我的、关闭 AI 入口、视频页、我的页管理
- 关闭：恢复 Tab、撤掉 AI Hook、恢复视频页，并尝试把“我的页管理”的原开关打开
- 默认 **关**；切换后部分界面可能需要重启支付宝才能完全生效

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
- **功能**：强制开启支付宝极速模式开关、简洁模式开关

首页、日志、底部导航、定时与唤醒、模块信息、吱口令编辑均已隐藏或移除。隐藏的 DOM 仍存在，便于后续恢复；界面不会展示。

极速模式开关默认 **开**；修改后需要重启支付宝生效，界面会提示。

## 极速模式

- 参考/嵌入用户提供的“强开支付宝极速模式 1.0.0”代码；本版把它作为 `classes2.dex`（源码包里的 `qj_classes.dex`）打包，开启时在支付宝主进程调用其 `MainHook.handleLoadPackage`。
- 它会在支付宝的 degrade 判定、系统状态、SharedPreferences、冷启动复查等层强制极速模式；关闭时不加载这段代码。
- 开关状态保存在模块 App，并通过 `ACTION_SPEED` 同步到支付宝进程的 `tokclaim_speed` prefs。
- 支付宝冷启动时会直接读取自己的 `tokclaim_speed` prefs（模块 App 的开关状态）决定是否加载；因此修改后需要重启支付宝。
- 日志里会显示 `[speed] 极速模式：已启用/关闭`；嵌入代码内部日志走 `AlipaySpeed` logcat。
- 嵌入代码原来是独立 LSPosed 模块，min Xposed API 93；本模块 `xposedminversion` 已提升到 93。

## 简洁模式（v1.6）

参考 `LSPilot/Plugin/AlipaySimplify`，在模块里移植了四件事：

1. 底部 Tab 只保留「首页 20000002」+「我的 20000004」；等 Tab3Helper.init 后调用 `reloadTabHost(false,true,true)` 轻量重建
2. AI 入口强制关闭：`HomeStatusServiceImpl.isShowAiBar/isSupportRightSlip`、`AiTabManager.isShowAiBar/JinniModeBarStyleWithINT`、`VersionCenter.isShowAiBar`
3. 我的页管理全关：hook `queryAppConfigInfo` 抓 `appSwitch=true` 的 appId，调用 `modifyAppConfigInfo`；同时替换本地 `getMyTabSetting`
4. 视频页管理关闭：`saveUserSwitchConfig(AlipayLifeTabControlFlag=F)`

开关在模块 App 的“功能”里，默认开。开启/关闭通过 `ACTION_SIMPLIFY` 广播到支付宝主进程；模块会在支付宝里持久化简洁模式状态、原“我的页”开关列表和原视频页状态。

关闭时的恢复：

- Tab：恢复简洁模式开启前的 Tab 列表并重建；如果界面没恢复，重启支付宝
- AI：撤掉强制 Hook，重新显示 AI tab view；底层用户设置没有修改
- 视频：恢复开启前读到的 `queryIsLifeTabUserClose` 状态（读不到时按“未关闭”恢复为 T）
- 我的页管理：用原始 MyTab 模型恢复，同时把抓到/保存的全部开关写入 `openAppIds`，清空 `closeAppIds`/`hideAppIds`（即全部打开）。更新本地并调 `modifyAppConfigInfo`。如果服务端仍拒绝，需要在“我的 → 设置 → 我的页管理”手动重新打开

注意：

- **使用本模块简洁模式前，先停用 LSPilot 里的 `AlipaySimplify` 和 `AlipayTabTrim`**，否则两套插件会互相重新裁剪/恢复。旧 `TokClaimHook` 也建议停用。
- 我的页管理是在打开“我的”页触发 `queryAppConfigInfo` 时才关闭；不是开关一开就立刻改服务端。
- 底部 Tab 的裁剪/恢复在支付宝启动和切换时完成，最稳妥是强停支付宝后重新打开。
- `我的页管理` 的服务端恢复（`openAppIds`）是尽力而为；源码和 README 里的字段来自参考插件对关闭请求的抓包。

## 后台仍保留的功能

为了保持原有使用方式，本版**只隐藏界面**，代码里仍保留：

- 吱口令自动领取（搜索 → sns.sign → receiveWithBenefits）
- 定时任务已删除：不再使用 App 闹钟和 60 秒心跳；改为打开支付宝主进程时尝试一次、切换账号时再尝试一次；同账号当天成功则跳过
- 模块 App 的日志落盘与广播

如果这个“极速支付宝”版本要提交到 LSPosed 模块仓库，请确保 README/描述和源码如实说明这些后台功能；如果需要**纯极速版本**，应另做一个移除吱口令/定时后台的构建。

## 安装

1. 安装 `TokClaimLSP-2.0-20261221-release.apk`。
2. 当前安装的 `com.dsh.tokclaim` 是旧调试签名 1.0，换签名需先卸载旧版；卸载会清掉 App 内日志。
3. LSPosed 管理器启用“极速支付宝”；`xposedscope` 已声明，作用域默认预选支付宝。
4. 强停支付宝后重新打开。支付宝冷启动时会按极速模式/简洁模式开关加载。建议先在 LSPilot 停用 AlipaySimplify / AlipayTabTrim。
5. 不再有定时任务。打开支付宝主进程或从后台切回首页时会自动尝试领取一次；切换支付宝账号时再尝试一次；同账号当天已成功（含 00104063/00104058）则跳过，失败则下次打开/换号继续。

## 上传 LSPosed 仓库

按 Xposed-Modules-Repo / LSPosed 模块仓库的要求，公开源码仓库和模块仓库需要：

- `README.md`
- `SUMMARY`（一行简介）
- `SOURCE_URL`（公开源码仓库 URL）
- `LICENSE`
- 一个有效 GitHub Release，tag 名为 `VersionCode-VersionName`（本版为 **`20-2.0`**），Release 附件包含 APK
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
