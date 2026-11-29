"""The shared checklist test cases; the Kotlin engine runs the same files."""
import json
from pathlib import Path

import pytest

from wiretrack import checklist

VECTORS = Path(__file__).resolve().parents[2] / "shared" / "checklist-vectors"
CASES = [(f.stem, case) for f in sorted(VECTORS.glob("*.json")) for case in json.loads(f.read_text())]


@pytest.mark.parametrize("case", [c for _, c in CASES], ids=[f"{f}:{c['name']}" for f, c in CASES])
def test_vector(case):
    if "errors" in case:
        codes = sorted({e["code"] for e in checklist.validate(case["template"])})
        assert codes == sorted(case["errors"])
        return
    assert checklist.validate(case["template"]) == []
    result = checklist.evaluate(case["template"], case["item"], case["answers"])
    assert result["visible"] == case["visible"]
    assert result["complete"] == case["complete"]


def test_answers_are_checked():
    step = {"input": "number", "min": 0, "max": 300}
    assert checklist.check_answer(step, "25") == 25
    with pytest.raises(ValueError):
        checklist.check_answer(step, 301)
    with pytest.raises(ValueError):
        checklist.check_answer({"input": "choice", "options": ["a"]}, "b")
    assert checklist.check_answer({"input": "multi", "options": ["a", "b"]}, ["b"]) == ["b"]
    assert checklist.check_answer({"input": "yes_no"}, "YES") == "yes"
