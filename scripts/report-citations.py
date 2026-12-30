"""Compare fixed datasets without conflating retrieval, evidence selection and order decisions."""

from pathlib import Path
import json
import hashlib
from collections import Counter

v = Path(__file__).resolve().parents[1] / "verification"


def load(stem):
    return json.loads((v / (stem + ".json")).read_text())


def rate(rows, field):
    total = Counter()
    for r in rows:
        answer = r[field]
        expected = r["expected"]
        if answer == expected:
            total["abstain" if expected == "MANUAL" else "correct"] += 1
        elif answer == "MANUAL":
            total["miss"] += 1
        else:
            total["wrong"] += 1
    assert sum(total.values()) == len(rows)
    return total


def dataset(name, stem):
    path = v / (name + ".tsv")
    assert (
        hashlib.sha256(path.read_bytes()).hexdigest()
        == (v / (name + ".sha256")).read_text().split()[0]
    )
    records = load(stem)
    assert [line.split("\t") for line in path.read_text().splitlines()] == [
        [r[f] for f in ("user", "item", "question", "expected")] for r in records
    ]
    assert all(
        r["predicted"] == r["expected"]
        for r in records
        if r["expected"].startswith("ORDER:") or r["expected"] == "DENIED"
    )
    return records


def old(name):
    data = load(name)
    assert len(data) == 15
    status = Counter(r["status"] for r in data)
    return f"正确引用 {status['correct']}，转人工 {status['abstain']}，错引 {status['incorrect']}"


text = [
    f"""# 客服助手评测

## 检索与引用分开看

[早期可答题集](corpus.tsv) 共 15 道，混合检索 Recall@5 为 15/15。[初始助手](citations.json) {old("citations")}。[现有版本复测](post-citations.json) {old("post-citations")}。能召回不代表能可靠作答。

| 题组 | 方法 | 可答题 | 无答案题 | 正确引用 | 错引 | 漏答 | 正确转人工 |
|---|---|---:|---:|---:|---:|---:|---:|"""
]
notes = []
for name, stem, label in [
    ("independent", "baseline", "首批 30 题"),
    ("independent", "evaluated", "首批复测"),
    ("blind", "blind", "第二批 28 题"),
    ("blind", "blind-retest", "第二批复测"),
    ("holdout", "holdout-comparison", "第三批 25 题"),
    ("holdout", "holdout-retest", "第三批复测"),
]:
    records = dataset(name, stem)
    select = [r for r in records if "first" in r]
    answerable = sum(r["expected"] != "MANUAL" for r in select)
    for field, method in [
        ("first", "固定取首条"),
        ("model", "模型独立选证"),
        ("predicted", "Java 助手"),
    ]:
        if field not in select[0] or (field == "first" and "model" not in select[0]):
            continue
        counts = rate(select, field)
        text.append(
            f"| {label} | {method} | {answerable} | {len(select) - answerable} | {counts['correct']} | {counts['wrong']} | {counts['miss']} | {counts['abstain']} |"
        )
    correct = sum(r["correct"] for r in records)
    others = [r for r in records if "first" not in r]
    notes.append(
        f"- [{label}]({name}.tsv) 的[逐题结果]({stem}.json)为 {correct}/{len(records)}。表外的订单、越权或复合售后路由共 {len(others)} 题，通过 {sum(r['correct'] for r in others)} 题。"
    )
    for row in records:
        if not row["correct"]:
            notes.append(
                f"  - “{row['question']}”预期 {row['expected']}，得到 {row['predicted']}。"
            )
text += [
    "",
    "## 全链路结果",
    "",
    *notes,
    """
## 评测口径

1. 这些题由项目作者根据本地杯具资料编写，先固定 TSV 和 SHA-256 再执行。三批首次结果均有保留，发现的问题已用于后续调整，复测属于回归。数据都来自同一小型领域，不能外推至所有电商品类。
2. 取首条是最简单的排序规则。模型对照通过本机 qwen2.5:3b 对搜索返回的前五条中可公开的候选做独立选择，温度设为 0，允许返回 0。Java 助手走实际 API，先检查身份与订单归属，对责任费用等问题转人工，资料问题按主题和原文匹配，必要时再调用模型，最终检查引用是否仍然有效。两次独立搜索可能有候选顺序差异。
3. 按目标标题判定正确引用，加入同一问题在两家店得到不同原文的断言。对无答案题给出任何文档都算错引，可答题转人工算漏答。MANUAL 表示转人工。表外检查历史订单的版本与判定、失去依据的订单、跨店访问拒绝等。脚本不能替代人工审核整句语义。
4. 首批发现关键词“洗碗机”不能直接支持品牌保修问题，增加多属性匹配和歧义拒答。第二批发现“维修费谁负责”会被清洁说明误导，增加售后责任分流。第三批发现购买意图缺少证据约束，且通用的型号修饰会误触发型号检索，已分开处理。原始结果与复测分开保存。

## 复测

先启动工作台，确保本机 Ollama 和 ES 可用。运行时会生成转人工待办。脚本在遇到店铺限流时等待下一个窗口。

```bash
export PYTHONPATH="$PWD/.kb/python:${PYTHONPATH:-}"
python3 scripts/citations.py
python3 scripts/independent.py
python3 scripts/independent.py --blind
python3 scripts/independent.py --holdout
python3 scripts/report-citations.py
```

原始三批结果分别保存在 baseline.json、blind.json 和 holdout-comparison.json。对已调整的助手重跑无法还原初版。加 --baseline 后会另存同一批新对照结果。""",
]
(v / "引用评测.md").write_text("\n".join(text) + "\n")
