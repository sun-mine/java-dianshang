"""Crash states injected only into jobs created by this run, using the isolated local database."""

import json
import subprocess
import time
import uuid

from client import ROOT, Client

u = Client()
b = Client("kb2owner")
agent = Client("kb1agent")
results = []


def check(label, ok):
    assert ok, label
    results.append(label)
    print(label, flush=True)
    (ROOT / "verification/recovery.json").write_text(
        json.dumps(results, ensure_ascii=False, indent=2)
    )


def sql(text):
    return subprocess.check_output(
        ["bash", "-c", "source scripts/env.sh; db -N"], input=text, text=True, cwd=ROOT
    ).strip()


def wait(fn):
    for _ in range(90):
        if fn():
            return True
        time.sleep(1)
    return False


tag = uuid.uuid4().hex[:8]
title = "保养验证" + tag


def draft(rev):
    return u(
        "documents",
        dict(
            title=title,
            sku="8800100",
            body=f"星云保养码为第{rev}版",
            scope="SKU",
            visibility="PUBLIC",
            expected=rev - 1,
        ),
    )


doc = draft(1)


def publish(rev):
    u(f"documents/{doc}/publish?version={rev}", {})


def active(rev):
    return sql(f"select live from li_kb_doc where id={doc}") == str(rev)


def hits():
    return [
        h["revision"]
        for h in u("search", dict(sku="8800100", question="星云保养码", mode="bm25"))[
            "hits"
        ]
        if h["doc"] == doc
    ]


def links():
    return [
        r["object_id"]
        for r in u("graph/A1")["links"]
        if r["object_id"].startswith(f"DOC:{doc}:")
    ]


check(
    "跨店历史与发布均拒绝",
    not b(f"documents/{doc}/history")
    and not b.raw(f"documents/{doc}/publish?version=1", {})["success"],
)
check(
    "客服不能提交履约",
    not agent.raw("items/A1/replacements?requestId=" + tag, {})["success"],
)
publish(1)
check(
    "上架与关系路径",
    wait(lambda: active(1)) and hits() == [1] and links() == [f"DOC:{doc}:1"],
)
assert draft(2) == doc
check("新草稿未覆盖有效资料", hits() == [1])
publish(2)
check(
    "切版时替换证据与关系",
    wait(lambda: active(2)) and hits() == [2] and links() == [f"DOC:{doc}:2"],
)
# Model a worker that wrote an old index and stopped before acknowledgement.
j = sql(
    f"select id from li_kb_job where kind='INDEX' and store_id='88001' and title='{doc}_1'"
)
assert j.isdecimal()
sql(
    f"update li_kb_job set state='RUNNING',attempt=1,due=now()-interval 1 second where id={j} and state='DONE'"
)
check(
    "过期租约回收且旧索引重放不能回滚版本",
    wait(lambda: u("jobs/" + j)[0]["state"] == "DONE")
    and u("jobs/" + j)[0]["epoch"] >= 2
    and active(2)
    and hits() == [2],
)
u(f"documents/{doc}/withdraw?version=2", {})
check(
    "撤回即时失效且保留两版原文",
    hits() == [] and links() == [] and len(u(f"documents/{doc}/history")) == 2,
)
check(
    "待复核问题转人工",
    u("assist", dict(item="A1", question="请替我直接退款"))["source"] == "MANUAL",
)
check(
    "已用额度和有效补寄单一致",
    sql("""select count(*) from li_kb_binding b where b.item_sn like 'D%'
and b.used_count<>(select count(*) from li_kb_replacement r where r.store_id=b.store_id and r.item_sn=b.item_sn and r.state<>'CANCELLED')""")
    == "0",
)
