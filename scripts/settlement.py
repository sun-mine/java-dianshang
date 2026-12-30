"""Exercise only the local demonstration order endpoints on 127.0.0.1."""

import json
import uuid
from concurrent.futures import ThreadPoolExecutor

from checkout import db
from client import ROOT, Client

owner, agent, b = Client(), Client("kb1agent"), Client("kb2owner")
create = "sandbox/orders?sku=8800100"
assert not agent.raw(create, {})["success"]
assert not owner.raw("sandbox/orders?sku=8800200", {})["success"]
row = owner(create, {})
item = row["item_sn"]
assert item.startswith("SB") and item[2:].isalnum()
total = int(row["amount_fen"])
assert total == 9800 and row["state"] == "UNPAID"
path = "sandbox/orders/" + item
assert not b.raw(path)["success"]
assert not owner.raw("sandbox/orders/A1")["success"]


def event(kind, money=0, number="", key=None, client=owner):
    return client.raw(
        path + "/events",
        dict(
            kind=kind, tracking=number, amountFen=money, eventId=key or uuid.uuid4().hex
        ),
    )


def rejected(**kwargs):
    response = event(**kwargs)
    assert not response["success"], response
    return response["message"]


errors = [
    rejected(kind="SHIP", number="LOCAL-01"),
    rejected(kind="PAY", money=total - 1),
    rejected(kind="PAY", client=b, money=total),
]
key = uuid.uuid4().hex
with ThreadPoolExecutor(6) as pool:
    responses = list(pool.map(lambda _: event("PAY", total, key=key), range(12)))
assert all(x.get("result") == "PAID" and x["success"] for x in responses), responses[0]
assert len(owner(path)["events"]) == 1
errors.extend(
    [
        rejected(kind="PAY", money=total),
        rejected(kind="REFUND", money=total, key=key),
        rejected(kind="SHIP", number="BAD"),
    ]
)
assert event("SHIP", number="LOCAL-01").get("result") == "SHIPPED"
errors.extend(
    [rejected(kind="DELIVER", number="LOCAL-02"), rejected(kind="REFUND", money=total)]
)
assert event("DELIVER", number="LOCAL-01").get("result") == "DELIVERED"
refundId = uuid.uuid4().hex
assert event("REFUND", total, key=refundId).get("result") == "REFUNDED"
assert event("REFUND", total, key=refundId).get("result") == "REFUNDED"
assert event("PAY", total, key=key).get("result") == "PAID"
errors.append(rejected(kind="REFUND", money=total))
result = owner(path)
assert result["order"]["state"] == "REFUNDED"
assert [x["kind"] for x in result["events"]] == ["PAY", "SHIP", "DELIVER", "REFUND"]
check = owner.raw(f"items/{item}/replacements?requestId=" + uuid.uuid4().hex, {})
assert not check["success"] and "核实支付" in check["message"], check.get("message")
snapshot = db(
    f"""select o.order_status,o.pay_status,round(i.refund_price*100),b.used_count,i.is_refund,o.deliver_status,o.logistics_no,o.payment_time is not null,o.complete_time is not null,o.logistics_time is not null from li_order o join li_order_item i on i.order_sn=o.sn join li_kb_binding b on b.item_sn=i.sn and b.store_id=o.store_id where o.store_id='88001' and i.sn='{item}'"""
)
assert (
    snapshot == "CANCELLED\tCANCEL\t9800\t0\tALL_REFUND\tRECEIVED\tLOCAL-01\t1\t1\t1"
), snapshot
result.update(
    duplicatePayments=len(responses),
    rejected=errors + [check["message"]],
    orderRow=snapshot,
)
(ROOT / "verification/settlement.json").write_text(
    json.dumps(result, ensure_ascii=False, indent=2)
)
print(item, "12 duplicate callbacks, 4 transitions, refund verified")
