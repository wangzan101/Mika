package com.wangzan101.mika.calls

import com.wangzan101.mika.cap.phone.shell.ShellCallAudio
import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallAudioCompatTest {
    @Test fun huaweiAndHonorAreRecognisedByManufacturerOrBrand() {
        assertTrue(CallAudioCompat.isHuaweiFamily("HUAWEI", "HUAWEI"))
        assertTrue(CallAudioCompat.isHuaweiFamily("HONOR", "HONOR"))
        assertTrue(CallAudioCompat.isHuaweiFamily("huawei", null))
        assertTrue(CallAudioCompat.isHuaweiFamily(null, "Honor"))
        assertFalse(CallAudioCompat.isHuaweiFamily("Xiaomi", "Redmi"))
        assertFalse(CallAudioCompat.isHuaweiFamily(null, null))
    }

    @Test fun keepMicOpenLeaseNeverRequestsMuteAndIsConfirmedWithoutIt() {
        val lease = requireNotNull(TelecomMuteLease.fromBaseline(null, null, keepMicOpen = true))
        assertFalse(lease.needsMuteRequest)
        assertTrue(lease.isConfirmed(false, false))
        assertEquals(TelecomMuteLease.Release.PRESERVE, lease.beginRelease(sameCall = true))
        assertFalse(lease.isConfirmed(false, false))
    }

    @Test fun otherDevicesKeepTheStrictMuteContract() {
        val lease = requireNotNull(TelecomMuteLease.fromBaseline(false, false, keepMicOpen = false))
        assertTrue(lease.needsMuteRequest)
        assertFalse(lease.isConfirmed(false, false))
    }

    @Test fun earpieceCountsAsTheUplinkOnlyInCompatMode() {
        assertTrue(ShellCallAudio.txIsTelephony(AudioDeviceInfo.TYPE_TELEPHONY, keepMicOpen = false))
        assertFalse(ShellCallAudio.txIsTelephony(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, keepMicOpen = false))
        assertTrue(ShellCallAudio.txIsTelephony(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, keepMicOpen = true))
        assertFalse(ShellCallAudio.txIsTelephony(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, keepMicOpen = true))
    }
}
