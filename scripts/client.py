import hashlib
import uuid
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parent.parent


class Client:
    def __init__(self, user="kb1owner", port=18887):
        self.base = f"http://127.0.0.1:{port}/store/"
        self.session = requests.Session()
        r = self.session.post(
            self.base + "passport/login/userLogin",
            headers={"uuid": uuid.uuid4().hex},
            data={
                "username": user,
                "password": hashlib.md5(
                    (ROOT / ".kb/demo-password").read_bytes()
                ).hexdigest(),
            },
            timeout=20,
        ).json()
        if not r.get("success"):
            raise RuntimeError(r.get("message"))
        self.session.headers["accessToken"] = r["result"]["accessToken"]

    def raw(self, path, data=None, **kw):
        return self.session.request(
            "POST" if data is not None or "files" in kw else "GET",
            self.base + "knowledge/" + path,
            json=data,
            timeout=100,
            **kw,
        ).json()

    def __call__(self, path, data=None, **kw):
        r = self.raw(path, data, **kw)
        if not r.get("success"):
            raise RuntimeError(path, r.get("message"))
        return r.get("result")


if __name__ == "__main__":
    for u in ["kb1owner", "kb1agent", "kb2editor"]:
        print(u, Client(u).raw("items/A1/lid-replacement"))
