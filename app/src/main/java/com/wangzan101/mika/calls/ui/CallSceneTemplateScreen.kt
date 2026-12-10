package com.wangzan101.mika.calls.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.CallPolicy
import com.wangzan101.mika.calls.CallTaskBrief
import com.wangzan101.mika.calls.persona.CallPersonaSettings
import com.wangzan101.mika.calls.persona.PhoneScript
import com.wangzan101.mika.calls.persona.SceneTemplate
import com.wangzan101.mika.ui.components.ActionSheet
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.InputRow
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.PillTone
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SelectChip
import com.wangzan101.mika.ui.components.SheetAction
import com.wangzan101.mika.ui.components.StatusPill
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme

/*
 * 场景模板。常打的那类电话(订位、报修、催件…)各存一份任务,拨号时套用,店名、时间按实际改。
 * 管理页照「设置 › 人格 › 管理人格」:列表一行 = 名称 + 一行任务摘要 + 场景类型,点一行弹操作面板,末尾「新建模板」;
 * 编辑页改的是草稿,点「保存」才写下去。外拨页目标下面一行「场景模板」可以直接选一个填进去;
 * 模型那边,拨号工具的说明里列着这些模板(见 AndroidPhoneCallPort.callTemplates)。
 * 场景类型决定通话前准备哪份必问清单、用不用紧急口吻(见 PersonaCalls.scene)。
 */

/** 紧急类模板旁的说明:Mika 不拨紧急号码,这几个只作示例。 */
private const val EMERGENCY_NOTE = "Mika 不拨 110/119/120 等紧急号码，这个只作示例"

internal fun sceneTypeLabel(key: String): String = PhoneScript.sceneLabel(key)

/** 模板存的号码怎么显示:「张三 138…」或只有号码;没存为空。 */
internal fun templateNumberLabel(t: SceneTemplate): String =
    if (!t.hasNumber) "" else listOf(t.contact, "\u2066${t.number}\u2069").filter { it.isNotBlank() }.joinToString(" ")

/** 编辑页里选中的场景类型下面那句:会准备哪些回答。 */
private fun sceneNote(key: String): String {
    if (key == PhoneScript.SCENE_GENERAL) return "不套必问清单，按任务内容现想。"
    val asks = PhoneScript.REQUIRED[key].orEmpty().map { it.ask.removePrefix("问").removePrefix("说").substringBefore("（") }
    val head = if (key in PhoneScript.EMERGENCY) "急事口吻、不主动挂断、想得更细。" else ""
    return head + if (asks.isEmpty()) "" else "通话前会准备好对方可能问的：" + asks.joinToString("、") + "。"
}

// ---------------------------------------------------------------- 外拨页里的选择行

/** 外拨页目标下面一行:点开从模板里选一个,任务填进目标、场景类型随之带上;已套用时行尾显示场景类型。 */
@Composable
internal fun CallTemplatePickerRow(draft: CallTaskDraft, enabled: Boolean, onManage: () -> Unit) {
    val cfg by CallPersonaSettings.get(LocalContext.current).state.collectAsState()
    var picking by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf<SceneTemplate?>(null) }
    fun pick(t: SceneTemplate) {
        val askTask = draft.hasTask && draft.goal.trim() != t.task.trim()
        if (askTask || draft.templateNumberConflict(t)) replacing = t else draft.useTemplate(t)
    }
    ListRow(
        MikaIcons.ListChecks, "场景模板", first = true,
        onClick = { if (cfg.templates.isEmpty()) onManage() else { picking = true } }.takeIf { enabled },
        modifier = Modifier.testTag("call-task-template"),
    ) {
        if (draft.scene.isNotEmpty()) StatusPill(sceneTypeLabel(draft.scene), PillTone.Accent)
        else RowValue(if (cfg.templates.isEmpty()) "去新建" else "选一个")
        RowChevron()
    }
    if (picking) {
        ActionSheet(
            "选场景模板，任务会填进目标，可以再改",
            buildList {
                cfg.templates.forEach { t ->
                    val num = templateNumberLabel(t)
                    add(SheetAction(t.name.ifBlank { "未命名" } + " · " + sceneTypeLabel(t.scene) + if (num.isEmpty()) "" else " · $num") { pick(t) })
                }
                if (draft.scene.isNotEmpty()) add(SheetAction("不用模板的场景类型", searchable = false) { draft.scene = "" })
                add(SheetAction("管理模板", MikaIcons.Gear, searchable = false) { onManage() })
            },
            searchHint = "搜索模板",
            onDismiss = { picking = false },
        )
    }
    replacing?.let { t ->
        TemplateReplaceDialog(t, draft, onConfirm = { withNumber -> draft.useTemplate(t, withNumber); replacing = null },
            onDismiss = { replacing = null })
    }
}

/**
 * 套用模板前问一句:草稿里已写了别的任务,或模板存的号码和外拨页已填的号码不同。
 * 号码不同时多一个勾选「号码也换成…」,默认勾上;不勾就只换任务。[onConfirm] 的参数是要不要换号码。
 */
@Composable
internal fun TemplateReplaceDialog(t: SceneTemplate, draft: CallTaskDraft, onConfirm: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val askTask = draft.hasTask && draft.goal.trim() != t.task.trim()
    val askNumber = draft.templateNumberConflict(t)
    var withNumber by remember(t.id) { mutableStateOf(true) }
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text("换成「${t.name.ifBlank { "未命名" }}」？") },
        text = {
            Column {
                Text(when {
                    askTask && askNumber -> "现在写的目标和补充交代会换成这个模板的任务，SIM 不变。"
                    askTask -> "现在写的目标和补充交代会换成这个模板的任务，号码和 SIM 不变。"
                    else -> "目标填这个模板的任务，SIM 不变。"
                })
                if (askNumber) Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 8.dp)
                        .toggleable(withNumber, role = Role.Checkbox) { withNumber = it }
                        .testTag("call-template-replace-number"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(withNumber, onCheckedChange = null)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text("号码也换成 ${templateNumberLabel(t)}")
                        Text("现在是 \u2066${draft.number}\u2069" + draft.contactName.takeIf { it.isNotEmpty() }?.let { "（$it）" }.orEmpty(),
                            color = MikaTheme.colors.ink3)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ onConfirm(askNumber && withNumber || (!askNumber && draft.number.isBlank())) }, Modifier.testTag("call-template-replace")) { Text("换") }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// ---------------------------------------------------------------- 管理页

/**
 * 场景模板页。[onUse] 为 null 时(锁屏拨出待办、正在拨号)不出「用这个打电话」。
 * 「用这个打电话」只是把任务填进外拨页,号码、SIM 和拨号确认照旧在那里。
 */
@Composable
fun CallSceneTemplateScreen(onBack: () -> Unit, onUse: ((SceneTemplate) -> Unit)?) {
    val settings = CallPersonaSettings.get(LocalContext.current)
    // 正在编辑的模板 id;NEW_TEMPLATE 是新建(保存时才真的加进列表)
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val open = editing
    if (open != null) {
        val cfg by settings.state.collectAsState()
        val t = cfg.templates.firstOrNull { it.id == open }
        val blank = remember(open) { SceneTemplate(SceneTemplate.newId(), "", PhoneScript.SCENE_GENERAL, "") }
        TemplateEditor(
            template = t ?: blank,
            isNew = t == null,
            onSave = { settings.saveTemplate(it); editing = null },
            onBack = { editing = null },
        )
        return
    }
    BackHandler(onBack = onBack)
    TemplateList(settings, onBack, onUse, onEdit = { editing = it })
}

private const val NEW_TEMPLATE = "\u0000new"

@Composable
private fun TemplateList(
    settings: CallPersonaSettings, onBack: () -> Unit, onUse: ((SceneTemplate) -> Unit)?, onEdit: (String) -> Unit,
) {
    val cfg by settings.state.collectAsState()
    var acting by remember { mutableStateOf<SceneTemplate?>(null) }
    var deleting by remember { mutableStateOf<SceneTemplate?>(null) }
    var restoring by remember { mutableStateOf(false) }

    PageScaffold("场景模板", onBack) {
        GroupCard(note = "点一个可以用它打电话、编辑、复制或删除。预设只是示例，店名、时间、地址按实际改。对话里也可以直接说「用餐厅订位模板，店换成…」。") {
            cfg.templates.forEachIndexed { i, t ->
                ListRow(
                    null, t.name.ifBlank { "未命名" },
                    subtitle = listOf(templateNumberLabel(t), oneLine(t.task).ifEmpty { "未写任务" }).filter { it.isNotEmpty() }.joinToString(" · "),
                    detail = if (t.emergency) EMERGENCY_NOTE else null, detailColor = MikaTheme.colors.warn,
                    first = i == 0, titleMaxLines = 1, onClick = { acting = t }, modifier = Modifier.testTag("call-template-row"),
                ) { StatusPill(sceneTypeLabel(t.scene), if (t.emergency) PillTone.Warn else PillTone.Neutral) }
            }
            ListRow(MikaIcons.Plus, "新建模板", first = cfg.templates.isEmpty(), onClick = { onEdit(NEW_TEMPLATE) },
                modifier = Modifier.testTag("call-template-new"))
        }
        GroupCard {
            ListRow(MikaIcons.Refresh, "恢复默认模板", first = true, titleColor = MikaTheme.colors.accent,
                onClick = { restoring = true }, modifier = Modifier.testTag("call-template-restore"))
        }
    }

    acting?.let { t ->
        ActionSheet(
            t.name.ifBlank { "未命名" },
            listOfNotNull(
                onUse?.let { use -> SheetAction("用这个打电话", MikaIcons.Phone) { use(t) } },
                SheetAction("编辑") { onEdit(t.id) },
                SheetAction(stringResource(R.string.persona_copy)) { settings.duplicateTemplate(t.id) },
                SheetAction(stringResource(R.string.confirm_delete), destructive = true) { deleting = t },
            ),
            onDismiss = { acting = null },
        )
    }

    deleting?.let { t ->
        MikaDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除「${t.name.ifBlank { "未命名" }}」？") },
            text = { Text(if (SceneTemplate.DEFAULTS.any { it.id == t.id }) "预设的模板删了可以用「恢复默认模板」放回来。" else "删掉后找不回来。") },
            confirmButton = {
                TextButton({ settings.deleteTemplate(t.id); deleting = null }, Modifier.testTag("call-template-delete-confirm")) {
                    Text(stringResource(R.string.confirm_delete), color = MikaTheme.colors.bad)
                }
            },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (restoring) {
        MikaDialog(
            onDismissRequest = { restoring = false },
            title = { Text("恢复默认模板？") },
            text = { Text("预设的 ${SceneTemplate.DEFAULTS.size} 个改回原样，删掉的放回来；给它们存的电话号码、你自己新建和复制的都保留。") },
            confirmButton = {
                TextButton({ settings.restoreDefaultTemplates(); restoring = false }, Modifier.testTag("call-template-restore-confirm")) {
                    Text("恢复")
                }
            },
            dismissButton = { TextButton({ restoring = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * 编辑一个模板:名称、电话(v31,可选)、场景类型、任务。改的是草稿,点「保存」才写下去;有没保存的改动就离开会先问一句。
 * 电话可以手填,也可以点行尾从系统通讯录选(选择器不要通讯录权限);紧急号码、短号存不了。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplateEditor(template: SceneTemplate, isNew: Boolean, onSave: (SceneTemplate) -> Unit, onBack: () -> Unit) {
    var draft by remember(template.id) { mutableStateOf(template) }
    var leaving by remember { mutableStateOf(false) }
    // 联系人名属于哪个号码:手改成别的号码后不再显示这个名字
    var contactFor by remember(template.id) { mutableStateOf(template.number) }
    var pickedName by remember(template.id) { mutableStateOf(template.contact) }
    var pickProblem by remember(template.id) { mutableStateOf<String?>(null) }
    val pickContact = rememberPhoneContactPicker { picked ->
        when {
            picked == null -> pickProblem = "这台手机没有可用的联系人选择器，请手动输入号码"
            picked.number == null -> pickProblem = "「${picked.name.ifBlank { picked.raw }}」的号码 ${picked.raw} Mika 拨不了，没有填进来"
            else -> {
                pickProblem = null
                pickedName = picked.name; contactFor = picked.number
                draft = draft.copy(number = picked.number, contact = picked.name)
            }
        }
    }
    val dirty = draft != template
    val taskLength = draft.task.trim().length
    val tooLong = taskLength > CallTaskBrief.MAX_GOAL_CHARS
    val numberText = draft.number.trim()
    val emergencyNumber = CallPolicy.isEmergencyShortNumber(numberText)
    val numberOk = numberText.isEmpty() || (!emergencyNumber && CallPolicy.pickedNumber(numberText) != null)
    val canSave = draft.name.isNotBlank() && draft.task.isNotBlank() && !tooLong && numberOk && (dirty || isNew)
    fun leave() { if (dirty) leaving = true else onBack() }
    BackHandler { leave() }

    PageScaffold(if (isNew) "新建模板" else "编辑模板", onBack = { leave() }) {
        val numberNote = when {
            pickProblem != null -> pickProblem!!
            emergencyNumber -> "110/119/120 等紧急号码 Mika 不拨，存了也拨不出去；紧急情况请直接用手机拨打。"
            !numberOk -> "号码要是 7–15 位数字，可以带 +86、空格或横线。"
            numberText.isNotEmpty() && draft.emergency -> "紧急类模板只作示例：存了号码 Mika 也只拨普通号码，不拨紧急号码。"
            numberText.isNotEmpty() -> (if (draft.contact.isNotBlank()) "联系人：${draft.contact}。" else "") +
                "用这个模板时，外拨页号码空着就填进去；已有别的号码会先问你换不换。"
            else -> "电话可不填。填了的话，用这个模板时外拨页号码空着就直接填上。"
        }
        GroupCard(
            note = numberNote,
            noteColor = if (pickProblem != null || emergencyNumber || !numberOk) MikaTheme.colors.bad else androidx.compose.ui.graphics.Color.Unspecified,
        ) {
            InputRow("名称", draft.name, { v -> draft = draft.copy(name = v.replace('\n', ' ')) }, "比如：餐厅订位",
                first = true, modifier = Modifier.testTag("call-template-name"))
            InputRow("电话", draft.number, { v ->
                pickProblem = null
                val keep = pickedName.isNotBlank() && CallTaskDraft.sameNumber(v, contactFor)
                draft = draft.copy(number = v.replace('\n', ' '), contact = if (keep) pickedName else "")
            }, "可不填，也可从通讯录选", keyboard = KeyboardType.Phone,
                modifier = Modifier.testTag("call-template-number"),
                onClear = { pickProblem = null; draft = draft.copy(number = "", contact = "") }, clearDescription = "清空号码",
                trailing = {
                    IconButton(onClick = pickContact, modifier = Modifier.testTag("call-template-pick-contact")) {
                        Icon(MikaIcons.Person, "从通讯录选", tint = MikaTheme.colors.ink3)
                    }
                })
        }

        GroupLabel("场景类型")
        FlowRow(Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PhoneScript.SCENES.forEach { (key, label) ->
                SelectChip(label, draft.scene == key, { draft = draft.copy(scene = key) }, Modifier.testTag("call-template-scene-$key"))
            }
        }
        FooterNote(sceneNote(draft.scene) + if (draft.emergency) "$EMERGENCY_NOTE。" else "")

        GroupLabel("任务")
        GroupCard(
            note = if (tooLong) "任务最多 ${CallTaskBrief.MAX_GOAL_CHARS} 字，现在 $taskLength 字。"
            else "写清打给谁、办什么、能接受的替代。用的时候会填进外拨页的目标，可以再改。",
            noteColor = if (tooLong) MikaTheme.colors.bad else androidx.compose.ui.graphics.Color.Unspecified,
        ) {
            TextArea(draft.task, "比如：打给「某某店」，订周五晚上 6:30 三位，没位的话 7:30 以后也行。", "call-template-task") { v ->
                draft = draft.copy(task = v)
            }
        }

        MikaButton(
            stringResource(R.string.save),
            {
                val number = CallPolicy.pickedNumber(numberText).orEmpty()
                onSave(draft.copy(name = draft.name.trim(), task = draft.task.trim(), number = number,
                    contact = if (number.isEmpty()) "" else draft.contact.trim()))
            },
            size = ButtonSize.Medium, enabled = canSave,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp).testTag("call-template-save"),
        )
    }

    if (leaving) {
        MikaDialog(
            onDismissRequest = { leaving = false },
            title = { Text("放弃这次修改？") },
            text = { Text("改的内容还没保存。") },
            confirmButton = {
                TextButton({ leaving = false; onBack() }) { Text("放弃", color = MikaTheme.colors.bad) }
            },
            dismissButton = { TextButton({ leaving = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
