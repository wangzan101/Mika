package com.wangzan101.mika.task

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.i18n.tr
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LocalUnlockFailureMessageTest {
    @get:Rule val texts = ChineseTexts()

    /** 上次输入后没解开、自动解锁已暂停:原句后面补上怎么恢复。 */
    @Test
    fun pausedAttemptAppendsHowToResume() {
        assertEquals(
            tr(R.string.device_local_unlock_failed) + " " + tr(R.string.device_local_unlock_paused),
            localUnlockFailureMessage("attempt_blocked"),
        )
    }

    /** 其它解锁失败保持原句,不误导用户去重新保存凭据。 */
    @Test
    fun otherFailuresKeepTheOriginalLine() {
        val original = tr(R.string.device_local_unlock_failed)
        assertEquals(original, localUnlockFailureMessage("input_failed"))
        assertEquals(original, localUnlockFailureMessage("unsupported_keyguard"))
    }
}
