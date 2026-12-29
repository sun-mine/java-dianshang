"""Exercise pagination beyond 100 errors on the isolated merchant demo, removing only the generated test batch."""

import io
import json
import subprocess
import time
import uuid

import openpyxl
from client import ROOT, Client
from playwright.sync_api import expect, sync_playwright

owner = Client()
other = Client("kb2owner")
editor = Client("kb1editor")
tag = uuid.uuid4().hex[:8]
filename = "分行验证" + tag + ".xlsx"
book = openpyxl.Workbook()
book.active.append(["问题", "答案"])
for _ in range(103):
    book.active.append(["不能用于导出" + tag, None])
buf = io.BytesIO()
book.save(buf)


def submit():
    return int(
        editor("imports?sku=8800100", files={"file": (filename, buf.getvalue())})
    )


batch = submit()
path = f"jobs?batch={batch}"
checks = []


def verify(name, condition):
    assert condition, name
    print(name, flush=True)
    checks.append(name)


verify("重复上传复用批次", batch == submit())
verify("其他店铺不能读批次", not other.raw(path)["success"])
verify("超出分页上限拒绝", not owner.raw(path + "&size=101")["success"])
for _ in range(100):
    info = owner(path)
    if info["summary"]["failed"] == 103:
        break
    time.sleep(1)
verify(
    "相同标题的 103 个空答案分行计数",
    info["summary"] == dict(total=103, failed=103, completed=0, pending=0),
)
try:
    rows = []
    cursor = 0
    for _ in range(6):
        page = owner(path + f"&before={cursor}&failed=true")
        rows.extend(page["rows"])
        cursor = page.get("next")
        if not cursor:
            break
    verify(
        "跨六页无遗漏或重复",
        not cursor
        and len(rows) == 103
        and {x["sheet_row"] for x in rows} == set(range(2, 105)),
    )
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel="chrome", headless=True)
        page = browser.new_page(viewport=dict(width=1360, height=860))
        page.set_default_timeout(12000)
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.goto("http://127.0.0.1:10002/knowledge.html?order=SO-A")
        page.locator("input[type=password]").fill(
            (ROOT / ".kb/demo-password").read_text()
        )
        page.get_by_text("登录工作台").click()
        page.locator("aside button").filter(has_text="导入任务").click()
        page.locator(".row").filter(has_text=f"#{rows[0]['id']}　").get_by_text(
            "查看批次"
        ).click()
        page.get_by_text("仅失败 103").click()
        page.get_by_text("下一页").click()
        expect(page.get_by_text("第 2 页")).to_be_visible()
        page.get_by_text("上一页").click()
        expect(page.get_by_text("第 1 页")).to_be_visible()
        with page.expect_download() as download:
            page.get_by_text("下载失败明细").click()
        exported = json.loads(download.value.path().read_text())
        verify(
            "浏览器导出 103 行且不含题目、答案或人员信息",
            len(exported) == 103
            and {x["id"] for x in exported} == {x["id"] for x in rows}
            and all(
                set(x) <= set(("id", "batch_id", "sheet_row", "kind", "error"))
                for x in exported
            ),
        )
        verify("页面操作无脚本异常", not errors)
        browser.close()
finally:
    # Check the original filename and tenant before removing this temporary all-invalid test batch.
    sql = f"""start transaction;
    delete j from li_kb_job j join li_kb_job p on j.batch_id=p.id and p.store_id=j.store_id
    where p.id={batch} and p.title='{filename}' and p.store_id='88001' and j.state='FAILED';
    delete from li_kb_job where id={batch} and store_id='88001' and title='{filename}' and state='DONE';
    commit;"""
    subprocess.run(
        ["bash", "-c", "source scripts/env.sh; db"],
        input=sql,
        text=True,
        check=True,
        cwd=ROOT,
    )
(ROOT / "verification/batches.json").write_text(
    json.dumps(checks, ensure_ascii=False, indent=2)
)
