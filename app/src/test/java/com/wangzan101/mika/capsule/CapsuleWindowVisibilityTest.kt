package com.wangzan101.mika.capsule

import org.junit.Assert.assertEquals
import org.junit.Test

class CapsuleWindowVisibilityTest {
    @Test fun finishingCloseHidesTheCardRegardlessOfAnimationProgress() {
        assertEquals(
            CapsuleWindowVisibility(capsule = true, card = false),
            capsuleWindowVisibility(expanded = false, cardOut = false, closing = false, arcOpen = false),
        )
    }

    @Test fun capsuleStaysVisibleUntilTheCardStartsOpening() {
        assertEquals(
            CapsuleWindowVisibility(capsule = true, card = true),
            capsuleWindowVisibility(expanded = true, cardOut = false, closing = false, arcOpen = false),
        )
        assertEquals(
            CapsuleWindowVisibility(capsule = false, card = true),
            capsuleWindowVisibility(expanded = true, cardOut = true, closing = false, arcOpen = false),
        )
    }

    @Test fun capsuleReturnsWhileTheCardIsClosing() {
        assertEquals(
            CapsuleWindowVisibility(capsule = true, card = true),
            capsuleWindowVisibility(expanded = true, cardOut = true, closing = true, arcOpen = false),
        )
    }

    @Test fun capsuleHidesWhileArcIsOpen() {
        assertEquals(false, capsuleWindowVisibility(false, false, false, arcOpen = true).capsule)
        // 扇形收起:胶囊回来
        assertEquals(true, capsuleWindowVisibility(false, false, false, arcOpen = false).capsule)
    }

    @Test fun capsuleReturnsAsSoonAsTheArcStartsClosing() {
        // 收起动效还在放(扇形窗口还在):胶囊已经回来,按钮缩回它那里
        assertEquals(true, capsuleWindowVisibility(false, false, false, arcOpen = true, arcClosing = true).capsule)
        // 从扇形点了状态入口:卡片出来之前胶囊照旧在
        assertEquals(
            CapsuleWindowVisibility(capsule = true, card = true),
            capsuleWindowVisibility(expanded = true, cardOut = false, closing = false, arcOpen = true, arcClosing = true),
        )
    }
}
