package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Checklist
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

// The template as the builder edits it --------------------------------------------------------------

sealed interface Operand {
    data class Step(val id: String) : Operand
    data class Field(val key: String) : Operand
    data class Value(val value: String) : Operand
}

sealed interface Cond {
    /** mode: all (and), any (or), none (not any) */
    data class Group(val mode: String, val parts: List<Cond>) : Cond
    data class Compare(val op: String, val left: Operand, val right: Operand? = null, val right2: Operand? = null) : Cond
}

sealed interface Block {
    val id: String
    data class Step(override val id: String, val label: String, val input: String = "check", val required: Boolean = false,
                    val options: List<String> = emptyList(), val unit: String = "", val min: String = "", val max: String = "",
                    val help: String = "", val showIf: Cond? = null) : Block
    data class Heading(override val id: String, val label: String) : Block
    data class If(override val id: String, val branches: List<Pair<Cond, List<Block>>>, val otherwise: List<Block>?) : Block
    data class Repeat(override val id: String, val label: String, val times: Operand, val blocks: List<Block>) : Block
}

private val INPUT_LABELS = listOf("check" to "Tick box", "yes_no" to "Yes / no", "number" to "Number", "text" to "Text",
    "choice" to "Choice", "multi" to "Several choices", "photo" to "Photo", "signature" to "Signature", "date" to "Date")
private val OP_LABELS = listOf("eq" to "is", "ne" to "isn't", "gt" to "more than", "ge" to "at least", "lt" to "less than",
    "le" to "at most", "between" to "between", "contains" to "contains", "answered" to "is answered", "empty" to "is empty")
private val BUILTIN_FIELDS = listOf("manufacturer" to "Item manufacturer", "model" to "Item model", "serial" to "Item serial",
    "category" to "Item category", "name" to "Item name", "status" to "Item status")

// JSON <-> builder ---------------------------------------------------------------------------------------

private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.objs(k: String) = (this[k] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

private fun operandFrom(o: JsonObject?): Operand = when {
    o == null -> Operand.Value("")
    "step" in o -> Operand.Step(o.s("step") ?: "")
    "field" in o -> Operand.Field(o.s("field") ?: "")
    else -> Operand.Value((o["value"] as? JsonPrimitive)?.contentOrNull ?: "")
}

private fun condFrom(o: JsonObject?): Cond? {
    o ?: return null
    return when {
        "all" in o -> Cond.Group("all", o.objs("all").mapNotNull { condFrom(it) })
        "any" in o -> Cond.Group("any", o.objs("any").mapNotNull { condFrom(it) })
        "not" in o -> {
            val inner = o["not"] as? JsonObject
            if (inner != null && "any" in inner) Cond.Group("none", inner.objs("any").mapNotNull { condFrom(it) })
            else Cond.Group("none", listOfNotNull(condFrom(inner)))
        }
        "op" in o -> Cond.Compare(o.s("op") ?: "eq", operandFrom(o["left"] as? JsonObject),
            (o["right"] as? JsonObject)?.let { operandFrom(it) }, (o["right2"] as? JsonObject)?.let { operandFrom(it) })
        else -> Cond.Group("all", emptyList())
    }
}

fun blocksFrom(arr: JsonArray): List<Block> = arr.mapNotNull { el ->
    val o = el as? JsonObject ?: return@mapNotNull null
    val id = o.s("id") ?: return@mapNotNull null
    when (o.s("type")) {
        "heading" -> Block.Heading(id, o.s("label") ?: "")
        "step" -> Block.Step(id, o.s("label") ?: "", o.s("input") ?: "check",
            (o["required"] as? JsonPrimitive)?.booleanOrNull == true,
            (o["options"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
            o.s("unit") ?: "", (o["min"] as? JsonPrimitive)?.doubleOrNull?.clean() ?: "",
            (o["max"] as? JsonPrimitive)?.doubleOrNull?.clean() ?: "", o.s("help") ?: "", condFrom(o["show_if"] as? JsonObject))
        "if" -> Block.If(id, o.objs("branches").map { (condFrom(it["when"] as? JsonObject) ?: Cond.Group("all", emptyList())) to
            blocksFrom(it["blocks"] as? JsonArray ?: JsonArray(emptyList())) },
            (o["else"] as? JsonArray)?.let { blocksFrom(it) })
        "repeat" -> Block.Repeat(id, o.s("label") ?: "", operandFrom(o["times"] as? JsonObject),
            blocksFrom(o["blocks"] as? JsonArray ?: JsonArray(emptyList())))
        else -> null
    }
}

private fun Double.clean() = if (this % 1.0 == 0.0) toLong().toString() else toString()

private fun valueJson(v: String): JsonPrimitive = v.trim().toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(v.trim())

private fun operandJson(o: Operand) = buildJsonObject {
    when (o) {
        is Operand.Step -> put("step", o.id)
        is Operand.Field -> put("field", o.key)
        is Operand.Value -> put("value", valueJson(o.value))
    }
}

private fun condJson(c: Cond): JsonObject = when (c) {
    is Cond.Compare -> buildJsonObject {
        put("op", c.op); put("left", operandJson(c.left))
        c.right?.let { put("right", operandJson(it)) }; c.right2?.let { put("right2", operandJson(it)) }
    }
    is Cond.Group -> {
        val parts = JsonArray(c.parts.map { condJson(it) })
        when (c.mode) {
            "any" -> buildJsonObject { put("any", parts) }
            "none" -> buildJsonObject { put("not", buildJsonObject { put("any", parts) }) }
            else -> buildJsonObject { put("all", parts) }
        }
    }
}

fun blocksJson(list: List<Block>): JsonArray = JsonArray(list.map { b ->
    when (b) {
        is Block.Heading -> buildJsonObject { put("type", "heading"); put("id", b.id); put("label", b.label) }
        is Block.Step -> buildJsonObject {
            put("type", "step"); put("id", b.id); put("label", b.label); put("input", b.input)
            if (b.required) put("required", true)
            if (b.input == "choice" || b.input == "multi") put("options", buildJsonArray { b.options.forEach { add(JsonPrimitive(it)) } })
            if (b.input == "number") {
                if (b.unit.isNotBlank()) put("unit", b.unit)
                b.min.toDoubleOrNull()?.let { put("min", it) }; b.max.toDoubleOrNull()?.let { put("max", it) }
            }
            if (b.help.isNotBlank()) put("help", b.help)
            b.showIf?.let { put("show_if", condJson(it)) }
        }
        is Block.If -> buildJsonObject {
            put("type", "if"); put("id", b.id)
            put("branches", JsonArray(b.branches.map { (c, inner) ->
                buildJsonObject { put("when", condJson(c)); put("blocks", blocksJson(inner)) } }))
            b.otherwise?.let { put("else", blocksJson(it)) }
        }
        is Block.Repeat -> buildJsonObject {
            put("type", "repeat"); put("id", b.id); put("label", b.label); put("times", operandJson(b.times))
            put("blocks", blocksJson(b.blocks))
        }
    }
})

// Tree edits --------------------------------------------------------------------------------------------

private fun List<Block>.replace(id: String, with: (Block) -> Block?): List<Block> = mapNotNull { b ->
    if (b.id == id) with(b) else when (b) {
        is Block.If -> b.copy(branches = b.branches.map { (c, inner) -> c to inner.replace(id, with) },
            otherwise = b.otherwise?.replace(id, with))
        is Block.Repeat -> b.copy(blocks = b.blocks.replace(id, with))
        else -> b
    }
}

private fun List<Block>.move(id: String, by: Int): List<Block> {
    val i = indexOfFirst { it.id == id }
    if (i >= 0) {
        val j = (i + by).coerceIn(0, lastIndex)
        return toMutableList().apply { add(j, removeAt(i)) }
    }
    return map { b ->
        when (b) {
            is Block.If -> b.copy(branches = b.branches.map { (c, inner) -> c to inner.move(id, by) }, otherwise = b.otherwise?.move(id, by))
            is Block.Repeat -> b.copy(blocks = b.blocks.move(id, by))
            else -> b
        }
    }
}

/** Steps a block may look at: earlier ones, not hidden inside a repeat it isn't in. */
private fun earlierSteps(all: List<Block>, target: String): List<Block.Step> {
    val out = mutableListOf<Block.Step>()
    fun walk(list: List<Block>): Boolean {
        for (b in list) {
            if (b.id == target) return true
            when (b) {
                is Block.Step -> out += b
                is Block.If -> {
                    for ((_, inner) in b.branches) if (walk(inner)) return true
                    b.otherwise?.let { if (walk(it)) return true }
                }
                is Block.Repeat -> {
                    val before = out.size
                    if (walk(b.blocks)) return true
                    // The target isn't in this repeat, so its steps can't be used
                    while (out.size > before) out.removeAt(out.lastIndex)
                }
                else -> {}
            }
        }
        return false
    }
    walk(all)
    return out
}

private var counter = System.currentTimeMillis() % 100000
private fun newId(prefix: String) = "$prefix${counter++}"

// The builder screen --------------------------------------------------------------------------------------

private sealed interface Editing {
    data class StepE(val block: Block.Step, val isNew: Boolean, val parent: String?, val branch: Int) : Editing
    data class RepeatE(val block: Block.Repeat, val isNew: Boolean, val parent: String?, val branch: Int) : Editing
    data class CondE(val title: String, val cond: Cond?, val forBlock: String, val save: (Cond?) -> Unit) : Editing
    data class AddE(val parent: String?, val branch: Int) : Editing
}

/** The builder's unsaved work. It lives outside the screen so "Try it" (which covers it) doesn't wipe it. */
internal class BuilderDraft(loaded: Boolean) {
    var loaded by mutableStateOf(loaded)
    var name by mutableStateOf("")
    var description by mutableStateOf("")
    var blocks by mutableStateOf<List<Block>>(emptyList())
    /** As it was when it was opened, to know if there's anything to lose */
    var opened: List<Any> = listOf("", "", emptyList<Block>())
}

internal object BuilderDrafts {
    private val drafts = mutableMapOf<String, BuilderDraft>()
    fun key(id: String?, attachTo: String?) = "$id|$attachTo"
    fun get(id: String?, attachTo: String?) = drafts.getOrPut(key(id, attachTo)) { BuilderDraft(loaded = id == null) }
    /** Forgets drafts whose builder is no longer open */
    fun keepOnly(keys: Collection<String>) { drafts.keys.retainAll(keys.toSet()) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TemplateBuilderScreen(app: WireTrackApp, id: String?, attachTo: String?, open: (Sub) -> Unit,
                          onSaved: (templateId: String) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val draft = remember(id, attachTo) { BuilderDrafts.get(id, attachTo) }
    var loaded by draft::loaded
    var name by draft::name
    var description by draft::description
    var blocks by draft::blocks
    var editing by remember { mutableStateOf<Editing?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var fieldKeys by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }

    LaunchedEffect(id) {
        runCatching { InvCache.get(app) }.getOrNull()?.let { m ->
            fieldKeys = m.categories.flatMap { c -> c.fields.map { it.key to "${c.name}: ${it.label}" } }.distinctBy { it.first }
        }
        if (id == null || loaded) return@LaunchedEffect
        try {
            val t = app.api.template(id)
            name = t.name; description = t.description; blocks = blocksFrom(t.blocks)
            draft.opened = listOf(name, description, blocks); loaded = true
        } catch (e: Exception) { error = e.friendly() }
    }

    fun addTo(parent: String?, branch: Int, b: Block) {
        if (parent == null) { blocks = blocks + b; return }
        blocks = blocks.replace(parent) { p ->
            when (p) {
                is Block.If -> if (branch < 0) p.copy(otherwise = (p.otherwise ?: emptyList()) + b)
                    else p.copy(branches = p.branches.mapIndexed { i, (c, inner) -> if (i == branch) c to inner + b else c to inner })
                is Block.Repeat -> p.copy(blocks = p.blocks + b)
                else -> p
            }
        }
    }

    val json = blocksJson(blocks)
    val problems = remember(json) { if (blocks.isEmpty()) emptyList() else Checklist.validate(json) }

    when (val e = editing) {
        is Editing.AddE -> AlertDialog(properties = keepOpen, 
            onDismissRequest = { editing = null },
            title = { Text("Add") },
            text = {
                Column {
                    listOf("step" to "A step (something to check, measure or answer)", "heading" to "A heading",
                        "if" to "If… (steps only when something is true)", "repeat" to "Repeat… (e.g. for each string)").forEach { (k, l) ->
                        TextButton(onClick = {
                            editing = null
                            when (k) {
                                "step" -> editing = Editing.StepE(Block.Step(newId("s"), "", required = true), true, e.parent, e.branch)
                                "heading" -> addTo(e.parent, e.branch, Block.Heading(newId("h"), "New section"))
                                "if" -> {
                                    val b = Block.If(newId("if"), listOf(Cond.Group("all", emptyList()) to emptyList()), null)
                                    addTo(e.parent, e.branch, b)
                                    editing = Editing.CondE("If…", null, b.id) { c ->
                                        blocks = blocks.replace(b.id) { (it as Block.If).copy(branches = listOf((c ?: Cond.Group("all", emptyList())) to emptyList())) }
                                    }
                                }
                                "repeat" -> editing = Editing.RepeatE(Block.Repeat(newId("r"), "", Operand.Value("2"), emptyList()), true, e.parent, e.branch)
                            }
                        }) { Text(l) }
                    }
                }
            },
            confirmButton = {}, dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
        is Editing.StepE -> StepDialog(e.block, earlierSteps(blocks, e.block.id), fieldKeys,
            onCondition = { cond, save -> editing = Editing.CondE("Only show when…", cond, e.block.id) { c -> save(c) } },
            onDismiss = { editing = null }) { saved ->
            if (e.isNew) addTo(e.parent, e.branch, saved) else blocks = blocks.replace(saved.id) { saved }
            editing = null
        }
        is Editing.RepeatE -> RepeatDialog(e.block, earlierSteps(blocks, e.block.id).filter { it.input == "number" },
            onDismiss = { editing = null }) { saved ->
            if (e.isNew) addTo(e.parent, e.branch, saved) else blocks = blocks.replace(saved.id) { saved }
            editing = null
        }
        is Editing.CondE -> ConditionDialog(e.title, e.cond, earlierSteps(blocks, e.forBlock), fieldKeys,
            onDismiss = { editing = null }) { c -> e.save(c); editing = null }
        null -> {}
    }

    val leave = guardedBack(ready = loaded, now = listOf(name, description, blocks), start = draft.opened, onBack = onBack)
    Page(if (id == null) "New checklist" else "Edit checklist", onBack = leave, actions = {
        TextButton(enabled = blocks.isNotEmpty(), onClick = {
            open(Sub.TryTemplate(name.ifBlank { "Checklist" }, json.toString()))
        }) { Text("Try it") }
    }) {
        ErrorBox(error)
        if (!loaded) return@Page Loading()
        Field(name, { name = it }, "Name", supporting = "e.g. Inverter commissioning, DB board handover")
        Field(description, { description = it }, "What it's for (optional)")
        Text("Steps", style = MaterialTheme.typography.titleMedium)
        if (blocks.isEmpty()) Muted("Add the first step. Steps can be tick boxes, measurements, choices or photos; " +
            "If and Repeat add the logic.")
        BlockList(blocks, null, 0, depth = 0, steps = { earlierSteps(blocks, it) },
            onEdit = { b ->
                editing = when (b) {
                    is Block.Step -> Editing.StepE(b, false, null, 0)
                    is Block.Repeat -> Editing.RepeatE(b, false, null, 0)
                    is Block.Heading -> null
                    is Block.If -> null
                }
            },
            onRename = { b, label -> blocks = blocks.replace(b.id) { (it as? Block.Heading)?.copy(label = label) ?: it } },
            onDelete = { b -> blocks = blocks.replace(b.id) { null } },
            onMove = { b, by -> blocks = blocks.move(b.id, by) },
            onAdd = { parent, branch -> editing = Editing.AddE(parent, branch) },
            onBranch = { ifBlock, index ->
                val current = ifBlock.branches.getOrNull(index)?.first
                editing = Editing.CondE(if (index == 0) "If…" else "Else if…", current, ifBlock.id) { c ->
                    blocks = blocks.replace(ifBlock.id) { b ->
                        val i = b as Block.If
                        i.copy(branches = i.branches.mapIndexed { n, br -> if (n == index) (c ?: br.first) to br.second else br })
                    }
                }
            },
            onAddBranch = { ifBlock ->
                editing = Editing.CondE("Else if…", null, ifBlock.id) { c ->
                    blocks = blocks.replace(ifBlock.id) { b ->
                        val i = b as Block.If
                        i.copy(branches = i.branches + ((c ?: Cond.Group("all", emptyList())) to emptyList()))
                    }
                }
            },
            onToggleElse = { ifBlock ->
                blocks = blocks.replace(ifBlock.id) { b -> (b as Block.If).copy(otherwise = if (b.otherwise == null) emptyList() else null) }
            },
        )
        SecondButton("+ Add", { editing = Editing.AddE(null, 0) })
        problems.forEach { ErrorBox(it.message) }
        BigButton(if (attachTo != null) "Save and add to the item" else "Save checklist", {
            busy = true; error = null
            scope.launch {
                try {
                    val saved = app.api.saveTemplate(id, buildJsonObject {
                        if (id == null) put("id", java.util.UUID.randomUUID().toString())
                        put("name", name.trim()); put("description", description.trim()); put("blocks", json)
                    })
                    onSaved(saved.id)
                } catch (e: Exception) { error = e.friendly() } finally { busy = false }
            }
        }, busy = busy, enabled = name.isNotBlank() && blocks.isNotEmpty() && problems.isEmpty())
    }
}

@Composable
private fun BlockList(
    list: List<Block>, parent: String?, branch: Int, depth: Int, steps: (String) -> List<Block.Step>,
    onEdit: (Block) -> Unit, onRename: (Block, String) -> Unit, onDelete: (Block) -> Unit, onMove: (Block, Int) -> Unit,
    onAdd: (String?, Int) -> Unit, onBranch: (Block.If, Int) -> Unit, onAddBranch: (Block.If) -> Unit, onToggleElse: (Block.If) -> Unit,
) {
    val indent = Modifier.padding(start = (depth * 14).dp)
    for (b in list) {
        val controls: @Composable () -> Unit = {
            IconButton(onClick = { onMove(b, -1) }) { Icon(Icons.Outlined.ArrowUpward, "Move up") }
            IconButton(onClick = { onMove(b, 1) }) { Icon(Icons.Outlined.ArrowDownward, "Move down") }
            IconButton(onClick = { onDelete(b) }) { Icon(Icons.Outlined.Delete, "Remove") }
        }
        when (b) {
            is Block.Heading -> Row(indent, verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(b.label, { onRename(b, it) }, label = { Text("Heading") }, singleLine = true, modifier = Modifier.weight(1f))
                controls()
            }
            is Block.Step -> Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium, modifier = indent) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(b.label.ifBlank { "(no text)" } + if (b.required) " *" else "")
                        Muted(INPUT_LABELS.first { it.first == b.input }.second +
                            (if (b.showIf != null) " · only when ${describe(b.showIf, steps(b.id))}" else ""))
                    }
                    IconButton(onClick = { onEdit(b) }) { Icon(Icons.Outlined.Edit, "Edit") }
                    controls()
                }
            }
            is Block.Repeat -> Surface(border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary), shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface, modifier = indent.fillMaxWidth()) {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Repeat \"${b.label}\" ${describeTimes(b.times, steps(b.id))}", Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                        IconButton(onClick = { onEdit(b) }) { Icon(Icons.Outlined.Edit, "Edit") }
                        controls()
                    }
                    BlockList(b.blocks, b.id, 0, depth + 1, steps, onEdit, onRename, onDelete, onMove, onAdd, onBranch, onAddBranch, onToggleElse)
                    TextButton(onClick = { onAdd(b.id, 0) }) { Text("+ Add inside repeat") }
                }
            }
            is Block.If -> Surface(border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary), shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface, modifier = indent.fillMaxWidth()) {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    b.branches.forEachIndexed { i, (cond, inner) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${if (i == 0) "If" else "Else if"} ${describe(cond, steps(b.id))}", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleSmall)
                            IconButton(onClick = { onBranch(b, i) }) { Icon(Icons.Outlined.Edit, "Edit condition") }
                            if (i == 0) controls()
                        }
                        BlockList(inner, b.id, i, depth + 1, steps, onEdit, onRename, onDelete, onMove, onAdd, onBranch, onAddBranch, onToggleElse)
                        TextButton(onClick = { onAdd(b.id, i) }) { Text("+ Add here") }
                    }
                    b.otherwise?.let { other ->
                        Text("Else (none of the above)", style = MaterialTheme.typography.titleSmall)
                        BlockList(other, b.id, -1, depth + 1, steps, onEdit, onRename, onDelete, onMove, onAdd, onBranch, onAddBranch, onToggleElse)
                        TextButton(onClick = { onAdd(b.id, -1) }) { Text("+ Add here") }
                    }
                    Row {
                        TextButton(onClick = { onAddBranch(b) }) { Text("+ Else if") }
                        TextButton(onClick = { onToggleElse(b) }) { Text(if (b.otherwise == null) "+ Else" else "Remove else") }
                    }
                }
            }
        }
    }
}

private fun operandText(o: Operand?, steps: List<Block.Step>): String = when (o) {
    null -> "?"
    is Operand.Step -> "\"${steps.firstOrNull { it.id == o.id }?.label ?: o.id}\""
    is Operand.Field -> BUILTIN_FIELDS.firstOrNull { it.first == o.key }?.second?.lowercase() ?: "item ${o.key}"
    is Operand.Value -> "\"${o.value}\""
}

private fun describe(c: Cond?, steps: List<Block.Step>): String = when (c) {
    null -> "…"
    is Cond.Compare -> {
        val op = OP_LABELS.firstOrNull { it.first == c.op }?.second ?: c.op
        when (c.op) {
            "answered", "empty" -> "${operandText(c.left, steps)} $op"
            "between" -> "${operandText(c.left, steps)} between ${operandText(c.right, steps)} and ${operandText(c.right2, steps)}"
            else -> "${operandText(c.left, steps)} $op ${operandText(c.right, steps)}"
        }
    }
    is Cond.Group -> if (c.parts.isEmpty()) "(set a condition)" else {
        val joined = c.parts.joinToString(if (c.mode == "any") " or " else " and ") {
            val d = describe(it, steps); if (it is Cond.Group && it.parts.size > 1) "($d)" else d
        }
        if (c.mode == "none") "not ($joined)" else joined
    }
}

private fun describeTimes(t: Operand, steps: List<Block.Step>) = when (t) {
    is Operand.Value -> "${t.value} times"
    is Operand.Step -> "once per \"${steps.firstOrNull { it.id == t.id }?.label ?: t.id}\""
    is Operand.Field -> "per item ${t.key}"
}

// Dialogs ---------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepDialog(step: Block.Step, earlier: List<Block.Step>, fieldKeys: List<Pair<String, String>>,
                       onCondition: (Cond?, (Cond?) -> Unit) -> Unit, onDismiss: () -> Unit, onSave: (Block.Step) -> Unit) {
    var s by remember { mutableStateOf(step) }
    var options by remember { mutableStateOf(step.options.joinToString(", ")) }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text(if (step.label.isBlank()) "New step" else "Edit step") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(s.label, { s = s.copy(label = it) }, "What to do or check", supporting = "e.g. Measure Voc, DC isolator labelled")
                Text("Answer", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    INPUT_LABELS.forEach { (k, l) -> FilterChip(s.input == k, { s = s.copy(input = k) }, { Text(l) }) }
                }
                if (s.input == "choice" || s.input == "multi") Field(options, { options = it }, "Choices, separated by commas")
                if (s.input == "number") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(s.unit, { s = s.copy(unit = it) }, label = { Text("Unit") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(s.min, { s = s.copy(min = it) }, label = { Text("Lowest") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(s.max, { s = s.copy(max = it) }, label = { Text("Highest") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Must be answered", Modifier.weight(1f)); Switch(checked = s.required, onCheckedChange = { s = s.copy(required = it) })
                }
                Field(s.help, { s = s.copy(help = it) }, "Hint (optional)")
                Text("When it shows", style = MaterialTheme.typography.titleSmall)
                Text(if (s.showIf == null) "Always" else "Only when ${describe(s.showIf, earlier)}")
                Row {
                    TextButton(onClick = { onCondition(s.showIf) { c -> s = s.copy(showIf = c) } }) {
                        Text(if (s.showIf == null) "Only show when…" else "Change condition")
                    }
                    if (s.showIf != null) TextButton(onClick = { s = s.copy(showIf = null) }) { Text("Always show") }
                }
                if (fieldKeys.isEmpty() && earlier.isEmpty()) Muted("Conditions can use earlier steps and the item's details.")
            }
        },
        confirmButton = {
            TextButton(enabled = s.label.isNotBlank(), onClick = {
                onSave(s.copy(label = s.label.trim(), options = options.split(",").map { it.trim() }.filter { it.isNotEmpty() }))
            }) { Text("Done") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepeatDialog(r: Block.Repeat, numberSteps: List<Block.Step>, onDismiss: () -> Unit, onSave: (Block.Repeat) -> Unit) {
    var label by remember { mutableStateOf(r.label) }
    var times by remember { mutableStateOf(r.times) }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text("Repeat") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(label, { label = it }, "What each round is", supporting = "e.g. String, Circuit, Battery")
                Text("How many times", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    numberSteps.forEach { st ->
                        FilterChip((times as? Operand.Step)?.id == st.id, { times = Operand.Step(st.id) }, { Text("The answer to \"${st.label}\"") })
                    }
                    FilterChip(times is Operand.Value, { times = Operand.Value((times as? Operand.Value)?.value ?: "2") }, { Text("A fixed number") })
                }
                if (times is Operand.Value) OutlinedTextField((times as Operand.Value).value, { times = Operand.Value(it.filter { c -> c.isDigit() }) },
                    label = { Text("Times") }, singleLine = true)
                if (numberSteps.isEmpty()) Muted("Tip: add a number step before it (\"How many strings?\") to repeat once per answer.")
            }
        },
        confirmButton = { TextButton(enabled = label.isNotBlank(), onClick = { onSave(r.copy(label = label.trim(), times = times)) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** and / or / not, with groups inside groups for brackets. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConditionDialog(title: String, initial: Cond?, steps: List<Block.Step>, fieldKeys: List<Pair<String, String>>,
                            onDismiss: () -> Unit, onSave: (Cond?) -> Unit) {
    var root by remember {
        mutableStateOf<Cond.Group>(when (initial) {
            is Cond.Group -> initial
            is Cond.Compare -> Cond.Group("all", listOf(initial))
            null -> Cond.Group("all", listOf(Cond.Compare("eq", steps.lastOrNull()?.let { Operand.Step(it.id) } ?: Operand.Field("manufacturer"), Operand.Value(""))))
        })
    }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GroupEditor(root, steps, fieldKeys, depth = 0) { root = it }
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                    Text("Reads: ${describe(root, steps)}", Modifier.padding(10.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(if (root.parts.size == 1 && root.mode == "all") root.parts[0] else root) }) { Text("Done") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupEditor(g: Cond.Group, steps: List<Block.Step>, fieldKeys: List<Pair<String, String>>, depth: Int,
                        onChange: (Cond.Group) -> Unit) {
    Surface(border = if (depth > 0) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(if (depth > 0) 8.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("all" to "All of these (and)", "any" to "Any of these (or)", "none" to "None of these (not)").forEach { (k, l) ->
                    FilterChip(g.mode == k, { onChange(g.copy(mode = k)) }, { Text(l) })
                }
            }
            g.parts.forEachIndexed { i, part ->
                Row(verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        when (part) {
                            is Cond.Compare -> CompareEditor(part, steps, fieldKeys) { c -> onChange(g.copy(parts = g.parts.toMutableList().also { it[i] = c })) }
                            is Cond.Group -> GroupEditor(part, steps, fieldKeys, depth + 1) { c -> onChange(g.copy(parts = g.parts.toMutableList().also { it[i] = c })) }
                        }
                    }
                    IconButton(onClick = { onChange(g.copy(parts = g.parts.toMutableList().also { it.removeAt(i) })) }) {
                        Icon(Icons.Outlined.Close, "Remove")
                    }
                }
            }
            Row {
                TextButton(onClick = { onChange(g.copy(parts = g.parts + Cond.Compare("eq",
                    steps.lastOrNull()?.let { Operand.Step(it.id) } ?: Operand.Field("manufacturer"), Operand.Value("")))) }) { Text("+ Condition") }
                if (depth < 3) TextButton(onClick = { onChange(g.copy(parts = g.parts + Cond.Group("any", emptyList()))) }) { Text("+ Group (brackets)") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompareEditor(c: Cond.Compare, steps: List<Block.Step>, fieldKeys: List<Pair<String, String>>, onChange: (Cond.Compare) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val leftStep = (c.left as? Operand.Step)?.let { l -> steps.firstOrNull { it.id == l.id } }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { picking = !picking }) { Text(operandText(c.left, steps).ifBlank { "Choose…" } + " ▾") }
        if (picking) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            steps.forEach { st -> FilterChip(leftStep?.id == st.id, { onChange(c.copy(left = Operand.Step(st.id))); picking = false }, { Text(st.label) }) }
            (BUILTIN_FIELDS + fieldKeys).forEach { (k, l) ->
                FilterChip((c.left as? Operand.Field)?.key == k, { onChange(c.copy(left = Operand.Field(k))); picking = false }, { Text(l) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OP_LABELS.forEach { (k, l) -> FilterChip(c.op == k, { onChange(c.copy(op = k)) }, { Text(l) }) }
        }
        if (c.op != "answered" && c.op != "empty") {
            val options = when (leftStep?.input) {
                "yes_no" -> listOf("yes", "no")
                "choice", "multi" -> leftStep.options
                else -> emptyList()
            }
            if (options.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                options.forEach { o -> FilterChip((c.right as? Operand.Value)?.value == o, { onChange(c.copy(right = Operand.Value(o))) }, { Text(o) }) }
            } else {
                OutlinedTextField((c.right as? Operand.Value)?.value ?: "", { onChange(c.copy(right = Operand.Value(it))) },
                    label = { Text("Value") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            if (c.op == "between") OutlinedTextField((c.right2 as? Operand.Value)?.value ?: "", { onChange(c.copy(right2 = Operand.Value(it))) },
                label = { Text("and") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
    }
}

