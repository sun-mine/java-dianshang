"""Verify seller navigation and assemble a silent walkthrough from real browser frames."""

import subprocess
import tempfile
from pathlib import Path

import imageio_ffmpeg
from playwright.sync_api import sync_playwright

out = Path("verification")
with sync_playwright() as pw, tempfile.TemporaryDirectory() as tmp:
    browser = pw.chromium.launch(channel="chrome", headless=True)
    page = browser.new_page(viewport=dict(width=1360, height=860))
    page.set_default_timeout(15000)
    errors = []
    frames = []
    page.on("pageerror", lambda ex: errors.append(str(ex)))

    def shot():
        page.wait_for_timeout(320)
        path = Path(tmp) / f"{len(frames):02d}.png"
        page.screenshot(path=str(path))
        frames.append(path)

    def click(text):
        page.get_by_text(text, exact=True).first.click()

    def nav(text):
        page.locator("aside button").filter(has_text=text).click()
        page.locator("main h1").first.wait_for()

    def check(text):
        page.get_by_text(text, exact=False).last.wait_for()

    try:
        page.goto("http://127.0.0.1:10002/knowledge.html?order=SO-A")
        page.locator("input[type=password]").fill(Path(".kb/demo-password").read_text())
        click("登录工作台")
        check("SO-A1")
        shot()
        for n, word in [("A1", "可免费补寄"), ("A2", "付费补寄"), ("A4", "转人工")]:
            page.locator("tr").filter(has_text="SO-" + n).get_by_text(
                "核对承诺"
            ).click()
            check(word)
            shot()
            click("关闭")
        page.locator("tr").filter(has_text="SO-A1").get_by_text("咨询").click()
        click("生成回复草稿")
        check("checkReplacement")
        shot()
        page.locator("textarea").fill("可以放进洗碗机吗")
        click("生成回复草稿")
        check("不可放入洗碗机")
        shot()
        click("定位原文")
        page.locator(".drawer mark").wait_for()
        assert "不可放入洗碗机" in page.locator(".drawer mark").inner_text()
        page.screenshot(path=str(out / "citation.png"))
        click("关闭")
        click("查找店内资料")
        check("清洁方式")
        shot()
        nav("商品承诺")
        page.locator("header input").fill("880010")
        click("查询")
        check("折叠咖啡滤架")
        shot()
        nav("知识资料")
        check("新增知识")
        shot()
        click("原文")
        check("关闭")
        shot()
        click("关闭")
        nav("导入任务")
        check("下载失败明细")
        shot()
        nav("待办与审计")
        check("操作日志")
        shot()
        click("退出登录")
        check("登录工作台")
        assert not errors, errors
        for i, name in [(0, "orders"), (5, "assistant")]:
            (out / (name + ".png")).write_bytes(frames[i].read_bytes())
        subprocess.run(
            [
                imageio_ffmpeg.get_ffmpeg_exe(),
                "-loglevel",
                "error",
                "-y",
                "-framerate",
                "1/3",
                "-i",
                tmp + "/%02d.png",
                "-c:v",
                "libx264",
                "-threads",
                "2",
                "-pix_fmt",
                "yuv420p",
                "-r",
                "10",
                "-movflags",
                "+faststart",
                str(out / "demo.mp4"),
            ],
            check=True,
        )
        print("OK", len(frames), "screens")
    except Exception:
        print(errors, page.locator("body").inner_text()[:400])
        raise
    finally:
        browser.close()
