# Hands虚拟副屏实施计划

> 执行方式：使用superpowers:subagent-driven-development分工实施，先验证逻辑，再接入系统，最后独立审查。开发阶段保留本地改动与既有应用身份。2026-12-08用户授权将当前版本更新为2.1.0并推送GitHub；应用身份保持不变。

**目标：**将原Android手机操作原地升级为唯一使用虚拟副屏的控制链，保留原聊天、模型、任务和设置入口。

**架构：**原Hands负责模型与任务循环，统一控制器负责副屏观察、输入、应用打开和控制权。现有Shizuku授权启动受限UserService，App持续消费ImageReader；旧CLI只适配受控协议，失败不回退主屏。用户手动导航、强制专注守护及非UI工具保留各自职责。

**技术栈：**现有Kotlin、Compose、协程、Shizuku13.1.5、Android原生VirtualDisplay/Binder/ImageReader，不新增Gradle模块或迁移数据库。

## 基线与证据

- 源码基线：eab45eef28251c03441cc2efea375661328d6e99。
- 开发分支：codex/hands-vscreen。
- 已带入原工作树17个未提交UI文件，哈希保存在任务outputs/inherited-ui-baseline.json；不得撤销这些改动。
- 上游参考：agent-vscreen@563af31a38ecf2076157aa26c6db7fabe9b668b9，核心MIT。
- 设计规范：任务outputs/Nivo-agent-vscreen-内置方案-2026-12-06.md。
- iQOO真机未连接，全部设备行为只能标待验。

## P0：固定构建环境

- [x] 创建隔离工作树，带入既有UI改动并保存哈希。
- [x] 核对SDK/JDK、Gradle缓存和本地native输入，使用独立Debug签名。
- [ ] 基线Hands测试未成功：沙箱读取R.jar被拒，原始输出已保存；不得算基线通过。后续最终树完整测试已通过。

## P1：控制规则与可信来源

实际文件：`hands/vscreen/policy/`、`ScreenCallRegistry.kt`、`ScreenStartGate.kt`、`ScreenRuntime.kt`及相应测试；在`ExecutionCoordinator.kt`登记和撤销真实shell来源。

- [x] 测试主屏拒绝、旧epoch拒绝、过期租约、停止撤销、快照过期、单任务互斥。
- [x] 实现纯Kotlin控制状态与前置条件，状态查询/建屏不要求已有截图。
- [x] 绑定宿主登记的shell进程与会话，拒绝只凭环境声明的来源。
- [x] 缺身份、强制专注、旧本地数据代次均拒绝自动化。
- [x] 规则与宿主代码进入完整Gradle测试和Android构建。

## P2：显示服务与画面

文件：`hands/vscreen/platform/`内的Binder协议、UserService、客户端、显示及输入适配、帧读取；`AndroidManifest.xml`及R8规则。

- [x] 测试协议参数边界、禁止全局按键、generation一致性。
- [x] 使用现有Shizuku SDK绑定UserService，验证宿主UID/PID和Binder，服务只提供有限操作。
- [x] 实现销毁内容策略、实际flags和所有权核验，无App自有显示后备。
- [x] ImageReader持续排空，按需复制画面，资源释放及失联撤销。
- [x] 副屏IME隐藏策略写入并读回，动作前检查；5项纯规则测试进入完整构建。
- [x] 编译并运行协议测试；显示、焦点、中文和息屏行为待真机。

## P3：原控制链迁移

实际文件：`hands/vscreen/VirtualScreenController.kt`、`VirtualAccessibility.kt`、`ScreenOffloadRouter.kt`、`HandsApps.kt`；旧a11y/Shizuku/Open/Alarm入口及浏览器外跳。旧`ScreenWords`声明未删除，入口回归检查禁止其重新接入。

- [x] 实现定向启动及task/display/package核验，主屏同应用默认等待；应用行为待真机。
- [x] 观察、节点、输入、返回核验副屏与本次观察，控制代次撤销旧输入。
- [x] 禁止全局Home/最近任务/通知栏/电源及任意特权exec绕行。
- [x] 旧CLI适配有等价行为的语法，无法等价的动作返回明确错误。
- [x] 专用通知/闹钟数据、用户手点链接及专注守护保留入口，静态回归通过。
- [ ] 上述普通功能的真实手机交互回归。

## P4：任务循环与原页面

文件：`Hands.kt`、`HandsOperator.kt`、`HandsOffloadHandler.kt`、`HandsPrompt.kt`、`hands/task/`、原`ui/hands/`及必要的聊天/通知接点。

- [x] 测试取消、控制代次、累计预算、检查点恢复不重放；12项真实本地HTTP取消测试通过。
- [x] 原操作循环改用控制器，移除活动主屏胶囊动作与强制拉回App。
- [x] 原Hands页面已接入画面、状态、暂停/继续、接管/交还、停止及应用授权。
- [x] 实现分步目标、有限历史、同run澄清、检查点及新截图完成核验。
- [x] 继续使用原模型配置和历史轨迹读取路径；新增摘要读取受数据代次约束。
- [ ] 复杂任务、模型实际回复与人工接管端到端真机验证。

## P5：生命周期与负载

- [x] 前台服务与通知绑定本次run，停止生成也取消尚未完成的启动。
- [x] 当前息屏统一暂停，不自行点亮手机。
- [x] 缓存上限、按需观察、热保护、宿主失联清理已接入。
- [x] 特权服务另设固定30分钟单调资源期限；6项纯规则测试覆盖暂停不延期和截止边界。
- [x] 权限撤销、进程重启、强制专注拒绝旧动作，规则已测。
- [ ] 厂商冻结、来电、息屏、热状态和长时资源回收的真机验证。

## P6：记录与文档

- [x] 版本化摘要、短期图片缓存、原聊天查询和200条受管理记录上限已接通。
- [x] 可通过原聊天工具整理待办和心得，不自动完成待办或累计专注时长。
- [ ] 尚无保存结果图、直接建立待办或写心得的专用按钮，不能视为完整P6交付。
- [x] 更新中英文GUI/副屏文档、侧栏、NOTICE及CHANGELOG。
- [x] 17个现有语言资源文件均包含51个新副屏键，缺失/重复检查通过。

## P7：验证与交付

- [x] 独立审查并修正已确认的取消、启动归属、资源截止及IME策略缺口。
- [x] 指定三组Gradle测试：最终独立安装变体共1799项，0失败、0错误、2跳过。
- [x] `:app:assembleDebug`通过；最终测试包使用已有`-Pnm.uiTest=true`，arm64-v8a。
- [x] 包名`io.github.nivo.uitest`，版本保持2.0.13(64)，Debug签名核验和APK的16KB打包对齐检查通过。
- [x] 提供本地真机测试包与iQOO清单，未提交、未推送、未改正式下载包。
- [ ] Release混淆、正式签名、覆盖升级与全部真机门禁；当前不能标为正式发布就绪。

## 执行记录

测试和构建日志保存在本次任务outputs/verification下。`integration-final.log`记录1788项中的4个取消异常失败；修复后的`integration-final-fixed.log`通过。加入IME与服务期限后，`isolated-final.log`通过1799项测试并生成最终独立安装包。

最终APK SHA256：`e876be93495271bd7bf752527d400d4c06ee8c1e264628c0dda9192f7ced2358`。包大小78,536,932字节。包内的正式版本配置没有变更，后缀来自现有Debug构建属性。

本计划区分代码完成、构建通过与真机验收；未勾选项均未声称完成。型号及OriginOS/Android版本尚未取得。
