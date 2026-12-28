package io.github.justinmarxgit.wiretrack.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The checklist engine on the phone: which steps show and whether a checklist is complete.
 * It must agree exactly with server/wiretrack/checklist.py; both run shared/checklist-vectors.
 * Running here means steps appear the moment an answer changes, with or without signal.
 */
object Checklist {
    val INPUTS = setOf("check", "yes_no", "number", "text", "choice", "multi", "photo", "signature", "date")
    val OPERATORS = setOf("eq", "ne", "lt", "le", "gt", "ge", "contains", "answered", "empty", "between")
    private val BUILTINS = setOf("name", "manufacturer", "model", "serial", "status", "category")
    const val MAX_DEPTH = 8
    private const val MAX_REPEAT = 50
    const val MAX_ROWS = 5000  // as on the server: repeats inside repeats multiply
    private val NUMBER = Regex("""^\s*-?\d+(\.\d+)?\s*$""")

    data class Row(val kind: String, val key: String, val block: String, val depth: Int, val label: String,
                   val required: Boolean = false)

    data class Result(val rows: List<Row>, val visible: List<String>, val complete: Boolean, val answered: Int, val total: Int)

    fun keyFor(stepId: String, rounds: List<Int>) = if (rounds.isEmpty()) stepId else "$stepId@${rounds.joinToString(".")}"

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.list(k: String): List<JsonObject> =
        (this[k] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

    private fun isEmpty(v: JsonElement?): Boolean = when (v) {
        null, JsonNull -> true
        is JsonArray -> v.isEmpty()
        is JsonPrimitive -> (v.isString && v.content.isEmpty()) || v.booleanOrNull == false
        else -> false
    }

    private fun asNumber(v: JsonElement?): Double? {
        val p = v as? JsonPrimitive ?: return null
        if (!p.isString && p.booleanOrNull != null) return null
        if (!p.isString) return p.doubleOrNull
        return if (NUMBER.matches(p.content)) p.content.trim().toDouble() else null
    }

    private fun text(v: JsonElement?): String {
        val p = v as? JsonPrimitive ?: return v.toString().lowercase()
        if (!p.isString && p.booleanOrNull == true) return "true"
        if (!p.isString) p.doubleOrNull?.let { d -> if (d % 1.0 == 0.0 && kotlin.math.abs(d) < 1e15) return d.toLong().toString() }
        return p.content.trim().lowercase()
    }

    private fun compare(a: JsonElement?, b: JsonElement?): Int? {
        if (isEmpty(a) || isEmpty(b)) return null
        val na = asNumber(a)
        val nb = asNumber(b)
        if (na != null && nb != null) return na.compareTo(nb).coerceIn(-1, 1)
        return text(a).compareTo(text(b)).coerceIn(-1, 1)
    }

    private class Context(val item: JsonObject, val answers: Map<String, JsonElement>) {
        fun operand(op: JsonObject?, rounds: List<Int>): JsonElement? {
            op ?: return null
            if ("value" in op) return op["value"]
            if ("field" in op) {
                val key = op.str("field") ?: return null
                return if (key in BUILTINS) item[key] else (item["fields"] as? JsonObject)?.get(key)
            }
            if ("step" in op) return answer(op.str("step") ?: return null, rounds)
            return null
        }

        fun answer(stepId: String, rounds: List<Int>): JsonElement? {
            for (n in rounds.size downTo 0) {
                val key = keyFor(stepId, rounds.take(n))
                if (key in answers) return answers[key]
            }
            return null
        }

        fun test(cond: JsonElement?, rounds: List<Int>): Boolean {
            val c = cond as? JsonObject ?: return false
            (c["all"] as? JsonArray)?.let { parts -> return parts.all { test(it, rounds) } }
            (c["any"] as? JsonArray)?.let { parts -> return parts.any { test(it, rounds) } }
            if ("not" in c) return !test(c["not"], rounds)
            val op = c.str("op") ?: return (c["value"] as? JsonPrimitive)?.booleanOrNull == true
            val left = operand(c["left"] as? JsonObject, rounds)
            if (op == "answered") return !isEmpty(left)
            if (op == "empty") return isEmpty(left)
            val right = operand(c["right"] as? JsonObject, rounds)
            if (op == "contains") {
                if (isEmpty(left) || isEmpty(right)) return false
                if (left is JsonArray) return left.map { text(it) }.contains(text(right))
                return text(left).contains(text(right))
            }
            if (op == "between") {
                val right2 = operand(c["right2"] as? JsonObject, rounds)
                val lo = compare(left, right)
                val hi = compare(left, right2)
                return lo != null && hi != null && lo >= 0 && hi <= 0
            }
            val cmp = compare(left, right)
            if (op == "ne") return cmp == null || cmp != 0
            cmp ?: return false
            return when (op) {
                "eq" -> cmp == 0; "lt" -> cmp < 0; "le" -> cmp <= 0; "gt" -> cmp > 0; "ge" -> cmp >= 0
                else -> false
            }
        }
    }

    fun evaluate(blocks: JsonArray, item: JsonObject, answers: Map<String, JsonElement>): Result {
        val ctx = Context(item, answers)
        val rows = mutableListOf<Row>()

        fun walk(list: List<JsonObject>, rounds: List<Int>, depth: Int) {
            for (b in list) {
                if (rows.size >= MAX_ROWS) return
                val id = b.str("id") ?: continue
                when (b.str("type")) {
                    "heading" -> rows += Row("heading", keyFor(id, rounds), id, depth, b.str("label") ?: "")
                    "step" -> if (b["show_if"] == null || b["show_if"] is JsonNull || ctx.test(b["show_if"], rounds)) {
                        rows += Row("step", keyFor(id, rounds), id, depth, b.str("label") ?: "",
                            (b["required"] as? JsonPrimitive)?.booleanOrNull == true)
                    }
                    "if" -> {
                        val branch = b.list("branches").firstOrNull { ctx.test(it["when"], rounds) }
                        if (branch != null) walk(branch.list("blocks"), rounds, depth) else walk(b.list("else"), rounds, depth)
                    }
                    "repeat" -> {
                        val n = asNumber(ctx.operand(b["times"] as? JsonObject, rounds))
                        val times = if (n == null) 0 else n.toInt().coerceIn(0, MAX_REPEAT)
                        for (r in 1..times) {
                            if (rows.size >= MAX_ROWS) return
                            rows += Row("round", keyFor(id, rounds + r), id, depth, "${b.str("label") ?: ""} $r".trim())
                            walk(b.list("blocks"), rounds + r, depth + 1)
                        }
                    }
                }
            }
        }
        walk(blocks.mapNotNull { it as? JsonObject }, emptyList(), 0)
        val steps = rows.filter { it.kind == "step" }
        val required = steps.filter { it.required }
        return Result(
            rows = rows,
            visible = steps.map { it.key },
            complete = required.all { !isEmpty(answers[it.key]) } && rows.size < MAX_ROWS,
            answered = steps.count { !isEmpty(answers[it.key]) },
            total = steps.size,
        )
    }

    data class Problem(val code: String, val message: String, val block: String = "")

    /** Problems with a template (same codes as the server); empty when it's fine. */
    fun validate(blocks: JsonArray): List<Problem> {
        val errors = mutableListOf<Problem>()
        val seen = mutableMapOf<String, List<String>>()
        val allIds = mutableSetOf<String>()
        var count = 0
        fun err(code: String, message: String, block: String = "") { errors += Problem(code, message, block) }

        fun children(b: JsonObject): List<List<JsonObject>> = when (b.str("type")) {
            "if" -> b.list("branches").map { it.list("blocks") } + listOf(b.list("else"))
            "repeat" -> listOf(b.list("blocks"))
            else -> emptyList()
        }
        fun collect(list: List<JsonObject>) {
            for (b in list) {
                b.str("id")?.takeIf { it.isNotEmpty() }?.let { id ->
                    if (id in allIds) err("duplicate_id", "Two blocks are called \"$id\".", id)
                    allIds += id
                }
                children(b).forEach { collect(it) }
            }
        }
        fun operand(op: JsonElement?, scope: List<String>, where: String) {
            val o = op as? JsonObject ?: return err("bad_condition", "A condition is missing a value to compare.", where)
            when {
                "step" in o -> {
                    val ref = o.str("step") ?: ""
                    when {
                        ref !in allIds -> err("unknown_step", "A condition refers to a step that doesn't exist (\"$ref\").", where)
                        ref !in seen -> err("forward_reference", "A condition looks at \"$ref\", which comes later. Conditions can only use earlier steps.", where)
                        seen[ref] != scope.take(seen[ref]!!.size) -> err("out_of_scope", "\"$ref\" is inside a repeat, so it can only be used inside that repeat.", where)
                    }
                }
                "field" in o -> if (o.str("field").isNullOrEmpty()) err("bad_condition", "A condition has an empty item detail.", where)
                "value" !in o -> err("bad_condition", "A condition value must be a step, an item detail or a fixed value.", where)
            }
        }
        fun cond(c: JsonElement?, scope: List<String>, where: String, depth: Int = 0) {
            val o = c as? JsonObject
            if (depth > 20 || o == null) return err("bad_condition", "A condition is incomplete.", where)
            when {
                "all" in o || "any" in o -> {
                    val parts = (o["all"] ?: o["any"]) as? JsonArray
                    if (parts.isNullOrEmpty()) return err("bad_condition", "An and/or group is empty.", where)
                    parts.forEach { cond(it, scope, where, depth + 1) }
                }
                "not" in o -> cond(o["not"], scope, where, depth + 1)
                "op" in o -> {
                    val op = o.str("op")
                    if (op !in OPERATORS) err("bad_operator", "Unknown comparison \"$op\".", where)
                    operand(o["left"], scope, where)
                    if (op != "answered" && op != "empty") operand(o["right"], scope, where)
                    if (op == "between") operand(o["right2"], scope, where)
                }
                (o["value"] as? JsonPrimitive)?.booleanOrNull != null -> {}
                else -> err("bad_condition", "A condition is incomplete.", where)
            }
        }
        fun walk(list: List<JsonObject>, scope: List<String>, depth: Int) {
            if (depth > MAX_DEPTH) return err("too_deep", "Blocks are nested more than $MAX_DEPTH levels deep.")
            for (b in list) {
                count++
                val id = b.str("id") ?: ""
                if (id.isEmpty()) err("missing_id", "A block has no id.")
                when (b.str("type")) {
                    "heading" -> {}
                    "step" -> {
                        val input = b.str("input")
                        val label = b.str("label") ?: id
                        if (input !in INPUTS) err("bad_input", "\"$label\" has an unknown answer type.", id)
                        if ((input == "choice" || input == "multi") &&
                            ((b["options"] as? JsonArray)?.none { text(it).isNotBlank() } != false)) {
                            err("no_options", "\"$label\" is a choice, so it needs options.", id)
                        }
                        if (b.str("label").isNullOrBlank()) err("missing_label", "A step has no text.", id)
                        if (b["show_if"] != null && b["show_if"] !is JsonNull) cond(b["show_if"], scope, id)
                        seen[id] = scope
                    }
                    "if" -> {
                        val branches = b.list("branches")
                        if (branches.isEmpty()) err("bad_block", "An if has no conditions.", id)
                        branches.forEach { br -> cond(br["when"], scope, id); walk(br.list("blocks"), scope, depth + 1) }
                        walk(b.list("else"), scope, depth + 1)
                    }
                    "repeat" -> { operand(b["times"], scope, id); walk(b.list("blocks"), scope + id, depth + 1) }
                    else -> err("bad_block", "Unknown block type \"${b.str("type")}\".", id)
                }
            }
        }
        val list = blocks.mapNotNull { it as? JsonObject }
        if (list.isEmpty()) return listOf(Problem("empty", "A checklist needs at least one step."))
        collect(list)
        walk(list, emptyList(), 1)
        if (count > 500) err("too_big", "A checklist can have at most 500 blocks.")
        return errors.distinctBy { it.code to it.block }
    }

    /** Finds a block anywhere in the template. */
    fun find(blocks: JsonArray, id: String): JsonObject? {
        for (el in blocks) {
            val b = el as? JsonObject ?: continue
            if (b.str("id") == id) return b
            val kids = when (b.str("type")) {
                "if" -> b.list("branches").flatMap { it.list("blocks") } + b.list("else")
                "repeat" -> b.list("blocks")
                else -> emptyList()
            }
            find(JsonArray(kids), id)?.let { return it }
        }
        return null
    }

}
