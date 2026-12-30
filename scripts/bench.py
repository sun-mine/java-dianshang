"""Two real Java servers. Only deletes this benchmark's cache keys."""

import asyncio
import json
import math
import os
import random
import subprocess
import sys
import time

import aiohttp
import requests
from client import ROOT, Client

isolated = os.getenv("KB_SOAK") == "1"
port = 18901 if isolated else 18887


def local(cmd):
    if isolated:
        cmd = (
            'export LILI_REDIS_PORT=26384; db(){ MYSQL_PWD="$LILI_DB_PASSWORD" mysql --no-defaults -h127.0.0.1 -P23379 -uworkbench lilishop "$@"; }; '
            + cmd
        )

    mode = {"KB_DATA_MODE": "legacy"} if isolated else {}
    return subprocess.check_output(
        ["bash", "-c", "source scripts/env.sh; " + cmd],
        cwd=ROOT,
        text=True,
        env={**os.environ, **mode},
    )


if (
    local(
        "db -N -e \"select count(*) from li_order where create_by='kb-bench'\""
    ).strip()
    == "0"
):
    local("db < scripts/bench.sql > verification/explain.tsv")


def stats(token):
    result = {}
    for instance in [port, port + 2]:
        r = requests.get(
            f"http://127.0.0.1:{instance}/store/knowledge/bench/metrics",
            headers={"accessToken": token},
            timeout=10,
        ).json()
        if not r["success"]:
            raise RuntimeError(r["message"])
        for k, v in r["result"].items():
            result[k] = result.get(k, 0) + int(v)
    lines = local(
        """cache info stats; db -N -e "SHOW GLOBAL STATUS WHERE Variable_name IN ('Com_select','Innodb_row_lock_waits','Innodb_row_lock_time','Slow_queries'); SELECT 'compensations',count(*) FROM li_kb_audit WHERE action='CANCELLED';";cache --json xinfo groups lili:mq:stream:kbJobs"""
    ).splitlines()
    for line in lines:
        if line.startswith("keyspace_"):
            k, v = line.split(":")
            result[k] = int(v)
        if "\t" in line:
            k, v = line.split("\t")
            result[k] = int(v)
    groups = json.loads(lines[-1])
    result["pendingAtEnd"] = sum(x["pending"] for x in groups)
    result["lagAtEnd"] = sum(x.get("lag") or 0 for x in groups)
    return result


def clear():
    local(
        """cache eval 'local keys=redis.call("keys",ARGV[1]);for _,key in ipairs(keys) do redis.call("unlink",key) end;return #keys' 0 'lili:kb:lid:v1:*"88001","99000*'"""
    )


full = "--full" in sys.argv


async def group(session, mode, c, hot, duration=0, count=400, seed=0):
    vals = []
    bad = []
    randomizer = random.Random(seed)
    idx = 0
    start = time.perf_counter()

    async def client():
        nonlocal idx
        while time.perf_counter() - start < duration if duration else idx < count:
            i = idx
            idx += 1
            n = 0 if hot and randomizer.random() < 0.8 else randomizer.randrange(5000)
            url = f"http://127.0.0.1:{port + 2 * (i % 2)}/store/knowledge/bench/{mode}/KBTEST{n:04}"
            t = time.perf_counter()
            try:
                async with session.get(url) as r:
                    obj = await r.json()
                    if not obj.get("success") or obj["result"] != 1:
                        bad.append(obj.get("message", "wrong result"))
            except Exception as e:
                bad.append(type(e).__name__)
            vals.append((time.perf_counter() - t) * 1000)

    await asyncio.gather(*(client() for _ in range(c)))
    elapsed = time.perf_counter() - start
    vals.sort()
    return dict(
        mode=mode,
        threads=c,
        distribution="hot80" if hot else "uniform",
        n=idx,
        seconds=round(elapsed, 3),
        qps=round(idx / elapsed, 1),
        failures=len(bad),
        examples=bad[:2],
        **{
            "p" + str(p): round(vals[math.ceil(p * idx / 100) - 1], 2)
            for p in (50, 95, 99)
        },
    )


async def main():
    target = ROOT / "verification" / ("full.json" if full else "bench.json")
    rows = (
        json.loads(target.read_text())
        if full and "--resume" in sys.argv and target.exists()
        else []
    )
    finished = {(r["repeat"], r["threads"], r["distribution"], r["mode"]) for r in rows}
    if len(finished) != len(rows):
        raise RuntimeError("Duplicate benchmark key")
    for seed in range(3 if full else 1):
        for c in (10, 50, 100):
            for hot in (False, True):
                for mode in ("join", "split", "cold", "warm"):
                    if (seed + 1, c, "hot80" if hot else "uniform", mode) in finished:
                        continue
                    for retry in range(3):
                        token = Client(port=port).session.headers["accessToken"]
                        async with aiohttp.ClientSession(
                            headers={"accessToken": token},
                            timeout=aiohttp.ClientTimeout(total=15),
                        ) as s:
                            warm = await group(
                                s,
                                mode,
                                c,
                                hot,
                                20 if full else 0,
                                400 if mode == "warm" else 100,
                                seed,
                            )
                            if warm["failures"] == warm["n"]:
                                continue
                            try:
                                if mode == "cold":
                                    clear()
                                before = stats(token)
                                r = await group(
                                    s, mode, c, hot, 60 if full else 0, 400, seed
                                )
                                after = stats(token)
                            except RuntimeError as exc:
                                print("metrics error", exc, flush=True)
                                continue
                            if r["failures"] == r["n"]:
                                continue
                            break
                    else:
                        raise RuntimeError("Session unavailable after retries")
                    diff = {
                        k: v - before[k] if not k.endswith("AtEnd") else v
                        for k, v in after.items()
                    }
                    r.update(repeat=seed + 1, **diff)
                    r["cacheHitRatio"] = (
                        round(diff["hits"] / diff["lookups"], 5)
                        if diff["lookups"]
                        else None
                    )
                    r["apiCpuCores"] = round(diff["cpuNs"] / 1e9 / r["seconds"], 3)
                    r["timestamp"] = time.strftime("%Y-%m-%dT%H:%M:%S%z")
                    print(r, flush=True)
                    rows.append(r)
                    tmp = target.with_suffix(".tmp")
                    tmp.write_text(json.dumps(rows, indent=2, ensure_ascii=False))
                    tmp.replace(target)


try:
    asyncio.run(main())
finally:
    clear()
    local("db < scripts/bench-clean.sql")
