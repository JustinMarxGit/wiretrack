"""Checklist templates with logic: steps, headings, if / else if / else, repeats, and conditions.

The format and the rules are described in shared/checklist-vectors/README.md. The Kotlin engine
in the app does exactly the same; both are tested against shared/checklist-vectors/*.json.
"""

import re

INPUTS = {"check", "yes_no", "number", "text", "choice", "multi", "photo", "signature", "date"}
OPERATORS = {"eq", "ne", "lt", "le", "gt", "ge", "contains", "answered", "empty", "between"}
BUILTINS = {"name", "manufacturer", "model", "serial", "status", "category"}
MAX_DEPTH = 8
MAX_REPEAT = 50
MAX_BLOCKS = 500
MAX_ROWS = 5000  # repeats inside repeats multiply: 50 x 50 x 50 would be 125,000 rows
_NUMBER = re.compile(r"^\s*-?\d+(\.\d+)?\s*$")


# Validation -------------------------------------------------------------------------------------

def validate(template: dict) -> list[dict]:
    """Problems with a template, each {"code", "message", "block"}; empty when it's fine."""
    errors: list[dict] = []
    seen: dict[str, tuple] = {}   # step id -> scope (tuple of repeat ids it's inside)
    all_ids: set[str] = set()
    count = [0]

    def err(code: str, message: str, block: str = "") -> None:
        errors.append({"code": code, "message": message, "block": block})

    def collect(blocks, depth):
        for b in blocks or []:
            if isinstance(b, dict) and b.get("id"):
                if b["id"] in all_ids:
                    err("duplicate_id", f"Two blocks are called \"{b['id']}\".", b["id"])
                all_ids.add(b["id"])
            for sub in _children(b):
                collect(sub, depth + 1)

    def check_operand(op, scope, where):
        if not isinstance(op, dict):
            err("bad_condition", "A condition is missing a value to compare.", where)
            return
        if "step" in op:
            ref = op["step"]
            if ref not in all_ids:
                err("unknown_step", f"A condition refers to a step that doesn't exist (\"{ref}\").", where)
            elif ref not in seen:
                err("forward_reference", f"A condition looks at \"{ref}\", which comes later. "
                    "Conditions can only use earlier steps.", where)
            elif seen[ref] != scope[:len(seen[ref])]:
                err("out_of_scope", f"\"{ref}\" is inside a repeat, so it can only be used inside that repeat.", where)
        elif "field" in op:
            if not isinstance(op["field"], str) or not op["field"]:
                err("bad_condition", "A condition has an empty item detail.", where)
        elif "value" not in op:
            err("bad_condition", "A condition value must be a step, an item detail or a fixed value.", where)

    def check_cond(cond, scope, where, depth=0):
        if depth > 20 or not isinstance(cond, dict):
            err("bad_condition", "A condition is incomplete.", where)
            return
        if "all" in cond or "any" in cond:
            parts = cond.get("all", cond.get("any"))
            if not isinstance(parts, list) or not parts:
                err("bad_condition", "An and/or group is empty.", where)
                return
            for p in parts:
                check_cond(p, scope, where, depth + 1)
        elif "not" in cond:
            check_cond(cond["not"], scope, where, depth + 1)
        elif "op" in cond:
            if cond["op"] not in OPERATORS:
                err("bad_operator", f"Unknown comparison \"{cond['op']}\".", where)
            check_operand(cond.get("left"), scope, where)
            if cond["op"] not in ("answered", "empty"):
                check_operand(cond.get("right"), scope, where)
            if cond["op"] == "between":
                check_operand(cond.get("right2"), scope, where)
        elif "value" in cond and isinstance(cond["value"], bool):
            pass
        else:
            err("bad_condition", "A condition is incomplete.", where)

    def walk(blocks, scope, depth):
        if depth > MAX_DEPTH:
            err("too_deep", f"Blocks are nested more than {MAX_DEPTH} levels deep.")
            return
        for b in blocks or []:
            count[0] += 1
            if not isinstance(b, dict):
                err("bad_block", "A block is broken.")
                continue
            bid, kind = b.get("id") or "", b.get("type")
            if not bid:
                err("missing_id", "A block has no id.")
            if kind == "heading":
                pass
            elif kind == "step":
                if b.get("input") not in INPUTS:
                    err("bad_input", f"\"{b.get('label', bid)}\" has an unknown answer type.", bid)
                if b.get("input") in ("choice", "multi") and not [o for o in b.get("options") or [] if str(o).strip()]:
                    err("no_options", f"\"{b.get('label', bid)}\" is a choice, so it needs options.", bid)
                if not str(b.get("label") or "").strip():
                    err("missing_label", "A step has no text.", bid)
                if b.get("show_if") is not None:
                    check_cond(b["show_if"], scope, bid)
                seen[bid] = scope
            elif kind == "if":
                branches = b.get("branches") or []
                if not branches:
                    err("bad_block", "An if has no conditions.", bid)
                for br in branches:
                    check_cond(br.get("when"), scope, bid)
                    walk(br.get("blocks"), scope, depth + 1)
                walk(b.get("else"), scope, depth + 1)
            elif kind == "repeat":
                times = b.get("times")
                check_operand(times, scope, bid)
                walk(b.get("blocks"), scope + (bid,), depth + 1)
            else:
                err("bad_block", f"Unknown block type \"{kind}\".", bid)

    blocks = template.get("blocks") if isinstance(template, dict) else None
    if not blocks:
        return [{"code": "empty", "message": "A checklist needs at least one step.", "block": ""}]
    collect(blocks, 0)
    walk(blocks, (), 1)
    if count[0] > MAX_BLOCKS:
        err("too_big", f"A checklist can have at most {MAX_BLOCKS} blocks.")
    # One error per code and block is enough
    unique, out = set(), []
    for e in errors:
        key = (e["code"], e["block"])
        if key not in unique:
            unique.add(key)
            out.append(e)
    return out


def _children(b) -> list:
    if not isinstance(b, dict):
        return []
    if b.get("type") == "if":
        return [br.get("blocks") for br in b.get("branches") or []] + [b.get("else")]
    if b.get("type") == "repeat":
        return [b.get("blocks")]
    return []


# Evaluation --------------------------------------------------------------------------------------

def _empty(v) -> bool:
    return v is None or v == "" or v == [] or v is False


def _as_number(v):
    if isinstance(v, bool):
        return None
    if isinstance(v, (int, float)):
        return float(v)
    if isinstance(v, str) and _NUMBER.match(v):
        return float(v)
    return None


def _compare(a, b) -> int | None:
    """-1/0/1, or None when they can't be compared (either is empty)."""
    if _empty(a) or _empty(b):
        return None
    na, nb = _as_number(a), _as_number(b)
    if na is not None and nb is not None:
        return (na > nb) - (na < nb)
    sa, sb = _text(a), _text(b)
    return (sa > sb) - (sa < sb)


def _text(v) -> str:
    if v is True:
        return "true"
    if isinstance(v, float) and v.is_integer():
        v = int(v)
    return str(v).strip().lower()


class _Context:
    def __init__(self, item: dict, answers: dict):
        self.item = item or {}
        self.answers = answers or {}

    def operand(self, op: dict, rounds: tuple):
        if "value" in op:
            return op["value"]
        if "field" in op:
            key = op["field"]
            if key in BUILTINS:
                return self.item.get(key)
            return (self.item.get("fields") or {}).get(key)
        if "step" in op:
            return self.answer(op["step"], rounds)
        return None

    def answer(self, step_id: str, rounds: tuple):
        # Inside a repeat, the same round's answer; a step outside the repeat has a shorter key
        for n in range(len(rounds), -1, -1):
            key = key_for(step_id, rounds[:n])
            if key in self.answers:
                return self.answers[key]
        return None

    def test(self, cond, rounds: tuple) -> bool:
        if not isinstance(cond, dict):
            return False
        if "all" in cond:
            return all(self.test(c, rounds) for c in cond["all"])
        if "any" in cond:
            return any(self.test(c, rounds) for c in cond["any"])
        if "not" in cond:
            return not self.test(cond["not"], rounds)
        if "op" not in cond:
            return cond.get("value") is True
        op = cond["op"]
        left = self.operand(cond.get("left") or {}, rounds)
        if op == "answered":
            return not _empty(left)
        if op == "empty":
            return _empty(left)
        right = self.operand(cond.get("right") or {}, rounds)
        if op == "contains":
            if _empty(left) or _empty(right):
                return False
            if isinstance(left, list):
                return _text(right) in {_text(x) for x in left}
            return _text(right) in _text(left)
        if op == "between":
            right2 = self.operand(cond.get("right2") or {}, rounds)
            lo, hi = _compare(left, right), _compare(left, right2)
            return lo is not None and hi is not None and lo >= 0 and hi <= 0
        c = _compare(left, right)
        if op == "ne":
            return c is None or c != 0
        if c is None:
            return False
        return {"eq": c == 0, "lt": c < 0, "le": c <= 0, "gt": c > 0, "ge": c >= 0}[op]


def key_for(step_id: str, rounds: tuple) -> str:
    return step_id if not rounds else f"{step_id}@{'.'.join(str(r) for r in rounds)}"


def evaluate(template: dict, item: dict, answers: dict) -> dict:
    """What a person sees now: the visible rows in order, and whether it's complete.

    Rows: {"kind": "heading"|"round"|"step", "key", "block", "depth", "label"}.
    """
    ctx = _Context(item, answers)
    rows: list[dict] = []

    def full() -> bool:
        return len(rows) >= MAX_ROWS

    def walk(blocks, rounds: tuple, depth: int):
        for b in blocks or []:
            if full():
                return
            kind = b.get("type")
            if kind == "heading":
                rows.append({"kind": "heading", "key": key_for(b["id"], rounds), "block": b["id"], "depth": depth,
                             "label": b.get("label", "")})
            elif kind == "step":
                if b.get("show_if") is None or ctx.test(b["show_if"], rounds):
                    rows.append({"kind": "step", "key": key_for(b["id"], rounds), "block": b["id"], "depth": depth,
                                 "label": b.get("label", ""), "required": bool(b.get("required"))})
            elif kind == "if":
                for br in b.get("branches") or []:
                    if ctx.test(br.get("when"), rounds):
                        walk(br.get("blocks"), rounds, depth)
                        break
                else:
                    walk(b.get("else"), rounds, depth)
            elif kind == "repeat":
                n = _as_number(ctx.operand(b.get("times") or {}, rounds))
                times = int(max(0, min(MAX_REPEAT, n))) if n is not None else 0
                for r in range(1, times + 1):
                    if full():
                        return
                    rows.append({"kind": "round", "key": key_for(b["id"], rounds + (r,)), "block": b["id"],
                                 "depth": depth, "label": f"{b.get('label', '')} {r}".strip()})
                    walk(b.get("blocks"), rounds + (r,), depth + 1)

    walk(template.get("blocks"), (), 0)
    steps = [r for r in rows if r["kind"] == "step"]
    required = [r for r in steps if r["required"]]
    done = [r for r in required if not _empty(answers.get(r["key"]))]
    answered = [r for r in steps if not _empty(answers.get(r["key"]))]
    return {
        "rows": rows,
        "visible": [r["key"] for r in steps],
        "complete": len(done) == len(required) and not full(),
        "answered": len(answered),
        "total": len(steps),
    }


def find_block(template: dict, block_id: str) -> dict | None:
    def walk(blocks):
        for b in blocks or []:
            if b.get("id") == block_id:
                return b
            for sub in _children(b):
                found = walk(sub)
                if found:
                    return found
        return None
    return walk(template.get("blocks"))


def check_answer(block: dict, value):
    """Cleans an answer for its step, or raises ValueError with a plain-language reason."""
    kind = block.get("input")
    if value is None or value == "" or value == []:
        return None
    if kind == "check":
        return bool(value) or None
    if kind == "yes_no":
        v = str(value).lower()
        if v not in ("yes", "no"):
            raise ValueError("Answer yes or no.")
        return v
    if kind == "number":
        n = _as_number(value)
        if n is None:
            raise ValueError("That isn't a number.")
        if block.get("min") is not None and n < float(block["min"]):
            raise ValueError(f"The lowest allowed is {block['min']}.")
        if block.get("max") is not None and n > float(block["max"]):
            raise ValueError(f"The highest allowed is {block['max']}.")
        return int(n) if n.is_integer() else n
    if kind == "choice":
        options = [str(o) for o in block.get("options") or []]
        if str(value) not in options:
            raise ValueError("Pick one of the options.")
        return str(value)
    if kind == "multi":
        options = [str(o) for o in block.get("options") or []]
        values = [str(v) for v in (value if isinstance(value, list) else [value])]
        if any(v not in options for v in values):
            raise ValueError("Pick from the options.")
        return values
    if kind == "date":
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", str(value)):
            raise ValueError("Use a date like 2026-11-29.")
        return str(value)
    return str(value)[:5000]
