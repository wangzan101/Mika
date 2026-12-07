package com.wangzan101.mika.calls.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.instructions.CallInstruction
import com.wangzan101.mika.calls.instructions.CallInstructionBackend
import com.wangzan101.mika.calls.instructions.CallInstructionStore
import com.wangzan101.mika.ui.components.PlainListTheme
import com.wangzan101.mika.ui.theme.MikaTheme
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CallInstructionsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val fixedNowMs = Instant.parse("2026-12-07T10:00:00Z").toEpochMilli()
    private val fixedZone = ZoneId.of("UTC")

    private class MemoryInstructionBackend(
        var value: String? = null,
        var writable: Boolean = true,
    ) : CallInstructionBackend {
        override fun read(): String? = value

        override fun write(value: String): Boolean {
            if (!writable) return false
            this.value = value
            return true
        }
    }

    private fun createStore(
        backend: MemoryInstructionBackend = MemoryInstructionBackend(),
        nextId: () -> String = { "rule-1" },
    ): CallInstructionStore = CallInstructionStore(backend, now = { fixedNowMs }, newId = nextId)

    private fun setScreenContent(store: CallInstructionStore) {
        compose.setContent {
            MikaTheme(dark = false) {
                PlainListTheme {
                    CallInstructionsScreen(
                        store = store,
                        onBack = {},
                        nowMs = { fixedNowMs },
                        zoneId = { fixedZone },
                    )
                }
            }
        }
    }

    @Test
    fun emptyPresetsOpenEditorAndTwoHoursChipSelectsAndSaves() {
        val store = createStore()
        setScreenContent(store)

        compose.onNodeWithTag("call-instruction-presets").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("call-instruction-preset-delivery").performScrollTo().performClick()
        compose.onNodeWithTag("call-instruction-editor").assertIsDisplayed()

        compose.onNodeWithTag("call-instruction-expiry-forever").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("call-instruction-expiry-today").assertIsNotSelected()
        compose.onNodeWithTag("call-instruction-expiry-two-hours").assertIsNotSelected()
        compose.onNodeWithTag("call-instruction-expiry-preview").assertDoesNotExist()

        compose.onNodeWithTag("call-instruction-expiry-two-hours").performScrollTo().performClick()
        compose.onNodeWithTag("call-instruction-expiry-two-hours").assertIsSelected()
        compose.onNodeWithTag("call-instruction-expiry-forever").assertIsNotSelected()
        compose.onNodeWithTag("call-instruction-expiry-preview").performScrollTo().assertIsDisplayed()

        compose.onNodeWithTag("call-instruction-save").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("call-instruction-card-rule-1").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("call-instruction-card-rule-1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("call-instruction-expiry-rule-1").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, store.items.value.size)
            assertEquals(fixedNowMs + CALL_INSTRUCTION_TWO_HOURS_MS, store.items.value.single().expiresAtMs)
        }
    }

    @Test
    fun ruleSwitchTogglesAndEditPreservesExistingCustomExpiry() {
        val customExpiry = fixedNowMs + 90 * 60_000L
        val store = createStore()
        store.save(
            CallInstruction(
                id = "rule-custom",
                title = "Courier",
                situation = "Package delivery",
                response = "Leave at reception.",
                enabled = true,
                expiresAtMs = customExpiry,
            ),
        )
        setScreenContent(store)

        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("call-instruction-card-rule-custom").fetchSemanticsNodes().isNotEmpty()
        }

        val toggle = compose.onNodeWithTag("call-instruction-toggle-rule-custom")
        toggle.performScrollTo().assertIsOn().performClick()
        compose.waitUntil(5_000) { !store.items.value.single().enabled }
        toggle.assertIsOff()

        compose.onNodeWithTag("call-instruction-edit-rule-custom").performScrollTo().performClick()
        compose.onNodeWithTag("call-instruction-editor").assertIsDisplayed()
        compose.onNodeWithTag("call-instruction-expiry-forever").performScrollTo().assertIsNotSelected()
        compose.onNodeWithTag("call-instruction-expiry-today").assertIsNotSelected()
        compose.onNodeWithTag("call-instruction-expiry-two-hours").assertIsNotSelected()
        compose.onNodeWithTag("call-instruction-expiry-preview").performScrollTo().assertIsDisplayed()

        val updatedResponse = "Ask courier to call on arrival."
        compose.onNodeWithTag("call-instruction-response-input").performScrollTo().performTextReplacement(updatedResponse)
        compose.onNodeWithTag("call-instruction-save").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("call-instruction-editor").fetchSemanticsNodes().isEmpty()
        }

        compose.runOnIdle {
            val saved = store.items.value.single()
            assertEquals(updatedResponse, saved.response)
            assertEquals(customExpiry, saved.expiresAtMs)
            assertFalse(saved.enabled)
        }
    }

    @Test
    fun deleteConfirmationCancelKeepsRuleAndConfirmRemovesIt() {
        val store = createStore()
        store.save(
            CallInstruction(
                id = "rule-del",
                title = "Vendor",
                situation = "Sales call",
                response = "Decline politely.",
            ),
        )
        setScreenContent(store)

        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("call-instruction-card-rule-del").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("call-instruction-delete-rule-del").performScrollTo().performClick()
        compose.onNodeWithTag("call-instruction-delete-dialog").assertIsDisplayed()
        compose.onNode(
            hasAnyAncestor(hasTestTag("call-instruction-delete-dialog")) and hasText("Vendor"),
        ).assertIsDisplayed()

        compose.onNodeWithTag("call-instruction-delete-cancel").performClick()
        compose.onNodeWithTag("call-instruction-delete-dialog").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, store.items.value.size) }

        compose.onNodeWithTag("call-instruction-delete-rule-del").performScrollTo().performClick()
        compose.onNodeWithTag("call-instruction-delete-confirm").performClick()
        compose.waitUntil(5_000) { store.items.value.isEmpty() }

        compose.onNodeWithTag("call-instruction-card-rule-del").assertDoesNotExist()
        compose.onNodeWithTag("call-instruction-presets").performScrollTo().assertIsDisplayed()
        assertTrue(store.items.value.isEmpty())
    }

    @Test
    fun expiredRuleDisplaysExpiredBadge() {
        val store = createStore()
        store.save(
            CallInstruction(
                id = "rule-exp",
                title = "Temporary",
                situation = "Today only",
                response = "Ask them to wait.",
                expiresAtMs = fixedNowMs - 60_000L,
            ),
        )
        setScreenContent(store)

        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("call-instruction-expired-rule-exp").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("call-instruction-expired-rule-exp").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun failedSaveInEditorDisplaysErrorAndPreservesDraft() {
        val backend = MemoryInstructionBackend(writable = false)
        val store = createStore(backend)
        setScreenContent(store)

        val expectedError = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.call_instructions_failed)

        compose.onNodeWithTag("call-instruction-add").performScrollTo().performClick()
        compose.onNodeWithTag("call-instruction-editor").assertIsDisplayed()
        compose.onNodeWithTag("call-instruction-save").assertIsNotEnabled()
        compose.onNodeWithTag("call-instruction-title-input").performScrollTo().performTextReplacement("Draft title")
        compose.onNodeWithTag("call-instruction-situation-input").performScrollTo().performTextReplacement("Draft situation")
        compose.onNodeWithTag("call-instruction-response-input").performScrollTo().performTextReplacement("Draft response")
        compose.onNodeWithTag("call-instruction-save").assertIsEnabled().performClick()

        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("call-instruction-save-error").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("call-instruction-save-error").performScrollTo().assertIsDisplayed()
        compose.onNode(
            hasAnyAncestor(hasTestTag("call-instruction-editor")) and hasText(expectedError),
        ).assertIsDisplayed()
        compose.onNodeWithTag("call-instruction-title-input").performScrollTo().assertTextContains("Draft title")
    }
}
