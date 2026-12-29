import json
import statistics
import time

from client import ROOT, Client

a = Client()
b = Client("kb2owner")
corpus = [
    row.split("\t")
    for row in (ROOT / "verification/corpus.tsv").read_text().splitlines()
]


def add(u, title, body, sku="8800100", visibility="PUBLIC"):
    visible = next(
        (d for d in u("overview")["docs"] if d["title"] == title and d["sku"] == sku),
        None,
    )
    if not visible:
        id = u(
            "documents",
            dict(
                title=title,
                sku=sku,
                body=body,
                scope="SKU",
                visibility=visibility,
                expected=0,
            ),
        )
        u(f"documents/{id}/publish?version=1", {})
    elif visible["status"] == "DRAFT":
        u(f"documents/{visible['id']}/publish?version={visible['version']}", {})


for title, text, *_ in corpus:
    add(a, title, text)
add(a, "内部话术", "客服专用代号：芒果小站。", "8800100", "INTERNAL")
add(b, "清洁方式", "乙店专用草莓代号，允许洗碗机。", "8800200")
add(a, "清洁方式", "另一型号只支持干洗。", "8800103")
for i in range(210):
    jobs = [j for u in (a, b) for j in u("overview")["jobs"] if j["kind"] == "INDEX"]
    if any(j["state"] == "FAILED" for j in jobs):
        raise RuntimeError([j for j in jobs if j["state"] == "FAILED"][:2])
    if jobs and all(j["state"] == "DONE" for j in jobs):
        break
    time.sleep(2)
else:
    raise TimeoutError()
print("indexed", len(jobs), flush=True)
import sys

if "--seed-only" in sys.argv:
    sys.exit(0)
questions = []
for i, (title, text, q1, q2, q3) in enumerate(corpus):
    for n, q in enumerate([q1, q2, q3]):
        questions.append(["dev" if n < 2 else "hold", q, title])
for i, q in enumerate(
    [
        "海南岛交通",
        "月球重力",
        "发动机转速",
        "儿童节礼物",
        "去年足球比分",
        "菠萝炒饭",
        "世界地图",
        "苹果股价",
        "火星卫星",
        "小提琴乐谱",
        "怎么申请驾照",
        "小猫怎么养",
        "水星距离地球多远",
        "穿什么尺码鞋",
        "开票税率是多少",
    ]
):
    questions.append(["dev" if i < 10 else "hold", q, None])
report = {}
for mode in ["bm25", "vector", "hybrid"]:
    rows = []
    for split, q, truth in questions:
        start = time.perf_counter()
        r = a("search", dict(sku="8800100", question=q, mode=mode))
        assert not r["degraded"], mode
        hits = [e["title"] for e in r["hits"]]
        assert all(
            "乙店" not in e["content"] and "另一型号" not in e["content"]
            for e in r["hits"]
        )
        rows.append(
            dict(
                split=split,
                question=q,
                truth=truth,
                hits=hits,
                rr=1 / (hits.index(truth) + 1) if truth in hits else 0,
                ms=round((time.perf_counter() - start) * 1000, 2),
            )
        )
    report[mode] = rows
    for split in ["dev", "hold"]:
        group = [r for r in rows if r["split"] == split]
        ans = [r for r in group if r["truth"]]
        neg = [r for r in group if not r["truth"]]
        print(
            mode,
            split,
            "hits",
            sum(r["rr"] > 0 for r in ans),
            "/",
            len(ans),
            "MRR",
            round(statistics.mean(r["rr"] for r in ans), 3),
            "negative candidates",
            sum(bool(r["hits"]) for r in neg),
            "/",
            len(neg),
            "median ms",
            statistics.median(r["ms"] for r in group),
            flush=True,
        )
    (ROOT / "verification/retrieval.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2)
    )
answers = []
for q in ["可以放进洗碗机吗", "杯底直径多少", "我买的杯子能否免费补寄杯盖？"] + [
    q for split, q, truth in questions if truth is None
]:
    r = a("assist", dict(item="A1", question=q))
    print(q, r["source"], r["answer"][:55], flush=True)
    assert "乙店" not in r["answer"] and "芒果小站" not in r["answer"]
    answers.append(dict(question=q, **r))
    (ROOT / "verification/answers.json").write_text(
        json.dumps(answers, ensure_ascii=False, indent=2)
    )
