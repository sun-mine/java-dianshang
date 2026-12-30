"""An unanswered question becomes a published FAQ, then is withdrawn. Isolated demonstration SKU."""

import html
import json
import time
import uuid

from client import ROOT, Client

owner = Client()
editor = Client("kb1editor")
agent = Client("kb1agent")
other = Client("kb2owner")
sku = "8800102"
tag = uuid.uuid4().hex[:6]
topic = "琥珀壶把手" + tag
q = f"{topic}怎么保养"
text = f"🫖壶身需要自然晾干。\r\n  {topic}请使用柔软的湿布擦拭，不宜长时间浸泡。"


def ask():
    return agent("assist", dict(sku=sku, question=q))


def feedback():
    return next(r for r in editor("overview")["feedback"] if r["question"] == q)


steps = []


def check(label, ok):
    assert ok, label
    print(label, flush=True)
    steps.append(label)


check("无知识转人工", ask()["source"] == "MANUAL")
ticket = feedback()["id"]
path = f"feedback/{ticket}/resolve"
check("跨店不可关闭待办", not other.raw(path, {})["success"])
doc = editor(
    "documents",
    dict(title=topic, sku=sku, scope="SKU", visibility="PUBLIC", expected=0, body=text),
)
check(
    "待审草稿不可检索",
    not agent("search", dict(sku=sku, mode="bm25", question=q))["hits"],
)
owner(f"documents/{doc}/publish?version=1", {})
try:
    for _ in range(80):
        status = owner(f"documents/{doc}/history")[0]
        if status["status"] == "LIVE":
            break
        time.sleep(1)
    check("审核后完成索引", status["status"] == "LIVE")
    ans = ask()
    check(
        "客服重新提问引用新版本",
        ans["source"] == "RAG"
        and ans["citation"]["doc"] == doc
        and ans["citation"]["revision"] == 1,
    )
    c = ans["citation"]
    # The API normalizes line endings before saving. Use the same immutable revision as the browser.
    saved = status["body"]
    check(
        "上游换行和实体转义后文意一致",
        html.unescape(saved).replace("\r\n", "\n") == text.replace("\r\n", "\n"),
    )
    excerpt = saved.encode("utf-16-le")[2 * c["start"] : 2 * c["end"]].decode(
        "utf-16-le"
    )
    check(
        "定位第二段并核对原文",
        c["chunk"] == 1 and excerpt == c["content"] and c["content"].startswith(topic),
    )
    editor(path, {})
    check("运营可关闭已解决待办", feedback()["resolved"] == 1)
finally:
    if owner(f"documents/{doc}/history")[0]["status"] == "LIVE":
        owner(f"documents/{doc}/withdraw?version=1", {})
check("撤回后不再自动回答", ask()["source"] == "MANUAL")
editor(f"feedback/{feedback()['id']}/resolve", {})
(ROOT / "verification/feedback.json").write_text(
    json.dumps(steps, ensure_ascii=False, indent=2)
)
