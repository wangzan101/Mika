# 近场社交：碰一碰加好友与 agent 互访

## Why

Mika 是住在手机里的 AI 助手：agent 在本机执行（操作 App、上网、跑代码），不依赖服务器。用户希望它进一步成为社交载体：

1. 两个装有 Mika 的人，手机 NFC 碰一下（或在同一 Wi-Fi 下互相发现）即可互加好友；
2. 通讯录里一张名片 = 一个人 + 他的若干 agent；agent 在授权范围内能做 Mika 能做的事；
3. 好友经我授权后可以访问我的 agent（agent 在**我的**手机上执行），我经好友授权后也可以访问他的；
4. 两个好友与双方的 agent 可以拉群：人类发消息时 agent 默认不回应、其他人类收到提醒；agent 仅在被 @ 时基于群上下文回应；多个 agent 可设主管或 1/2/3 级分级，由主管/上级派活给下级。

v1 只做近场（NFC 引导 + 同一局域网 / 临时热点），不引入任何服务器，延续「无服务器、数据留在本地」的原则。

## What Changes

- **身份**：本机生成 Ed25519 身份，身份 ID = 原始公钥的指纹短码；私钥经 Android Keystore 包装后只存本机，读不出时明确报错、不静默换新。一个人可有 N 个 agent：内置主管「Mika」+ 自定义 agent（人格简介、私有 system prompt、能力标签、模型选择）。agent 对外是独立的被授权对象。
- **加好友 = 引导 × 传输**：
  - 引导（交换身份公钥）：NFC 碰一碰——一方 HCE 卡模拟、一方 Reader Mode，单次触碰经 APDU 双向交换身份公钥、一次性配对随机数与连接方式；或同一局域网内发现（系统 `NsdManager`，服务 `_mika._tcp`）。
  - 传输（建连接）：同一局域网 TCP；或一方开系统临时热点（`LocalOnlyHotspot`），另一方经 `WifiNetworkSpecifier` 连入。
  - 之后统一走认证握手（Ed25519 签名 + X25519 临时密钥 + HKDF），双方屏幕显示同一个 6 位安全码，口头确认一致后才互存为好友。
- **通讯录与名片**：联系人 = 身份（人）；名片展示昵称与对方 agent 的公开快照（名字、人格简介、能力标签）。system prompt、模型配置与 key 永不出本机。
- **在线状态**：局域网内广播轮换的匿名标签，只有好友认得出；广播里不出现身份 ID 和昵称。
- **授权**：按（好友, 我的 agent）独立授权，三等级——可读 / 区域内可写 / 完全允许；App 范围对所有等级生效（可读也只能看名单内的 App），联网单独开关。可读不能点按、输入，但能打开名单内 App、滑动翻页、用深链接直达页面、读屏幕文字、截图看图。等级在执行层硬校验：工具在装配时就不给，App 范围在每个动作前核对，动作风险超过等级上限即拒。无论哪个等级，主人的记忆、通知、短信与通讯录、Mika 自身设置、定时任务、root 一律不给好友；主人的授权文件夹只有在授权里单独勾选后才给（P3）。授权不够时 agent 向主人发起**权限申请**，批准后任务自动重做。删除 agent 即撤销它的全部授权、结束相关会话、移出所有群；好友在下次连上时随名片同步。
- **会话与确认**：好友选 agent 发起会话 → 主人手机弹确认（显示好友、agent、等级与范围、模型来源、首条消息）→ 主人批准并选定租约时长后形成会话，会话内多轮对话不再逐条确认；任一方结束、租约到期（到期前提醒，主人可延长）、空闲超时、撤销授权、删好友、主人暂停 Mika 都即时关闭。好友只看到每一步的过程、结果与流式输出，看不到主人手机的画面；双方可在会话里互传文件。付款、下单、删除等不可逆动作在好友会话中一律不做，交还主人本人。
- **执行**：会话作为一个新渠道接入既有任务服务（`Channel` / `ChannelGateway` / `Outbox`），新增运行来源 `RunOrigin.Peer`；复用任务中心、手机座位、运行记录与重启恢复，不另建执行循环。
- **任务队列**：排队的单位是任务（单聊消息、群 @、派活）。每个 agent 一次只做一件事，开始即「繁忙」，其余任务先来先到排队；没有全局上限，一位好友能同时进行的任务数等于他可用的主人 agent 数；agent 的空闲 / 繁忙 / 排队数对有授权的好友可见；主人可取消、插队；对方离线时挂起，重连后续上。
- **模型来源**：发起方二选一——「用对方（主人）的模型」或「用我自己的模型」（后者默认关闭，主人在授权里按 agent 打开）。后者 agent 循环仍在主人手机上，每次模型请求经加密连接发到发起方手机、用发起方的 key 调用后流式回传：key 永不离开其主人手机；发起方的 Mika 不显示、不保存中转内容，发起方只看到过程与结果。内容在技术上仍会经过发起方手机及其服务商，确认页如实说明。
- **群聊（两人 + 双方 agent）**：群状态分布在两台手机；消息按发送方序号 + Lamport 时间排序，离线补齐；@ 触发 agent 在其主人手机执行；主管制 / 分级制派活；agent 间协作消息只落时间线不推人类。入群即按群授权等级自动执行 @（默认可读，不够时 agent 向主人申请），不设频率上限，送达时已过时的 @ 不执行。
- **审计与记录**：授权、权限申请、会话、运行、模型中转用量在双方各存本地，逐条哈希链接防篡改，可导出；聊天记录同样双方各存本地，不上传、不对账，删除只删自己那份。

不做：异地访问与中继服务器；3 人及以上群聊（P5）；陌生人发现；免确认授权；云端同步；好友代主人确认付款；好友会话里实时看主人手机画面；好友运行生成图片/音视频（花主人的钱，v2 再评估）。

## Capabilities

### New Capabilities

- `peer-identity`: 本机身份密钥、身份 ID 派生、加密落盘与备份；agent 档案（人格、私有提示词、能力标签、模型选择）与内置主管 agent
- `peer-transport`: 认证握手、加密记录层、线协议与连接管理（配对、会话、群聊共用）
- `peer-pairing`: NFC / 局域网两种引导、局域网 / 临时热点两种传输、6 位安全码确认、名片交换
- `peer-presence`: 局域网发现与好友在线状态（匿名轮换标签）
- `peer-grant`: （好友, agent）授权：三等级、App 范围、联网开关、撤销、权限申请、授权文件夹；执行层硬校验
- `peer-session`: 会话请求、主人确认、主人定的会话租约、远程 agent 对话执行（渠道接入）、发起方可见内容、文件往来
- `peer-task-queue`: 按 agent 排队的任务队列（一次一件）、繁忙状态、排队状态、离线挂起
- `model-relay`: 发起方手机作为模型中转（发起方用自己的 key，发起方不显示不保存中转内容）
- `peer-group`: 两人 + 双方 agent 的群聊：@ 触发、主管/分级派活、群消息投递与补齐
- `peer-audit`: 授权、会话、运行与中转用量的本地审计与导出

### Modified Capabilities

（无既有 specs。）

## Impact

- `:peer`（纯 JVM，P0 已建）：身份与密钥、握手与记录层、线协议、APDU 分块、配对状态机、在线标签、授权求值、按 agent 的任务队列状态机、权限申请状态、群时间线与排序、审计记录。全部可在电脑上单测。
- `:core`：
  - `core/run/RunProvenance.kt`：`RunOrigin.Peer`；`RunProvenance.actionCeiling`（动作风险上限）
  - `core/run/RunContracts.kt`：`RunSpec.deniedVerbs`（装配时不给的工具）
  - `core/assembly/RunAssembler.kt`：按 `deniedVerbs` 过滤
  - `core/action/Approval.kt`：`ApprovalPolicy.decide` 增加风险上限判断（非 Ui 来源拒绝付款与不可逆的既有规则不变）
  - `core/device/access/AppAccess.kt`、`core/screen/uistate/AppAccessScreenPort.kt`：允许名单（`allowOnly`）与相应核对
  - `core/general/`：`request_grant`（权限申请）与 `group_dispatch`（群里派活）两个新工具，各由一个端口提供，非好友运行不登记
- `:app`：
  - 新包 `peers/`：`PeerRuntime`（`MikaApp` 持有）、`PeerService`（前台服务，specialUse）、网络（监听、连接、NSD、临时热点）、NFC（`HostApduService` + Reader Mode）、`PeerChannel`、会话中心、模型中转两端、存储（加密文件）、通知与界面
  - `task/`：`TaskService` 新增好友任务入口；`RunToolStage` / `RunPrepStages` / `TaskRun` 按 `RunOrigin.Peer` 去掉主人私有能力、换 agent 人格与模型来源；起标题、学习、自动解锁不对好友运行生效
  - `cap/web/WebTab.kt`：好友运行用独立网页配置（不带主人的登录）；系统不支持多配置时好友运行不给网页能力
  - `AndroidManifest.xml`：`NFC`、`CHANGE_WIFI_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_NETWORK_STATE`、`NEARBY_WIFI_DEVICES` 权限；HCE 服务；`PeerService`
  - `res/values*/strings_peers.xml`：13 种语言
- `core/src/main/resources/prompts/`：好友会话的提示词段落（金样随之更新）
- 复用：`Channel`/`ChannelGateway`/`Outbox`/`RunRecovery`（渠道）；`KeystoreKeyCipher`（加密落盘）；`AtomicFiles`（原子写）；`RemoteAccess.privateAddress`（只收私有地址）；`ModelChoice` + `ProviderStore.externalConfigReferences`（agent 模型选择不被清理）；`ConversationSettings.main`（会话级模型覆盖）；`ChildRuns`（派活结果回收的模式）；`MikaPause` / `PauseFlag`（暂停）；`ConfirmationCopy` 的文本清洗（好友提供的文字一律当纯文本）。
- 依赖：不新增。Ed25519 / X25519 / HKDF / AES-GCM 用已有 Tink；局域网发现用系统 `NsdManager`（不引入 JmDNS）；线协议用已有 kotlinx-serialization（不在 `:peer` 引入 protobuf 代码生成，避免再次出现 protobuf-java / javalite 重复类，见提交 8118b82c）。

## 分阶段

| 阶段 | 内容 | 可独立验收的结果 |
|------|------|------|
| P0 | 身份与 agent 档案、通讯录模型、名片与 agent 管理界面（已完成）＋ 身份派生 / 加密落盘 / agent 模型选择的修正 | 设置里能看到自己的身份与 agent，重启、升级后不变 |
| P1 | 握手与记录层、局域网配对（发现 + 安全码）、NFC 引导、临时热点兜底、在线状态 | 两台手机互加好友，名片互存，同网时互相在线 |
| P2 | 授权（三等级 + App 范围 + 联网）、权限申请、会话确认流与主人定的租约、好友运行接入任务服务（主人模型）、按 agent 排队、发起方的过程视图、文件往来、聊天界面、删除 agent 的撤销与名片同步 | 好友借我的 agent 办成一件只读 / 区域内的事，越权动作被拒或经申请批准后完成，全程有记录 |
| P3 | 模型中转、队列完善（取消 / 插队 / 掉线续上）、授权文件夹、审计导出、身份备份恢复 | 好友用自己的 key 跑我的 agent 且看不到中转内容；勾选的文件夹可用；两端审计可导出 |
| P4 | 群聊：两人 + 双方 agent、@ 触发（默认可读、不够时申请）、主管 / 分级派活、离线补齐 | 群里 @ 对方 agent 得到回应；主管派活给下级并汇总 |
| P5 | 3+ 人类群聊——两人情景成熟后再启动 | — |

设计与取舍见 [design.md](design.md)；代码级落地方案（类、文件、签名、测试）见 [implementation.md](implementation.md)；任务清单见 [tasks.md](tasks.md)。
