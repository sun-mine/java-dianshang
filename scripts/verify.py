"""Two manager-api processes, genuine Lilishop test sessions and the full local MySQL schema."""

import concurrent.futures
import io
import json
import subprocess
import time
import uuid

import openpyxl
from client import ROOT, Client
from reportlab.pdfgen import canvas

stamp = uuid.uuid4().hex[:6]
out = []


def verify(label, ok, **details):
    print(label, ok, details, flush=True)
    assert ok, label
    out.append(dict(test=label, **details))
    (ROOT / "verification/acceptance.json").write_text(
        json.dumps(out, ensure_ascii=False, indent=2)
    )


a = Client()
b = Client("kb2owner")
agent = Client("kb1agent")
editor = Client("kb1editor")
a2 = Client(port=18889)
sku = "8800101"
base = a("overview")
verify(
    "登录身份与双店隔离",
    base["me"]["role"] == "owner"
    and b.raw("items/A1/lid-replacement")["code"] == 404
    and b("overview")["me"]["store"] != "88001",
)
verify(
    "客服不能发布或保存",
    not agent.raw(
        "promises/" + sku + "/draft", dict(expected=0, base=0, quota=1, evidence="x")
    )["success"],
)


def race(n, f):
    with concurrent.futures.ThreadPoolExecutor(max_workers=min(32, n)) as pool:
        return list(pool.map(lambda i: f([a, a2][i % 2], i), range(n)))


def publish(quota):
    p = next(x for x in a("overview")["products"] if str(x["sku"]) == sku)
    version = editor(
        "promises/" + sku + "/draft",
        dict(
            expected=p.get("draft") or 0,
            base=p["base"],
            quota=quota,
            evidence=f"此款免费补寄 {quota} 次",
        ),
    )
    path = f"promises/{sku}/publish?expected={version}&base={p['base']}"
    verify("运营不能发布", not editor.raw(path, {})["success"])
    results = race(2, lambda u, i: u.raw(path, {}))
    verify("并发发布单一赢家", sum(bool(x["success"]) for x in results) == 1)
    return next(x["result"] for x in results if x["success"])


old = publish(1)
line = a("demo-order?sku=" + sku, {})
new = publish(0)
second = a("demo-order?sku=" + sku, {})
verify(
    "新旧订单分别绑定",
    a(f"items/{line}/lid-replacement")["revision"] == old
    and a(f"items/{second}/lid-replacement")["decision"] == "PAID",
)


def request(key):
    return f"items/{line}/replacements?requestId={key}"


def fixture_sql(sql):
    return subprocess.check_output(
        ["bash", "-c", "source scripts/env.sh; db -N"], input=sql, cwd=ROOT, text=True
    ).strip()


# Change only the newly created test order and revert each change before the race.
assert len(line) == 9 and line.startswith("D") and line[1:].isalnum()
row = f"sn='SO-{line}' and create_by='kb-demo' and store_id='88001'"
for label, column, temporary, original in [
    ("未付款禁止申请", "pay_status", "UNPAID", "PAID"),
    ("取消订单禁止申请", "order_status", "CANCELLED", "COMPLETED"),
]:
    try:
        fixture_sql(f"update li_order set {column}='{temporary}' where {row}")
        reply = a.raw(request(stamp + "denied"), {})
        verify(label, not reply["success"] and "核实支付" in reply["message"])
    finally:
        fixture_sql(f"update li_order set {column}='{original}' where {row}")
item_row = f"sn='{line}' and order_sn='SO-{line}'"
before = fixture_sql(
    f"select ifnull(refund_price,'NULL') from li_order_item where {item_row}"
)
try:
    fixture_sql(f"update li_order_item set refund_price=98 where {item_row}")
    reply = a.raw(request(stamp + "refund"), {})
    verify("退款订单禁止申请", not reply["success"] and "核实支付" in reply["message"])
finally:
    fixture_sql(f"update li_order_item set refund_price={before} where {item_row}")
verify("拒绝不占额度", a(f"items/{line}/lid-replacement")["remaining"] == 1)

r = race(100, lambda u, i: u.raw(request(stamp + str(i)), {}))
winners = [x["result"] for x in r if x["success"]]
verify(
    "双实例不同请求争抢",
    len(winners) == 1 and all(x["success"] or "额度" in x["message"] for x in r),
    requests=100,
    winners=len(winners),
)
id = winners[0]["id"]
a(f"replacements/{id}/CANCELLED", {})
a(f"replacements/{id}/CANCELLED", {})
verify("重复取消只退一次", a(f"items/{line}/lid-replacement")["remaining"] == 1)
r = race(100, lambda u, i: u.raw(request(stamp + "a"), {}))
verify(
    "双实例同号重放",
    all(x["success"] for x in r) and len({x["result"]["id"] for x in r}) == 1,
    requests=100,
)
conflict = a.raw(f"items/{second}/replacements?requestId={stamp}a", {})
verify(
    "同号换订单行拒绝复用",
    not conflict["success"] and "其他订单" in conflict["message"],
)
key = r[0]["result"]["id"]
r = race(2, lambda u, i: u.raw(f"replacements/{key}/" + ["SENT", "CANCELLED"][i], {}))
verify("发货取消竞态", sum(x["success"] for x in r) == 1)
verify("跨店补寄不可见", not b.raw(request("xx"), {})["success"])
verify(
    "客服历史承诺",
    agent("assist", dict(item="A1", question="能免费补寄杯盖吗"))["source"] == "ORDER",
)
verify(
    "无规则转人工",
    agent("assist", dict(item="A4", question="能免费补寄杯盖吗"))["source"] == "MANUAL",
)


def upload(name, buf):
    return editor("imports?sku=8800100", files={"file": (name, buf)})


def await_job(jid):
    for i in range(90):
        row = editor("jobs/" + str(jid))[0]
        if row["state"] in ["DONE", "FAILED"]:
            return row
        time.sleep(1)
    raise TimeoutError(jid)


buf = io.BytesIO()
pdf = canvas.Canvas(buf)
pdf.drawString(100, 700, "Care guide " + stamp)
pdf.save()
content = buf.getvalue()
j = upload("手册" + stamp + ".pdf", content)
verify(
    "相同文件复用任务", j == upload("同文.pdf", content) and b("jobs/" + str(j)) == []
)
verify("PDF文本解析", await_job(j)["state"] == "DONE")
book = openpyxl.Workbook()
book.active.append(["问题", "答案"])
book.active.append(["洗护" + stamp, "手洗 " + stamp])
book.active.append(["空行" + stamp, None])
buf = io.BytesIO()
book.save(buf)
x = upload("FAQ.xlsx", buf.getvalue())
verify("表格分片", await_job(x)["state"] == "DONE")
for i in range(30):
    jobs = editor("overview")["jobs"]
    good = any(t["title"] == "洗护" + stamp and t["state"] == "DONE" for t in jobs)
    failed = next(
        (t for t in jobs if t["title"] == "空行" + stamp and t["state"] == "FAILED"),
        None,
    )
    if good and failed:
        break
    time.sleep(1)
verify("错误行不阻塞成功行", bool(good and failed))
editor("jobs/" + str(failed["id"]) + "/retry", {})
verify("单个失败任务重试", await_job(failed["id"])["epoch"] == 2)
