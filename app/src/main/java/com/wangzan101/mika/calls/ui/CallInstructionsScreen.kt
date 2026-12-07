package com.wangzan101.mika.calls.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.CallRuntime
import com.wangzan101.mika.calls.instructions.CallInstruction
import com.wangzan101.mika.calls.instructions.CallInstructionStore
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.Hairline
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.LocalPlainList
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaCard
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.PageIntro
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.PlainCardShape
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.SelectChip
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val CALL_INSTRUCTION_MAX_TITLE_CHARS = 64
internal const val CALL_INSTRUCTION_MAX_SITUATION_CHARS = 200
internal const val CALL_INSTRUCTION_MAX_RESPONSE_CHARS = 800
internal const val CALL_INSTRUCTION_TWO_HOURS_MS = 2 * 60 * 60 * 1_000L

internal enum class CallInstructionExpiryPreset { Forever, UntilTonight, TwoHours }

internal fun endOfTodayEpochMs(nowMs: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(nowMs)
        .atZone(zone)
        .toLocalDate()
        .plusDays(1)
        .atStartOfDay(zone)
        .toInstant()
        .toEpochMilli()

internal fun resolveExpiryPreset(expiresAtMs: Long?, endOfTodayMs: Long): CallInstructionExpiryPreset? = when (expiresAtMs) {
    null -> CallInstructionExpiryPreset.Forever
    endOfTodayMs -> CallInstructionExpiryPreset.UntilTonight
    else -> null
}

internal fun computeExpiryTimestamp(
    preset: CallInstructionExpiryPreset,
    nowMs: Long,
    zone: ZoneId,
): Long? = when (preset) {
    CallInstructionExpiryPreset.Forever -> null
    CallInstructionExpiryPreset.UntilTonight -> endOfTodayEpochMs(nowMs, zone)
    CallInstructionExpiryPreset.TwoHours -> nowMs + CALL_INSTRUCTION_TWO_HOURS_MS
}

internal fun isInstructionExpired(expiresAtMs: Long?, nowMs: Long): Boolean =
    expiresAtMs != null && expiresAtMs <= nowMs

internal fun canSaveInstructionDraft(title: String, situation: String, response: String): Boolean =
    title.isNotBlank() &&
        situation.isNotBlank() &&
        response.isNotBlank() &&
        response.length <= CALL_INSTRUCTION_MAX_RESPONSE_CHARS

internal fun formatExpiryTime(
    epochMs: Long,
    locale: Locale,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale)
    format.timeZone = TimeZone.getTimeZone(zone)
    return format.format(Date(epochMs))
}

private data class InstructionFeedback(val message: String, val isError: Boolean)

@Composable
internal fun CallInstructionsScreen(runtime: CallRuntime, onBack: () -> Unit) {
    CallInstructionsScreen(runtime.instructions, onBack)
}

@Composable
internal fun CallInstructionsScreen(
    store: CallInstructionStore,
    onBack: () -> Unit,
    nowMs: () -> Long = System::currentTimeMillis,
    zoneId: () -> ZoneId = ZoneId::systemDefault,
) {
    val rules by store.items.collectAsState()
    val storageError by store.error.collectAsState()
    val scope = rememberCoroutineScope()
    val c = MikaTheme.colors
    val locale = LocalConfiguration.current.locales.let { if (it.size() > 0) it[0] else Locale.getDefault() }
    val zone = zoneId()
    var draft by remember { mutableStateOf<CallInstruction?>(null) }
    var deleting by remember { mutableStateOf<CallInstruction?>(null) }
    var saving by remember { mutableStateOf(false) }
    var editorError by remember { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<InstructionFeedback?>(null) }
    val savedLabel = stringResource(R.string.call_instructions_saved)
    val failedLabel = stringResource(R.string.call_instructions_failed)
    val deliveryTitle = stringResource(R.string.call_instructions_delivery)
    val deliveryWhen = stringResource(R.string.call_instructions_delivery_when)
    val deliveryReply = stringResource(R.string.call_instructions_delivery_reply)
    val businessTitle = stringResource(R.string.call_instructions_business)
    val businessWhen = stringResource(R.string.call_instructions_business_when)
    val businessReply = stringResource(R.string.call_instructions_business_reply)

    fun openEditor(target: CallInstruction) {
        editorError = null
        draft = target
    }

    fun mutate(action: () -> Unit) {
        scope.launch {
            feedback = try {
                withContext(Dispatchers.IO) { action() }
                InstructionFeedback(savedLabel, isError = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                InstructionFeedback(failedLabel, isError = true)
            }
        }
    }

    LaunchedEffect(store) { withContext(Dispatchers.IO) { store.load() } }

    BackHandler {
        when {
            deleting != null -> deleting = null
            draft != null -> if (!saving) {
                draft = null
                editorError = null
            }
            else -> onBack()
        }
    }

    PageScaffold(
        stringResource(R.string.call_instructions_title),
        onBack,
        Modifier.testTag("call-instructions").imePadding(),
    ) {
        PageIntro(stringResource(R.string.call_instructions_intro))
        storageError?.let { error ->
            InstructionErrorBanner(error, Modifier.testTag("call-instructions-error"))
        }
        MikaButton(
            stringResource(R.string.call_instructions_add),
            { openEditor(CallInstruction("", "", "", "")) },
            Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp)
                .testTag("call-instruction-add"),
        )
        if (storageError == null) {
            feedback?.let { item ->
                if (item.isError) {
                    InstructionErrorBanner(item.message, Modifier.testTag("call-instructions-feedback"))
                } else {
                    FooterNote(
                        item.message,
                        Modifier
                            .testTag("call-instructions-feedback")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        color = c.ok,
                    )
                }
            }
        }
        if (rules.isEmpty()) {
            GroupLabel(stringResource(R.string.call_instructions_presets))
            GroupCard(
                modifier = Modifier.testTag("call-instruction-presets"),
                note = stringResource(R.string.call_instructions_empty),
            ) {
                ListRow(
                    icon = null,
                    title = deliveryTitle,
                    subtitle = deliveryWhen,
                    first = true,
                    onClick = { openEditor(CallInstruction("", deliveryTitle, deliveryWhen, deliveryReply)) },
                    modifier = Modifier.testTag("call-instruction-preset-delivery"),
                ) { RowChevron() }
                ListRow(
                    icon = null,
                    title = businessTitle,
                    subtitle = businessWhen,
                    first = false,
                    onClick = { openEditor(CallInstruction("", businessTitle, businessWhen, businessReply)) },
                    modifier = Modifier.testTag("call-instruction-preset-business"),
                ) { RowChevron() }
            }
        } else {
            val currentNow = nowMs()
            rules.forEach { rule ->
                key(rule.id) {
                    InstructionRuleCard(
                        rule = rule,
                        expired = isInstructionExpired(rule.expiresAtMs, currentNow),
                        locale = locale,
                        zone = zone,
                        onToggle = { value -> mutate { store.setEnabled(rule.id, value) } },
                        onEdit = { openEditor(rule) },
                        onDelete = { deleting = rule },
                    )
                }
            }
        }
    }

    draft?.let { row ->
        InstructionEditor(
            row = row,
            saving = saving,
            saveError = editorError,
            nowMs = nowMs,
            zoneId = zoneId,
            locale = locale,
            onClearError = { editorError = null },
            onDismiss = {
                if (!saving) {
                    draft = null
                    editorError = null
                }
            },
            onSave = { edited ->
                if (saving) return@InstructionEditor
                saving = true
                editorError = null
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { store.save(edited) }
                        draft = null
                        editorError = null
                        feedback = InstructionFeedback(savedLabel, isError = false)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        editorError = failedLabel
                    } finally {
                        saving = false
                    }
                }
            },
        )
    }

    deleting?.let { target ->
        MikaDialog(
            onDismissRequest = { deleting = null },
            modifier = Modifier.testTag("call-instruction-delete-dialog"),
            title = { Text(stringResource(R.string.call_instructions_delete)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (target.title.isNotBlank()) {
                        Text(target.title, style = MikaType.BodyStrong, color = c.ink)
                    }
                    Text(stringResource(R.string.call_instructions_delete_confirm))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = target.id
                        deleting = null
                        mutate { store.remove(id) }
                    },
                    modifier = Modifier.testTag("call-instruction-delete-confirm"),
                ) {
                    Text(
                        stringResource(R.string.call_instructions_delete),
                        color = c.bad,
                        textAlign = TextAlign.Center,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleting = null },
                    modifier = Modifier.testTag("call-instruction-delete-cancel"),
                ) {
                    Text(stringResource(R.string.call_instructions_cancel), textAlign = TextAlign.Center)
                }
            },
        )
    }
}

@Composable
private fun InstructionRuleCard(
    rule: CallInstruction,
    expired: Boolean,
    locale: Locale,
    zone: ZoneId,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = MikaTheme.colors
    val active = rule.enabled && !expired
    MikaCard(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .testTag("call-instruction-card-${rule.id}"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        rule.title,
                        style = MikaType.BodyStrong,
                        color = if (active) c.ink else c.ink2,
                    )
                    Text(
                        rule.situation,
                        style = MikaType.Caption,
                        color = c.ink3,
                    )
                }
                MikaSwitch(
                    checked = rule.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier
                        .testTag("call-instruction-toggle-${rule.id}")
                        .semantics { contentDescription = rule.title },
                )
            }
            rule.expiresAtMs?.let { ts ->
                Row(
                    Modifier.testTag("call-instruction-expiry-${rule.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (expired) {
                        ExpiredBadge(Modifier.testTag("call-instruction-expired-${rule.id}"))
                    } else {
                        Icon(
                            MikaIcons.Clock,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = c.ink3,
                        )
                    }
                    Text(
                        formatExpiryTime(ts, locale, zone),
                        style = MikaType.Hint,
                        color = if (expired) c.bad else c.ink3,
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(MikaShapes.Chip)
                    .background(c.fill)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                SelectionContainer {
                    Text(
                        rule.response,
                        style = MikaType.Body,
                        color = if (active) c.ink else c.ink2,
                    )
                }
            }
        }
        Hairline(start = 0.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onEdit,
                modifier = Modifier.testTag("call-instruction-edit-${rule.id}"),
            ) {
                Text(
                    stringResource(R.string.call_instructions_edit),
                    style = MikaType.Body.copy(fontWeight = FontWeight.Medium),
                    color = c.accent,
                )
            }
            TextButton(
                onClick = onDelete,
                modifier = Modifier.testTag("call-instruction-delete-${rule.id}"),
            ) {
                Text(
                    stringResource(R.string.call_instructions_delete),
                    style = MikaType.Body.copy(fontWeight = FontWeight.Medium),
                    color = c.bad,
                )
            }
        }
    }
}

@Composable
private fun InstructionErrorBanner(text: String, modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    val shape = if (LocalPlainList.current) PlainCardShape else MikaShapes.Card
    Row(
        modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(shape)
            .background(c.badSoft, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(MikaIcons.Exclaim, null, Modifier.size(16.dp), tint = c.bad)
        Text(text, Modifier.weight(1f), style = MikaType.Hint, color = c.bad)
    }
}

@Composable
private fun ExpiredBadge(modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    Text(
        stringResource(R.string.call_instructions_expired),
        modifier
            .background(c.badSoft, MikaShapes.Tile)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        style = MikaType.Micro.copy(fontWeight = FontWeight.SemiBold),
        color = c.bad,
        maxLines = 1,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstructionEditor(
    row: CallInstruction,
    saving: Boolean,
    saveError: String?,
    nowMs: () -> Long,
    zoneId: () -> ZoneId,
    locale: Locale,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (CallInstruction) -> Unit,
) {
    val c = MikaTheme.colors
    val initialEndOfTodayMs = remember(row) { endOfTodayEpochMs(nowMs(), zoneId()) }
    var title by remember(row) { mutableStateOf(row.title) }
    var situation by remember(row) { mutableStateOf(row.situation) }
    var response by remember(row) { mutableStateOf(row.response) }
    var expiry by remember(row) { mutableStateOf(row.expiresAtMs) }
    var selectedPreset by remember(row) {
        mutableStateOf(resolveExpiryPreset(row.expiresAtMs, initialEndOfTodayMs))
    }
    val responseTooLong = response.length > CALL_INSTRUCTION_MAX_RESPONSE_CHARS
    val canSave = !saving && canSaveInstructionDraft(title, situation, response)

    MikaDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .imePadding()
            .testTag("call-instruction-editor"),
        properties = DialogProperties(decorFitsSystemWindows = false, dismissOnClickOutside = false),
        title = {
            Text(stringResource(if (row.id.isBlank()) R.string.call_instructions_add else R.string.call_instructions_edit))
        },
        text = {
            val titleFocus = remember { FocusRequester() }
            val window = LocalWindowInfo.current
            val keyboard = LocalSoftwareKeyboardController.current
            LaunchedEffect(row, window) {
                // A text field can take focus before the dialog owns the IME window.
                snapshotFlow { window.isWindowFocused }.first { it }
                titleFocus.requestFocus()
                withFrameNanos { }
                keyboard?.show()
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MikaTextField(
                    value = title,
                    onValueChange = {
                        title = it.take(CALL_INSTRUCTION_MAX_TITLE_CHARS)
                        onClearError()
                    },
                    modifier = Modifier
                        .focusRequester(titleFocus)
                        .testTag("call-instruction-title-input"),
                    enabled = !saving,
                    label = { Text(stringResource(R.string.call_instructions_heading)) },
                    singleLine = true,
                )
                MikaTextField(
                    value = situation,
                    onValueChange = {
                        situation = it.take(CALL_INSTRUCTION_MAX_SITUATION_CHARS)
                        onClearError()
                    },
                    modifier = Modifier.testTag("call-instruction-situation-input"),
                    enabled = !saving,
                    label = { Text(stringResource(R.string.call_instructions_situation)) },
                    maxLines = 3,
                )
                MikaTextField(
                    value = response,
                    onValueChange = {
                        response = it
                        onClearError()
                    },
                    modifier = Modifier.testTag("call-instruction-response-input"),
                    enabled = !saving,
                    label = { Text(stringResource(R.string.call_instructions_response)) },
                    supportingText = { Text("${response.length} / $CALL_INSTRUCTION_MAX_RESPONSE_CHARS") },
                    isError = responseTooLong,
                    minLines = 3,
                    maxLines = 7,
                )
                if (responseTooLong) {
                    Text(
                        stringResource(R.string.call_instructions_review_limit),
                        Modifier
                            .padding(start = 4.dp)
                            .testTag("call-instruction-limit-error"),
                        style = MikaType.Hint,
                        color = c.bad,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.call_instructions_expiry),
                        Modifier.padding(start = 4.dp),
                        style = MikaType.Label,
                        color = c.ink2,
                    )
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val selectPreset: (CallInstructionExpiryPreset) -> Unit = { preset ->
                            selectedPreset = preset
                            expiry = computeExpiryTimestamp(preset, nowMs(), zoneId())
                            onClearError()
                        }
                        SelectChip(
                            text = stringResource(R.string.call_instructions_forever),
                            selected = selectedPreset == CallInstructionExpiryPreset.Forever,
                            onClick = { selectPreset(CallInstructionExpiryPreset.Forever) },
                            modifier = Modifier.testTag("call-instruction-expiry-forever"),
                            small = true,
                            enabled = !saving,
                        )
                        SelectChip(
                            text = stringResource(R.string.call_instructions_today),
                            selected = selectedPreset == CallInstructionExpiryPreset.UntilTonight,
                            onClick = { selectPreset(CallInstructionExpiryPreset.UntilTonight) },
                            modifier = Modifier.testTag("call-instruction-expiry-today"),
                            small = true,
                            enabled = !saving,
                        )
                        SelectChip(
                            text = stringResource(R.string.call_instructions_two_hours),
                            selected = selectedPreset == CallInstructionExpiryPreset.TwoHours,
                            onClick = { selectPreset(CallInstructionExpiryPreset.TwoHours) },
                            modifier = Modifier.testTag("call-instruction-expiry-two-hours"),
                            small = true,
                            enabled = !saving,
                        )
                    }
                    expiry?.let { ts ->
                        val expired = isInstructionExpired(ts, nowMs())
                        Row(
                            Modifier
                                .padding(start = 4.dp)
                                .testTag("call-instruction-expiry-preview"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (expired) {
                                ExpiredBadge()
                            } else {
                                Icon(
                                    MikaIcons.Clock,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = c.ink3,
                                )
                            }
                            Text(
                                formatExpiryTime(ts, locale, zoneId()),
                                style = MikaType.Hint,
                                color = if (expired) c.bad else c.ink3,
                            )
                        }
                    }
                }
                saveError?.let {
                    Text(
                        it,
                        Modifier
                            .padding(start = 4.dp)
                            .testTag("call-instruction-save-error"),
                        style = MikaType.Hint,
                        color = c.bad,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(row.copy(title = title, situation = situation, response = response, expiresAtMs = expiry))
                },
                modifier = Modifier.testTag("call-instruction-save"),
                enabled = canSave,
            ) {
                Text(stringResource(R.string.call_instructions_save), textAlign = TextAlign.Center)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("call-instruction-cancel"),
                enabled = !saving,
            ) {
                Text(stringResource(R.string.call_instructions_cancel), textAlign = TextAlign.Center)
            }
        },
    )
}
