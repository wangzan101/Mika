package com.wangzan101.mika.core.run

import com.wangzan101.mika.core.action.ActionRisk

/**
 * 谁启动这次运行；与单个动作的 Invoker 完全分开。
 * [Peer]：好友经会话请主人的 agent 办事，运行在主人的手机上、按主人给的授权（见 [RunProvenance.actionCeiling] 与 RunSpec.deniedVerbs）。
 */
enum class RunOrigin { Ui, Channel, Trigger, Mcp, Child, Peer }

/** 用户能否在本次运行中及时处理提问或确认。 */
enum class Attendance { Present, Reachable, Unattended }

data class RunProvenance(
    val origin: RunOrigin = RunOrigin.Ui,
    val attendance: Attendance = Attendance.Present,
    /** 屏上动作的风险上限（好友运行按授权等级给）；null 不限。不落盘：好友运行开跑时按会话现算。 */
    val actionCeiling: ActionRisk? = null,
)
