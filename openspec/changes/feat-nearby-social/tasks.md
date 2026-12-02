# 任务清单：近场社交

代码级说明见 [implementation.md](implementation.md)（下文 §n 指它的章节）。每项带单测；界面文字 13 种语言，`python3 tools/i18n/translations.py check` 与 `StringResourcesTest` 通过。

## 0. P0 身份与 agent 档案

- [x] 0.1 Ed25519 身份密钥生成与签名 / 验签 / 序列化恢复（`:peer` Identity + app PeerPrefs 落盘）
- [x] 0.2 Agent 档案数据模型与 CRUD：人格、前置 system prompt、能力清单、模型服务商、apikey（内存实现）
- [x] 0.3 通讯录（好友关系）数据模型（Contact + AgentRef 名片快照，只含公开信息）
- [x] 0.4 名片 UI：好友列表 + 名片页（设置入口，13 语言）
- [x] 0.5 我的 agent 管理 UI：内置默认 chief agent「Mika」+ 创建 / 编辑自定义 agent（提交 46f3a2ad、ceb9b236）
- [x] 0.6 身份按新规则重建：原始公钥派生 ID、RAW 签名、`PublicIdentity` 验签；ID 派生测试向量（§2.1；用 Tink 原始 Ed25519 原语，RFC 8032 向量）
- [x] 0.7 存储换成 `files/peer/` 加密文件：`PeerRuntime`（MikaApp 单例）持有 `IdentityVault`（`KeystoreKeyCipher` 包装私钥）与 `FilePeerStore`（`AtomicFiles` 原子写）；读不出进入「身份不可用」不静默换新，可确认后重置；SharedPreferences 一次性迁移；agent 不再单独记归属（§2.2）
- [x] 0.8 agent 模型选择改为 `AgentModel`（跟随 App / 模型配置 / 模型组），编辑页复用 `MainModelSheet` 从已有模型里选、引用失效时提示；登记 `externalConfigReferences`（§2.3；运行时解析在 P2）
- [x] 0.9 主管 agent 不变量：读时必含、不可删；提示词与模型只读；能力只存标签、按语言显示（§2.4）
- [x] 0.10 `FeatureFlags.peers()` 开关（默认关，开发者选项 › 实验里打开），设置首页的好友 / 智能体入口受它控制
- [x] 0.11 CI 加跑 `./gradlew :peer:test`（并入 `core (JVM)` 任务，失败时一并上传报告）

## 1. P1 近场配对与在线

- [x] 1.1 `:peer/crypto`：X25519 临时密钥、SIGMA 式四消息握手、HKDF 密钥派生、6 位安全码；协议规范 + 固定种子测试向量 + 篡改 / 重放 / 中间人用例（§3）
- [x] 1.2 `:peer/crypto` 记录层：长度前缀帧、AES-256-GCM、方向 + 递增序号、帧上限；乱序 / 重放 / 截断用例（§3.4）
- [x] 1.3 `:peer/wire`：信封与 JSON 编解码、P1 消息正文、功能声明、未知类型容错、收方去重（§4；会话 / 中转 / 群的正文随各阶段加）
- [x] 1.4 `:app` 网络：`PeerServer`（只收私有地址、握手名额、失败冷却）、`PeerSocket` / `HandshakeIo`、`PeerLink`（读循环 + 收件箱、心跳、关闭原因）、`LinkRegistry`（每好友一条、重复连接裁决）；本机回环上的双端测试（§5）
- [x] 1.5 `PeerService`（specialUse 前台服务）与 `PeerRuntime` 生命周期：有好友（或加好友页开着）且开关开时常驻，暂停 / 退出 / 「让好友找到我」关即停；`PeerNode` 网络核心（§5.4）
- [x] 1.6 局域网引导：`NsdManager` 注册与发现（配对模式 TXT）、串行解析、「附近」列表、安全码确认页、名片交换、存好友（§6.3、§6.5）
- [x] 1.7 NFC 引导：`HostApduService` + `peer_apdu_service.xml`、Reader Mode 角色交替、`:peer` APDU 分块协议与引导包 TLV、配对上下文、传输选择规则（§6.1、§6.2）
- [x] 1.8 临时热点传输：`LocalOnlyHotspot` 开启与凭据读取（API 29 / 30–32 / 33+ 分支）、`WifiNetworkSpecifier` 连入、只在该 `Network` 上建 socket；权限申请文案（§6.4）
- [x] 1.9 同名新身份强提示（安全码页红字 + 二次确认）；删好友（撤销其授权、断开并发 bye、换在线标签密钥并推新名片）
- [x] 1.10 在线状态：在线标签密钥、HMAC 轮换标签、随机服务名每 15 分钟轮换、认出后主动连接、心跳与离线判定；好友列表与名片页标「在线」（§7）
- [x] 1.11 Manifest：`NFC`、`CHANGE_WIFI_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_NETWORK_STATE`、`NEARBY_WIFI_DEVICES`（neverForLocation）、HCE 服务、`PeerService`；NFC / HCE 为可选硬件（§16）
- [x] 1.12 验证：两台真机（Xiaomi 17 Max / 安卓 16、Redmi 23021RAA2Y / 安卓 13）局域网配对、NFC 配对（含单边删好友后碰一碰重新加回）、同网在线互见、重启后自动重连（2026-12-02/03）。真机暴露并已修：碰完后「正在连接」不清、关读卡那半拍系统弹「选择应用」、对方经 IPv6 连入时认不出昵称、小米系热点接口叫 `wlan1` 导致开热点失败
- [ ] 1.13 验证：热点配对（两台不在同一网络时）。小米机开着个人热点时系统拒绝再开临时热点（`ERROR_INCOMPATIBLE_MODE`），属预期；Redmi 的临时热点地址修复后尚未在真机上开过

## 2. P2 授权与会话（owner 模型）

- [x] 2.1 `:peer/grant`：`GrantScope`（App 名单对所有等级生效、联网开关、允许好友模型（默认关）、默认租约时长）、单聊 / 群授权区分、撤销；`PeerAccess.resolve(agent, grant)` 纯函数与全组合用例（§8.1）
- [x] 2.2 `:core`：`RunOrigin.Peer`、`RunProvenance.actionCeiling`、`RunSpec.deniedVerbs`；`RunAssembler` 过滤；`ApprovalPolicy` 风险上限；处理所有穷举 `when`；core 单测（§9.1–9.3）
- [x] 2.3 `:core`：`AppAccessState.allowOnly` 与 `AppAccessScreenPort` 早退条件改为 `restricted`；`AppAccessEnforcementTest` / `AppAccessScreenPortTest` 补用例（§9.4）
- [x] 2.4 `:app` 翻译层 `PeerRunPolicy`：标签 → 能力 id、等级 → 风险上限与禁用动词、始终不给的清单；全表测试（§8.2）
- [x] 2.5 `RunToolStage` / `RunPrepStages` / `TaskRun` 的好友分支：去掉私有端口、agent 人格与好友会话提示词段、回复语言、独立网页配置、沙箱联网、不起标题、不学习、不解锁；提示词金样更新（§9.5–9.8）（已做：开局按会话现算上下文、会话不在即失败；主人私有端口按 `PeerToolPorts` 去掉，记忆 / 个人资料 / 个人技能 / 用户笔记 / 路线回放 / 插件提示词钩子 / 已登录网站一律不带；agent 人格层 + `peer_guest.md`；按好友语言回复；App 访问叠加允许名单（`PeerAppAccess`，每次现读）；不起标题、不判结局、不学习。暂缺：好友运行的独立网页配置——在那之前好友运行不给网页能力）
- [x] 2.6 `PeerChannel`（`Channel`）+ `PeerSessionGate`（`OwnerIdentity`）+ `TaskService.startPeer`；`Delivery` ↔ 线消息映射、进度节流（§10.1–10.3）（实现上入站不走 `ChannelGateway`：好友消息先进 agent 队列，轮到时由会话中心调 `TaskService.startPeer`；会话核对在运行开局做（`runContext`），不另设 `PeerSessionGate`）
- [x] 2.7 `PeerSessionHub`：请求受理、确认通知与确认页（含租约时长选择）、批准即开始、到期提醒与延长、空闲超时、结束原因、撤销即停（§10.4）（已做：受理与拒绝原因、确认通知 + 任何页面上弹出的确认页（等级 / App / 联网 / 时长）、批准即开始、发起方收「快到期」、主人在好友页延长或结束、空闲 15 分钟超时、等批准 30 分钟过期、撤销 / 收紧授权即结束、删好友即结束；持久化 `sessions-v1.json`。暂缺：通知上直接「拒绝」「延长」的按钮、掉线 10 分钟结束）
- [ ] 2.8 `:peer/session` 按 agent 的任务队列状态机：每个 agent 一次一件、FIFO、取消、移到队首、发起方撤回；繁忙状态推送给有授权的好友；`files/peer/queue-v1.json` 持久化与重启恢复；不设全局上限（§11）（部分：`AgentTaskQueue` 状态机与会话中心里的派发、`queue-v1.json` 持久化、重启时在做的算中断、忙闲推给有授权的好友已做；取消单件、插队、发起方撤回还没有界面）
- [ ] 2.9 权限申请：`core/general` 的 `request_grant` 工具与端口、`OverGrant` 说明改为引导申请、主人通知与申请页（仅这一次 / 以后都按此 / 拒绝）、批准后自动重做、30 分钟过期（§8.3）
- [x] 2.10 发起方的过程视图：`PeerRunStream` 订阅运行的 `Activity` 事件与 `TaskState.Running`，发 `run.step` / `run.stream`（节流、清洗、不含截图）（§10.6）
- [ ] 2.11 文件往来：`chat.in` 附件分块传输、存入本会话工作区 `inbox/`、路径随消息交给任务；导出文件传回（§10.7）
- [ ] 2.12 授权界面：名片页「我给 TA 的授权」（等级、App 选择、联网、允许好友模型（默认关，打开前显示中转说明）、默认租约）、撤销；好友侧显示「我在对方那里的等级」与各 agent 的空闲 / 繁忙（部分：名片页「我给 TA 的授权」按 agent 改等级、App、联网与撤销，好友侧显示「我在对方那里的等级」与忙闲已做；默认租约、允许好友模型（P3）还没有界面）
- [ ] 2.13 聊天界面（发起方）：选 agent / 模型来源、消息流、步骤与流式输出、回答提问、发送附件、排队与状态条、剩余时长、结束；`PeerChatStore`（§10.5）（部分：消息流、步骤与流式输出、回答提问、排队与状态条、剩余时长、停止、结束已做（`PeerChatStore` 存本机）；模型来源选择（P3）、附件（2.11）、离线待发还没有）
- [ ] 2.14 主人侧：「好友来访」列表、进行中常驻通知（延长 / 结束）、敏感动作被拒与权限申请的通知（部分：好友页「会话」一节（待批准、进行中可延长 30 分钟或结束）与常驻通知已做；敏感动作被拒、权限申请的通知还没有）
- [ ] 2.15 暂停 / 退出：结束会话、回绝新请求；`MikaPause` 相关测试补好友入口（§15）（部分：暂停 / 退出时结束主人侧会话、回绝新请求已做；测试待补）
- [ ] 2.16 删除 agent：删除前确认框显示影响范围；`AgentRemoval` 依次结束会话、清队列、作废未决申请、移出所有群、撤销全部单聊与群授权、删档案、记审计；在线好友立即推新名片，其余下次建链时随名片同步；好友侧 `ContactSync` 按名片对账（本地会话结束、待发消息丢弃并标「没有送达」、聊天记录只读，对账后才发待发消息）；启动对账清掉孤立授权与群成员（§8.5）
- [ ] 2.17 验证：真机上好友以「可读」（滑动、深链接、读屏，不点按）「区域内可写」各办一件事；越权（名单外 App、发送、付款、读记忆）被拒且有记录；可读不够时申请 → 主人批准 → 自动重做成功；两位好友同时找同一个 agent 时排队、找不同 agent 时并行；租约到期与延长；撤销即停；删除 agent 时好友在线立即结束、好友离线则上线后名片同步；取证

## 3. P3 模型中转、授权文件夹、队列完善、审计

- [ ] 3.1 中转 DTO（`RelayRequest` / `RelayDelta` / `RelayDone` / `RelayError` / `RelayCancel`）与 `ModelError` 双向映射（§12.1）
- [ ] 3.2 `RelayChatModel`（`StreamingChatModel`）与中转快照：主 / 轻量 / 看图都走中转、无备援；等重连上限、取消传递（§12.2）
- [ ] 3.3 `RelayModelServer`：只服务自己发起的会话、本次 token 上限、计量、逐段节流；中转内容不显示、不落盘、不进日志与诊断，服务商支持时关闭服务端留存（§12.3）
- [ ] 3.4 确认页的中转说明（内容会经过好友手机与其服务商）；授权里「允许好友用自己的模型」开关生效（默认关，打开前显示同样的说明；`grant.update` 与名片 `yourGrants` 带 `callerModel`，发起表单据此显示模型来源）；发起方的中转用量显示
- [ ] 3.5 队列完善：掉线挂起与续上、发起方待发消息、请求过期提示
- [ ] 3.6 授权文件夹：授权里从主人已授权的系统文件夹勾选、`PeerFolderAccess` 过滤端口、好友运行放开文件夹工具、可读只读；越界标识拒绝的测试（§8.4）
- [ ] 3.7 `:peer/audit` 哈希链记录、损坏截断；各事件埋点（含权限申请、会话延长）；导出 Markdown + JSONL（§14）
- [ ] 3.8 身份备份与恢复接入既有备份导出（私钥单独口令加密）
- [ ] 3.9 验证：好友用自己的 key 跑完一件事，主人侧零用量，好友本机的日志与文件里找不到中转原文；断开中转后运行按设计失败；勾选的文件夹可用、未勾选的不可见；审计导出可读

## 4. P4 群聊（两人 + 双方 agent）

- [ ] 4.1 `:peer/group`：群配置、成员、群授权；Lamport + 发送方序号排序；按序号差量补齐；去重；配置后写胜出，`group.sync` 带配置版本、旧的一方补收配置；`CommandRules.without`（§13.1）
- [ ] 4.2 群线消息与链路接入；`GroupTimelineStore` 持久化（§13.2）
- [ ] 4.3 建群 / 入群流程（带 agent、选群授权），成员列表标注等级；退群 / 解散撤销群授权；删除 agent 时移出所有群（修正指挥、时间线说明、发配置，对方不在线则下次连上时补齐；之后 @ 它回「该 agent 已不在群里」）（§8.5、§13.2）
- [ ] 4.4 @ 解析与触发：过时送达不执行、进 agent 任务队列、群上下文截取、群渠道运行、群授权不够时走权限申请（「在本群一直有效」更新群授权）；不设频率上限；agent 回复不触发 @（§13.3）
- [ ] 4.5 指挥：主管制 / 分级制配置与校验；`group_dispatch` 工具（只给主管 / 上级）与结果等待（§13.4）
- [ ] 4.6 群时间线 UI 与提醒策略（协作消息折叠不推、可静音）
- [ ] 4.7 验证：两台真机建群，@ 对方 agent 得到回应；可读不够时群里显示「等主人批准」、批准后完成；主管派活给对方 agent 并汇总；一方离线后补齐；删除带进群的 agent 后两边成员列表与指挥方式一致；取证

## 5. P5 多人群聊（后续，本次不排期）

- [ ] 5.1 3+ 人类群聊——等两人情景做成熟后再启动
