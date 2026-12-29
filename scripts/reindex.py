from client import Client

for shop in ("kb1owner", "kb2owner"):
    u = Client(shop)
    for j in u("overview")["jobs"]:
        if j["kind"] == "INDEX" and j["state"] == "FAILED":
            u("jobs/%s/retry" % j["id"], {})
