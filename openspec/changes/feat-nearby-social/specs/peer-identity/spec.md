## ADDED Requirements

### Requirement: 本机身份与身份 ID
Mika SHALL 在首次使用好友功能时于本机生成一对 Ed25519 身份密钥。身份 ID SHALL 由原始 32 字节公钥派生：`mika:` + base64url（无填充）(SHA-256("mika-peer-id-v1" ‖ 公钥) 的前 16 字节)，不依赖任何库的序列化格式。同一身份在重启、升级后 ID 不变。界面显示短码（如 `mika:AbCd·EfGh`），存储与比较用完整值。

#### Scenario: 首次进入好友页
- **WHEN** 用户第一次打开 设置 › 好友
- **THEN** 本机生成身份并落盘，页面显示身份短码，可复制完整 ID

#### Scenario: 重启与升级后不变
- **WHEN** App 被杀后重开，或升级到新版本
- **THEN** 身份 ID 与之前完全相同

#### Scenario: 派生规则固定
- **WHEN** 用一个固定的测试公钥计算身份 ID
- **THEN** 结果与写死在单测里的向量一致

### Requirement: 私钥只在本机加密保存
身份私钥 MUST 只以 Android Keystore 包装后的密文保存在 App 私有目录；MUST NOT 出现在任何网络消息、日志、诊断信息或未加密的备份里。签名 SHALL 为 64 字节的原始 Ed25519 签名，任何人凭 32 字节公钥即可验证。

#### Scenario: 存储里没有明文私钥
- **WHEN** 检查 `files/peer/` 下的身份文件
- **THEN** 内容是密文，不能直接解析出密钥

#### Scenario: 好友凭公钥验签
- **WHEN** 好友收到本机的签名与名片里的公钥
- **THEN** 只用这 32 字节公钥即可验证签名

### Requirement: 身份读不出时不静默换新
身份文件存在但解不开时（如 Keystore 被清空），Mika SHALL 进入「身份不可用」状态并提示用户，提供「从备份恢复」与「重置身份」两个选择；MUST NOT 自动生成新身份。重置时旧文件改名留底，并明确告知原有好友关系将全部失效。

#### Scenario: Keystore 被清空
- **WHEN** 身份文件解密失败
- **THEN** 好友页顶部显示「身份不可用」，好友功能停用，身份 ID 不变化

#### Scenario: 用户确认重置
- **WHEN** 用户在「身份不可用」页确认重置
- **THEN** 旧文件改名为 `.corrupt-<时间>` 保留，生成新身份，页面说明原有好友需重新配对

### Requirement: agent 档案
一个身份下 SHALL 可有多个 agent，每个 agent 有：名字、人格简介（对好友公开）、system prompt（私有）、能力标签、模型选择。模型选择 SHALL 是「跟随 App 主模型」「某个已连接服务商下的模型配置」「某个模型组」三者之一；agent 档案 MUST NOT 保存任何 API Key 或其引用文本，编辑页不出现 Key 输入框。

#### Scenario: 创建自定义 agent
- **WHEN** 用户新建 agent 并在「模型」一行选择已连接服务商下的某个模型
- **THEN** 档案保存模型配置的引用；任务运行时按该配置调用，Key 仍只在服务商设置里

#### Scenario: 引用的模型被删除
- **WHEN** agent 引用的模型配置已不存在
- **THEN** 该 agent 的运行改用 App 主模型，agent 页提示「请重新选择模型」

### Requirement: agent 引用的模型配置不被清理
被任何 agent 引用的模型配置 SHALL 视为在用，不因「没有用途、不在组里」被服务商设置自动清理。

#### Scenario: 只被 agent 引用的配置
- **WHEN** 某模型配置只被一个 agent 引用，用户随后改了主模型
- **THEN** 该配置仍然存在，agent 照常可用

### Requirement: 内置主管 agent「Mika」
每个身份 SHALL 始终有一个固定 ID 的内置主管 agent「Mika」（即 App 本体助手）：不可删除；提示词与模型跟随 App（编辑页只读）；人格简介可改。agent 列表数据损坏时 SHALL 自动补回它。它是群聊主管制的默认人选。

#### Scenario: 删除主管
- **WHEN** 任何路径尝试删除「Mika」
- **THEN** 操作被拒绝，界面上本就没有删除按钮

#### Scenario: 编辑主管
- **WHEN** 用户打开「Mika」的编辑页并修改人格简介后保存
- **THEN** 人格简介更新，提示词与模型仍为「跟随 App」，不被清空

### Requirement: 删除 agent
主人 SHALL 可以删除自定义 agent（主管「Mika」除外）。删除前 SHALL 显示影响范围（涉及几位好友的授权、几个进行中的会话、几个排队任务、几个群）并要求确认。确认后本机 SHALL 立即：结束用到它的全部会话、移除它队列里的任务并告知发起的人、作废它的未决权限申请、把它移出所有群（见 peer-group）、撤销它的全部单聊与群授权并记入审计，然后删除档案；主人一侧的会话对话与审计保留。好友那边 SHALL 在下次与主人建立链路时随名片同步：名片上不再有这个 agent，好友本机仍挂着的会话标为结束，待发给它的消息不再发出并标「没有送达」，与它的聊天记录保留为只读；删除时正连着的好友立即同步。agent ID MUST NOT 复用。

#### Scenario: 删除前确认
- **WHEN** 主人在「工作助手」的编辑页点删除，而好友 B 有它的授权且正在会话中
- **THEN** 确认框写明将撤销 1 位好友的授权、结束 1 个进行中的会话；主人取消则什么都不变

#### Scenario: 好友在线时删除
- **WHEN** 主人确认删除「工作助手」时 B 正连着
- **THEN** B 的会话立即结束并显示「对方删除了这个 agent」，B 看到的名片上不再有它

#### Scenario: 好友不在线时删除
- **WHEN** 主人删除「工作助手」时 B 不在线，B 本机还有一条发给它的待发消息
- **THEN** B 下次与主人连上后，名片上不再有它，那条消息没有发出并标「没有送达：对方已删除这个 agent」，与它的聊天记录仍可查看但不能再发

#### Scenario: 再建同名 agent
- **WHEN** 主人删除「工作助手」后又新建一个同名 agent
- **THEN** 新 agent 没有任何授权，好友发给旧 agent 的请求不会落到它身上

### Requirement: 名片只含公开内容
本机发给好友的名片 SHALL 只包含：昵称、各 agent 的名字、人格简介、能力标签。MUST NOT 包含 system prompt、模型选择、Key 或其它设置。能力只传标签，各端按自己的界面语言显示。

#### Scenario: 检查发出的名片
- **WHEN** 抓取配对后发出的 `card` 消息内容
- **THEN** 只有上述字段，没有提示词、模型与 Key

#### Scenario: 不同语言显示能力
- **WHEN** 中文界面的主人把名片发给日文界面的好友
- **THEN** 好友看到的能力标签是日文

### Requirement: P0 数据迁移
从旧版（SharedPreferences 存储）升级时，Mika SHALL 一次性把 agent 与联系人迁到 `files/peer/` 的新存储，按新规则另建身份（agent 档案不再单独记归属），最后删除旧存储里的明文私钥。迁移 SHALL 幂等，失败时保留旧数据下次重试。

#### Scenario: 升级后首次启动
- **WHEN** 装有 P0 版本数据的手机升级
- **THEN** 自定义 agent 都在，身份为新规则下的 ID，SharedPreferences 里不再有私钥
