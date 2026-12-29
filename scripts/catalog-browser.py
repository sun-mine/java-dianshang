"""Use the original seller GoodsImportDialog, original uploader and backend."""

import json
import time
import uuid

from catalog import workbook
from checkout import db
from client import ROOT
from playwright.sync_api import expect, sync_playwright

tag = uuid.uuid4().hex[:7]
content = workbook(tag)
results = []
with sync_playwright() as pw:
    browser = pw.chromium.launch(channel="chrome", headless=True)
    page = browser.new_page(viewport={"width": 1320, "height": 800})
    page.set_default_timeout(60000)
    page.on("pageerror", lambda e: print("Browser error", e, flush=True))
    page.on(
        "response",
        lambda r: (
            print("HTTP", r.status, r.url[:110], flush=True)
            if r.status >= 400
            else None
        ),
    )
    try:
        page.goto("http://127.0.0.1:10002/knowledge.html")
        page.locator("input[type=password]").fill(
            (ROOT / ".kb/demo-password").read_text()
        )
        page.get_by_text("登录工作台").click()
        page.locator("aside").wait_for()
        for i in range(2):
            page.goto("http://127.0.0.1:10002/catalog.html")
            page.locator("input[type=file]").wait_for(state="attached")
            with page.expect_response("**/store/goods/import/import/v2") as response:
                page.locator("input[type=file]").set_input_files(
                    dict(
                        name="多规格商品.xlsx",
                        mimeType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        buffer=content,
                    )
                )
            obj = response.value.json()
            print(str(obj)[:380], flush=True)
            result = obj["result"]
            assert result["successCount"] == result["failCount"] == 1
            assert result["failList"][0]["rows"] == "5"
            results.append(result)
            expect(page.locator(".import-summary")).to_be_visible()
            if i == 0:
                page.screenshot(path=str(ROOT / "verification/catalog.png"))
    except Exception:
        print(page.locator("body").inner_text()[:260])
        raise
    finally:
        browser.close()
goods = results[0]["successGoodsIds"][0]
assert goods.isdecimal() and results[1]["successGoodsIds"] == [goods]
for _ in range(40):
    stats = db(f"""select count(distinct g.id),count(distinct s.id),count(distinct j.id),sum(j.state='DONE'),count(distinct d.id)
        from li_goods g join li_goods_sku s on s.goods_id=g.id and s.store_id=g.store_id
        left join li_kb_job j on j.sku=s.id and j.store_id=g.store_id and j.actor='system'
        left join li_kb_doc d on d.sku=s.id and d.store_id=g.store_id and d.title=concat('商品资料 ',s.id)
        where g.store_id='88001' and g.goods_name like '%{tag}'""").split()
    if stats == ["1", "2", "2", "2", "2"]:
        break
    time.sleep(1)
assert stats == ["1", "2", "2", "2", "2"], stats
skus = db(
    f"select id from li_goods_sku where goods_id='{goods}' and store_id='88001' order by id"
).split()
(ROOT / "verification/catalog.json").write_text(
    json.dumps(
        dict(uploads=results, skus=skus, tasks=2, drafts=2),
        ensure_ascii=False,
        indent=2,
    )
)
print("Verified", skus)
