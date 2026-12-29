"""Reproducible seller fixture using the platform's existing import-v2 column order."""

import io
import uuid

import openpyxl
from client import ROOT, Client


def workbook(tag):
    w = openpyxl.Workbook()
    s = w.active
    s.append(["本地验收，多规格商品"])
    s.append(
        "商品序号 商品名称 平台分类 店铺分类 品牌 运费模板 计量单位 商品图片 规格1名称 规格1值 规格2名称 规格2值 规格3名称 规格3值 SKU编码 销售价 成本价 库存 重量 预警库存".split()
    )
    row = [
        1,
        "山岚玻璃杯 " + tag,
        "1348576427268399299-玻璃杯",
        "",
        "",
        "8800301-山岚包邮",
        "只",
        "http://127.0.0.1:10002/cup.svg",
        "容量",
        "300ml",
        "",
        "",
        "",
        "",
        "SL-" + tag + "-S",
        69,
        22,
        400,
        0.4,
        10,
    ]
    s.append(row)
    s.append(
        [None]
        + [""] * 8
        + ["500ml", "", "", "", "", "SL-" + tag + "-L", 89, 25, 400, 0.45, 10]
    )
    row[0] = 2
    row[1] = "不应落库 " + tag
    row[14] = "SL-" + tag + "-BAD"
    row[15] = -1
    s.append(row)
    b = io.BytesIO()
    w.save(b)
    return b.getvalue()


def upload(client, data):
    res = client.session.post(
        client.base + "goods/import/import/v2",
        files={"files": ("商品.xlsx", data)},
        timeout=60,
    )
    return res.json()


if __name__ == "__main__":
    tag = uuid.uuid4().hex[:6]
    content = workbook(tag)
    (ROOT / ".kb/catalog.xlsx").write_bytes(content)
    print(tag, str(upload(Client(), content))[:500])
