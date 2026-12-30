"""Use failover.sh to supply an isolated MySQL clone, a private Redis and disposable API."""

import json
import os
import subprocess
import sys
import time
import uuid
from pathlib import Path

import pymysql
import requests
from client import ROOT, Client

dir = Path(sys.argv[1])
assert (
    ":23380/" in os.environ["LILI_DB_URL"] and os.environ["LILI_REDIS_PORT"] == "26385"
)
assert dir.name.startswith("lili-failure.") and dir.parent == Path("/tmp")


def connect():
    return pymysql.connect(
        host="127.0.0.1",
        port=23380,
        user="workbench",
        password=os.environ["LILI_DB_PASSWORD"],
        database="lilishop",
        autocommit=True,
    )


conn = connect()


def sql(query, *params):
    with conn.cursor() as cur:
        cur.execute(query, params)
        return cur.fetchall()


def once(query, *params):
    return sql(query, *params)[0][0]


def cache(*args):
    return subprocess.check_output(
        ["redis-cli", "-h", "127.0.0.1", "-p", "26385", *args], text=True, timeout=10
    ).strip()


def wait(check, seconds=180, interval=0.4):
    start = time.monotonic()
    while time.monotonic() - start < seconds:
        if check():
            return
        time.sleep(interval)
    raise TimeoutError(check)


def pending():
    groups = json.loads(cache("--json", "xinfo", "groups", "lili:mq:stream:kbJobs"))
    return sum(g["pending"] for g in groups)


events = []
start = time.monotonic()


def log(event, **detail):
    row = dict(t=round(time.monotonic() - start, 2), event=event, **detail)
    events.append(row)
    print(row)


def launch():
    global api
    api = subprocess.Popen(
        [
            "java",
            "-Xms64m",
            "-Xmx320m",
            "-XX:ActiveProcessorCount=2",
            "-jar",
            "manager-api/target/manager-api-5.1.1.jar",
            "--spring.config.location=classpath:/",
            "--spring.profiles.active=dev",
            "--server.address=127.0.0.1",
            "--server.port=18891",
            "--lili.mqtt.enabled=false",
            "--lili.timetask.enabled=false",
            "--lili.knowledge.enabled=true",
            "--lili.knowledge.demo=true",
            "--spring.data.redis.timeout=2s",
            "--logging.level.root=WARN",
            "--lili.knowledge.ollama=http://127.0.0.1:1",
        ],
        stdout=journal,
        stderr=subprocess.STDOUT,
    )

    def ready():
        assert api.poll() is None
        try:
            return (
                requests.get(
                    "http://127.0.0.1:18891/store/knowledge/overview", timeout=3
                )
                .json()
                .get("code")
                == 401
            )
        except (requests.RequestException, ValueError):
            return False

    wait(ready, 240, 1)
    log("api ready", pid=api.pid)
    return Client(port=18891)


def start_redis():
    global redis
    redis = subprocess.Popen(
        ["redis-server", str(dir / "redis.conf")],
        stdout=journal,
        stderr=subprocess.STDOUT,
    )
    time.sleep(1)
    assert (
        redis.poll() is None
        and "process_id:" + str(redis.pid) + "\n" in cache("info", "server") + "\n"
    )


def snapshot():
    return dict(
        active=once(
            "select count(*) from li_kb_replacement where state in ('PENDING','SENT')"
        ),
        used=once("select coalesce(sum(used_count),0) from li_kb_binding"),
        heads=sql(
            "select store_id,sku_id,revision from li_kb_head order by store_id,sku_id"
        ),
        live=sql("select id,live from li_kb_doc where live is not null order by id"),
        feedback=once("select count(*) from li_kb_feedback where resolved=0"),
    )


def crash(client, after):
    title = "kill-" + uuid.uuid4().hex[:10] + ".txt"
    lock = connect()
    try:
        with lock.cursor() as cur:
            cur.execute("lock tables li_kb_doc write")
            key = client("imports?sku=8800100", files={"file": (title, title.encode())})

            def state():
                return sql(
                    "select state,attempt,epoch from li_kb_job where id=%s", key
                )[0]

            wait(lambda: state()[0] == "RUNNING", 45, 0.05)
            log("claim committed", job=key, state=state(), pending=pending())
            assert pending() == 1
            if after:
                assert cache("client", "pause", "12000", "write") == "OK"
                cur.execute("unlock tables")
                wait(lambda: state()[0] == "DONE", 8, 0.03)
            api.kill()
            api.wait()
    finally:
        lock.close()
    assert pending() == 1
    count = lambda: once(
        "select count(*) from li_kb_doc d join li_kb_revision r on d.id=r.doc_id where d.store_id='88001' and d.title=%s",
        title,
    )
    log(
        "killed before ACK" if after else "killed after claim",
        job=key,
        state=state(),
        pending=pending(),
        draftVersions=count(),
    )
    assert count() == int(after)
    client = launch()
    wait(lambda: state()[0] == "DONE" and pending() == 0, 205)
    assert state()[1:] == ((1, 1) if after else (2, 2)) and count() == 1
    log("recovered", job=key, state=state(), draftVersions=count(), pending=pending())
    return client


api = redis = None
journal = open(ROOT / ".kb/failover-app.log", "wb")
try:
    start_redis()
    client = launch()
    before = snapshot()
    log("initial", **before)
    client = crash(client, False)
    client = crash(client, True)
    assert snapshot() == before
    # An unavailable model must not alter the order decision or grant write access.
    order = client("assist", dict(item="A1", question="免费补寄杯盖吗"))
    assert order["source"] == "ORDER" and order["citation"]["revision"] == "V1"
    search = client("search", dict(sku="8800100", mode="hybrid", question="洗碗机"))
    assert search["degraded"] and search["hits"]
    reply = client("assist", dict(item="A1", question="如何清洗"))
    assert reply["source"] == "MANUAL" and "暂不可用" in reply["answer"], reply
    log(
        "model offline",
        order="V1",
        hybridDegraded=search["degraded"],
        assistant=reply["source"],
    )
    assert pending() == 0
    assert redis.poll() is None
    cache("shutdown", "save")
    redis.wait(timeout=15)
    started = time.monotonic()
    try:
        result = client.session.get(
            client.base + "knowledge/items/A1/lid-replacement", timeout=12
        )
        log(
            "redis offline",
            http=result.status_code,
            code=result.json().get("code"),
            success=result.json().get("success"),
        )
    except (requests.RequestException, ValueError) as e:
        log("redis offline", error=type(e).__name__)
    start_redis()
    log("redis restarted", outage=round(time.monotonic() - started, 2))

    def recovered():
        try:
            return client("items/A1/lid-replacement")["revision"] == "V1"
        except (RuntimeError, requests.RequestException):
            return False

    wait(recovered, 60)
    final = snapshot()
    assert final["feedback"] == before["feedback"] + 1
    assert {**final, "feedback": before["feedback"]} == before and pending() == 0
    log("restored", pending=pending(), **final)
    (ROOT / "verification/failover.json").write_text(
        json.dumps(events, ensure_ascii=False, indent=2, default=str)
    )
finally:
    for proc in (api, redis):
        if proc and proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=20)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
    journal.close()
    conn.close()
