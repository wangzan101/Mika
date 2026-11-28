package com.wangzan101.mika.core.run

import com.wangzan101.mika.core.trigger.TriggerSource

/** 谁启动这次运行；与单个动作的 Invoker 完全分开。 */
enum class RunOrigin { Ui, Channel, Trigger, Mcp, Child }

/** 用户能否在本次运行中及时处理提问或确认。 */
enum class Attendance { Present, Reachable, Unattended }

data class RunProvenance(
    val origin: RunOrigin = RunOrigin.Ui,
    val attendance: Attendance = Attendance.Present,
    /**
     * 定时任务的创建来源。只有 [TriggerSource.User] 是用户亲手建的;
     * null(旧 alarm、未接线)和 Model/External 一律按非用户主体处理。
     */
    val triggerSource: TriggerSource? = null,
)
