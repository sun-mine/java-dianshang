"""Raster-only PDF plus real OCR and authenticated binary download."""

import hashlib
import io
import json
import time
import uuid

from checkout import db
from client import ROOT, Client
from PIL import Image, ImageDraw, ImageFont
from reportlab.lib.utils import ImageReader
from reportlab.pdfgen import canvas

owner, editor, agent, b = (
    Client(),
    Client("kb1editor"),
    Client("kb1agent"),
    Client("kb2owner"),
)
tag = uuid.uuid4().hex[:10]
im = Image.new("RGB", (1500, 470), "white")
font = ImageFont.truetype("/System/Library/Fonts/Supplemental/Arial.ttf", 80)
ImageDraw.Draw(im).multiline_text(
    (100, 100),
    "LILISHOP CARE GUIDE\nHAND WASH ONLY\n500 ML",
    font=font,
    fill="black",
    spacing=18,
)
buf = io.BytesIO()
pdf = canvas.Canvas(buf, pagesize=(750, 235))
pdf.drawImage(ImageReader(im), 0, 0, width=750, height=235)
pdf.showPage()
pdf.save()
content = buf.getvalue()
name = "scan-" + tag + ".pdf"
key = editor("imports?sku=8800100", files={"file": (name, content, "application/pdf")})
path = "knowledge/jobs/" + str(key) + "/original"


def get(user):
    return user.session.get(user.base + path, timeout=20)


for client in (owner, editor):
    r = get(client)
    assert (
        r.content == content
        and "no-store" in r.headers["Cache-Control"]
        and r.headers["Content-Disposition"].startswith("attachment")
    )
for client in (agent, b):
    r = get(client)
    assert r.content != content and not r.json()["success"]
for _ in range(120):
    row = owner("jobs/" + str(key))[0]
    if row["state"] in ["FAILED", "DONE"]:
        break
    time.sleep(1)
print(row)
assert row["state"] == "DONE"
text = db(
    f"select r.status,d.live,r.body from li_kb_doc d join li_kb_revision r on d.id=r.doc_id and d.version=r.rev where d.store_id='88001' and d.title='{name}'"
)
print(text)
assert (
    text.startswith("DRAFT\tNULL\t") and "[OCR" in text and "HAND WASH" in text.upper()
)
(ROOT / "verification/archive.json").write_text(
    json.dumps(
        dict(
            job=row,
            bytes=len(content),
            sha256=hashlib.sha256(content).hexdigest(),
            identical=["owner", "editor"],
            denied=["agent", "other store"],
            draft=text,
        ),
        indent=2,
        ensure_ascii=False,
    )
)
