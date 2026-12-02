package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.safety.gate.IrrevAction
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import org.junit.Assert.assertEquals
import org.junit.Test

class ApprovalPolicyTest {
    @Test fun onlyPaymentAsks() {
        for (level in ActionRisk.entries) {
            assertEquals("$level", Approval.Allow, ApprovalPolicy.decide(Risk(level)))
            assertEquals("$level payment", Approval.Ask, ApprovalPolicy.decide(Risk(level, payment = true)))
        }
    }

    @Test fun everyOriginAndAttendance() {
        for (origin in RunOrigin.entries) for (attendance in Attendance.entries) for (level in ActionRisk.entries) {
            val run = RunProvenance(origin, attendance)
            // 不花钱的:不可逆的在无人值守/不在手机上不做,其余(只读、改动、对外但可撤销)谁发起都做
            val unattended = origin != RunOrigin.Ui || attendance == Attendance.Unattended
            val noMoney = if (level == ActionRisk.Irreversible && unattended) Approval.Deny else Approval.Allow
            assertEquals("$origin $attendance $level", noMoney, ApprovalPolicy.decide(Risk(level), run))
            // 花钱的:只有手机上发起、人在场时问;问不到的(渠道、定时、MCP、子任务、无人值守)不做
            val expected = if (origin == RunOrigin.Ui && attendance != Attendance.Unattended) Approval.Ask else Approval.Deny
            assertEquals("$origin $attendance $level payment", expected, ApprovalPolicy.decide(Risk(level, payment = true), run))
        }
    }
    private val askStep = ConfirmationRequest(IrrevAction.delete, "root", "rm -rf /sdcard/x", null, "shell")

    // 好友运行的风险上限:可读只到 Read,区域内可写到 Change;看不清点的是什么、不可逆、要花钱、工具声明要问的,一律超出
    @Test fun peerCeilingTable() {
        for (ceiling in listOf(ActionRisk.Read, ActionRisk.Change)) for (attendance in Attendance.entries) for (level in ActionRisk.entries) {
            val run = RunProvenance(RunOrigin.Peer, attendance, actionCeiling = ceiling)
            val within = level.ordinal <= ceiling.ordinal
            assertEquals("$ceiling $attendance $level", if (within) Approval.Allow else Approval.OverGrant, ApprovalPolicy.decide(Risk(level), run))
            assertEquals("$ceiling $attendance $level payment", Approval.OverGrant, ApprovalPolicy.decide(Risk(level, payment = true), run))
            assertEquals("$ceiling $attendance $level ask", Approval.OverGrant, ApprovalPolicy.decide(Risk(level, ask = askStep), run))
        }
    }

    // 没有上限(完全允许)时好友运行和其它不在手机上的来源一样;任何来源不给上限时结果与加上限之前完全相同
    @Test fun noCeilingIsUnchanged() {
        for (attendance in Attendance.entries) for (level in ActionRisk.entries) for (payment in listOf(false, true)) {
            val risk = Risk(level, payment = payment)
            assertEquals("$attendance $level $payment", ApprovalPolicy.decide(risk, RunProvenance(RunOrigin.Channel, attendance)),
                ApprovalPolicy.decide(risk, RunProvenance(RunOrigin.Peer, attendance)))
            assertEquals(Approval.Deny, ApprovalPolicy.decide(Risk(level, ask = askStep), RunProvenance(RunOrigin.Peer, attendance)))
        }
    }
}
