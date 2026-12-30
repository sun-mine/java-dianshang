"""Exercise real Lilishop buyer controllers. No payment gateway invocation."""

import hashlib
import json
import subprocess
import sys
import time
import uuid

import requests
from client import ROOT, Client


def db(sql):
    return subprocess.check_output(
        ["bash", "-c", "source scripts/env.sh; db -N"], input=sql, text=True, cwd=ROOT
    ).strip()


class Buyer:
    def __init__(self):
        self.session = requests.Session()
        auth = self.api(
            "passport/member/userLogin",
            {
                "username": "kbshopper",
                "password": hashlib.md5(
                    (ROOT / ".kb/demo-password").read_bytes()
                ).hexdigest(),
            },
            headers={"uuid": uuid.uuid4().hex},
        )
        self.session.headers.update(accessToken=auth["accessToken"], clientType="PC")

    def api(self, path, form=None, body=None, **kw):
        response = self.session.request(
            "POST" if form is not None or body is not None else "GET",
            "http://127.0.0.1:18888/buyer/" + path,
            data=form,
            json=body,
            timeout=60,
            **kw,
        )
        r = response.json()
        print(path, r.get("code"), r.get("message"), flush=True)
        if not r.get("success"):
            raise RuntimeError(path, r.get("message"))
        return r["result"]

    def order(self, sku, resume_cart=False):
        if not resume_cart:
            self.api("trade/carts", {"skuId": sku, "num": 1, "cartType": "CART"})
        self.api("trade/carts/shippingAddress?shippingAddressId=8800301&way=CART")
        cart = self.api("trade/carts/checked?way=CART")
        assert sku in str(cart)
        trade = self.api(
            "trade/carts/create/trade", body=dict(way="CART", client="PC", remark=[])
        )
        return trade


def prepare(sku):
    assert sku.isdecimal()
    db(f"""update li_goods g join li_goods_sku s on g.id=s.goods_id and g.store_id=s.store_id
    set g.auth_flag='PASS',s.auth_flag='PASS',g.market_enable='UPPER',s.market_enable='UPPER'
    where s.id={sku} and g.store_id='88001' and g.goods_name like '山岚玻璃杯 %';""")


def publish(merchant, sku, quota):
    product = next(
        p for p in merchant("overview?filter=" + sku)["products"] if p["sku"] == sku
    )
    base = product["base"]
    v = merchant(
        "promises/" + sku + "/draft",
        dict(
            expected=product.get("draft") or 0,
            base=base,
            quota=quota,
            evidence="杯盖免费补寄一次" if quota else "杯盖需付费补寄",
        ),
    )
    return merchant(f"promises/{sku}/publish?base={base}&expected={v}", {})


def run(sku, first=None):
    prepare(sku)
    buyer = Buyer()
    merchant = Client()
    rows = []
    for quota in (1, 0):
        if quota == 1 and first:
            trade, rev = first, "V1"
        elif first:
            # Continue only the known V1 -> V2 interruption before the second trade existed.
            assert (
                db(
                    f"select revision from li_kb_head where store_id='88001' and sku_id='{sku}'"
                )
                == "V2"
            )
            assert (
                db(
                    f"select count(*) from li_kb_binding where store_id='88001' and sku_id='{sku}'"
                )
                == "1"
            )
            rev = "V2"
            trade = buyer.order(sku, resume_cart=True)["sn"]
        else:
            rev = publish(merchant, sku, quota)
            trade = buyer.order(sku)["sn"]
        assert trade.startswith("T") and trade[1:].isdecimal()
        order, item, revision, status = (
            db(f"""select o.sn,i.sn,b.revision,o.pay_status from li_order o join li_order_item i on i.order_sn=o.sn
        join li_kb_binding b on b.item_sn=i.sn and b.store_id=o.store_id and b.sku_id=i.sku_id
        where o.member_id='880030' and o.store_id='88001' and i.sku_id='{sku}' and o.trade_sn='{trade}'""").split(
                "\t"
            )
        )
        assert revision == rev and status == "UNPAID"
        rows.append(dict(trade=trade, order=order, item=item, revision=revision))
        # Upstream @PreventDuplicateSubmissions uses a three-second window.
        time.sleep(4)
    for row, decision in zip(rows, ["FREE", "PAID"]):
        check = merchant("items/" + row["item"] + "/lid-replacement")
        assert check["revision"] == row["revision"] and check["decision"] == decision
        row["rule"] = decision
    order = rows[0]["order"]
    buyer.api("order/order/" + order + "/cancel", {"reason": "本地交易验证结束"})
    assert order[1:].isdecimal()
    rows[0]["status"] = db(
        f"select order_status from li_order where sn='{order}' and member_id='880030'"
    )
    assert rows[0]["status"] == "CANCELLED"
    request = "items/" + rows[0]["item"] + "/replacements?requestId=" + uuid.uuid4().hex
    denied = merchant.raw(request, {})
    assert not denied["success"] and "核实支付" in denied["message"]
    assert merchant("items/" + rows[0]["item"] + "/lid-replacement")["remaining"] == 1
    rows[0]["denied"] = denied["message"]
    buyer.api("order/order/" + rows[1]["order"] + "/cancel", {"reason": "本地测试结束"})
    rows[1]["status"] = db(
        f"select order_status from li_order where sn='{rows[1]['order']}' and member_id='880030'"
    )
    assert rows[1]["status"] == "CANCELLED"
    (ROOT / "verification/checkout.json").write_text(
        json.dumps(dict(sku=sku, orders=rows), ensure_ascii=False, indent=2)
    )
    print(rows)


if __name__ == "__main__":
    run(*sys.argv[1:])
