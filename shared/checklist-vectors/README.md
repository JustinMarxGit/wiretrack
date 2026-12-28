# Checklist logic test cases

Both checklist engines (Python in `server/wiretrack/checklist.py`, Kotlin in
`android/.../data/Checklist.kt`) must give exactly these results. Each file holds
cases: a template, the item it's attached to, the answers so far, and what must come out:

- `visible`: the keys of the steps shown, in order. A step inside a repeat gets `@n`
  (1-based) per level, e.g. `voc@2` or `cell@1.3`.
- `complete`: whether every required visible step is answered.
- `errors` (validation cases): the template must be rejected with these error codes.

## The template format

```jsonc
{
  "blocks": [
    {"type": "heading", "id": "h1", "label": "Before you start"},
    {"type": "step", "id": "isolated", "label": "Isolated?", "input": "yes_no", "required": true},
    {"type": "step", "id": "strings", "label": "How many strings?", "input": "number", "min": 1, "max": 8},
    {"type": "repeat", "id": "per_string", "label": "String", "times": {"step": "strings"}, "blocks": [
      {"type": "step", "id": "voc", "label": "Voc", "input": "number", "unit": "V"}
    ]},
    {"type": "if", "id": "batt", "branches": [
      {"when": {"op": "eq", "left": {"field": "phase"}, "right": {"value": "Three"}}, "blocks": [...]},
      {"when": {"any": [...]}, "blocks": [...]}            // else if
    ], "else": [...]},
    {"type": "step", "id": "x", "label": "...", "input": "check", "show_if": {...}}
  ]
}
```

Inputs: `check`, `yes_no`, `number`, `text`, `choice`, `multi`, `photo`, `signature` (who signed and when; the drawing goes on the item), `date`.

Conditions: `{"all": [...]}`, `{"any": [...]}`, `{"not": cond}`, `{"value": true|false}`, or a comparison
`{"op": OP, "left": OPERAND, "right": OPERAND, "right2": OPERAND}` with OP one of
`eq ne lt le gt ge contains answered empty between` (`between` is inclusive, uses `right` and `right2`).

Operands: `{"step": "id"}` (an answer; inside a repeat, the same round's answer),
`{"field": "key"}` (the item's custom field, or `name manufacturer model serial status category`),
`{"value": x}`.

Comparing: numbers compare as numbers when both sides look like numbers, otherwise as
text, case-insensitively. `yes_no` answers are `"yes"`/`"no"`, `check` answers `true`.
`contains` checks a multi answer (list) for a value, or text for a substring.
Anything not answered is "empty": every comparison with it is false except `empty`
(true) and `ne` (true). A repeat's count is clamped to 0..50; not answered means 0.
A checklist stops at 5000 rows (headings, rounds and steps together) and is never complete when it gets there.

Validation: ids are unique; conditions only use steps that come earlier and aren't inside a
repeat the condition is outside of; choice/multi steps have options; nesting is at most 8 deep.
