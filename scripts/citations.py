"""Measure correct evidence selection separately from top-5 recall, on answerable held-out items."""

import json
from client import Client, ROOT

user = Client("kb1agent")
out = []
for row in (ROOT / "verification/corpus.tsv").read_text().splitlines():
    title, _, _, _, question = row.split("\t")
    result = user("assist", dict(item="A1", question=question))
    source = result["source"]
    actual = result.get("citation", {}).get("title")
    status = (
        "abstain"
        if source == "MANUAL"
        else "correct"
        if title == actual
        else "incorrect"
    )
    out.append(dict(question=question, expected=title, status=status, **result))
    print(question, title, source, actual, status, flush=True)
    (ROOT / "verification/post-citations.json").write_text(
        json.dumps(out, ensure_ascii=False, indent=2)
    )
