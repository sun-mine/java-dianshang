"""Permission, pagination, scoping and in-flight revocation regressions. Only uses isolated demo accounts."""

import json
import time
import uuid

from checkout import db
from client import ROOT, Client

u = Client()
editor = Client("kb1editor")
agent = Client("kb1agent")
other = Client("kb2owner")
tag = uuid.uuid4().hex[:8]
done = []


def check(label, condition):
    assert condition, label
    print(label, flush=True)
    done.append(label)


def grant(client, member, expected, role):
    return client.raw(
        "operations/role", dict(member=member, expected=expected, role=role)
    )


ops = u("operations")
check(
    "运营及客服不可读取权限配置",
    not editor.raw("operations")["success"] and not agent.raw("operations")["success"],
)
check(
    "拒绝越店、本人和店长提权",
    not grant(other, "880011", "editor", "none")["success"]
    and not grant(u, "880010", "owner", "none")["success"]
    and not grant(u, "880011", "editor", "owner")["success"],
)
member = next(s for s in ops["staff"] if s["name"] == "kb1editor")["member"]
settings = ops["settings"]
before = settings.copy()
check(
    "配置范围校验",
    not u.raw("operations/settings", {**settings, "attempts": 0})["success"],
)
try:
    u("operations/settings", {**settings, "attempts": 4, "upload": 11})
    check("配置乐观锁", not u.raw("operations/settings", settings)["success"])
    check("配置按店隔离", other("operations")["settings"]["attempts"] == 3)
    task = editor(
        "imports?sku=8800100",
        files={"file": ("文件" + tag + ".txt", ("说明" + tag).encode())},
    )
    check(
        "新任务取得本店重试配置",
        db(f"select max_attempts from li_kb_job where id={int(task)}") == "4",
    )
    for _ in range(45):
        if editor("jobs/" + str(task))[0]["state"] == "DONE":
            break
        time.sleep(1)
    check("运营可写入", editor("jobs/" + str(task))[0]["state"] == "DONE")
    # Artificial in-flight record with an unexpired lease, never dispatched to Redis.
    key = db(f"""insert into li_kb_job(store_id,digest,title,payload,sku,kind,actor,state,attempt,epoch,due)
    values('88001',sha2('ops-{tag}',256),'撤权验证{tag}','草稿','8800100','TEXT','880011','RUNNING',1,7,now()+interval 5 minute);
    select last_insert_id();""")
    assert key.isdecimal()
    r = grant(u, member, "editor", "none")
    check(
        "管理员撤权使在途任务失效",
        r["success"]
        and r["result"] >= 1
        and u("jobs/" + key)[0]["epoch"] == 8
        and u("jobs/" + key)[0]["state"] == "FAILED",
    )
    check("旧会话立即不可查询", not editor.raw("overview")["success"])
    check(
        "过期角色版本不能覆盖授权", not grant(u, member, "editor", "agent")["success"]
    )
    check(
        "降为客服只能读取",
        grant(u, member, "none", "agent")["success"]
        and editor("overview")["me"]["role"] == "agent"
        and not editor.raw("jobs/" + key + "/retry", {})["success"],
    )
    check(
        "重新授权不自动恢复旧任务",
        grant(u, member, "agent", "editor")["success"]
        and editor("jobs/" + key)[0]["state"] == "FAILED",
    )
    u("jobs/" + key + "/retry", {})
    for _ in range(45):
        if u("jobs/" + key)[0]["state"] == "DONE":
            break
        time.sleep(1)
    check("店长接管后显式重试", u("jobs/" + key)[0]["state"] == "DONE")
finally:
    current = u("operations")
    role = next(s["role"] for s in current["staff"] if s["member"] == member)
    if role != "editor":
        grant(u, member, role, "editor")
    u("operations/settings", {**before, "version": current["settings"]["version"]})
for area in ["orders", "applications", "docs", "products", "feedback", "events"]:
    page = u("history/" + area)
    if page.get("next"):
        ids = set(r["id"] for r in page["rows"])
        page2 = u("history/" + area + "?before=" + page["next"])
        assert not ids.intersection(r["id"] for r in page2["rows"])
    check("历史查询与游标 " + area, len(page["rows"]) <= 20)
check(
    "审计按店铺与人员筛选",
    bool(u("history/events?q=变更工作台权限")["rows"])
    and not other("history/events?q=880010")["rows"],
)
check("其他店铺 SKU 拒绝访问", not other.raw("target/8800100")["success"])
for scope in ["PRODUCT", "CATEGORY"]:
    sku = json.loads((ROOT / "verification/catalog.json").read_text())["skus"][0]
    target = u("target/" + sku)
    assert target[scope.lower()]
    payload = dict(
        title="范围" + scope + tag,
        body="测试说明",
        scope=scope,
        visibility="PUBLIC",
        sku=sku,
        expected=0,
    )
    doc = editor("documents", payload)
    otherSku = "8800101"
    check(
        "禁止改写其他范围 " + scope,
        not editor.raw(
            "documents", {**payload, "docId": doc, "sku": otherSku, "expected": 1}
        )["success"],
    )
(ROOT / "verification/operations.json").write_text(
    json.dumps(done, ensure_ascii=False, indent=2)
)
