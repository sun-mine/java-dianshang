"""Read a consistent local snapshot and compare MySQL with a disposable embedded Kuzu DB."""

import json
import os
import statistics
import tempfile
import time
from pathlib import Path

import kuzu
import pymysql
from client import ROOT

mysql = pymysql.connect(
    host="127.0.0.1",
    port=int(os.environ["KB_MYSQL_PORT"]),
    user=os.environ["LILI_DB_USERNAME"],
    password=os.environ["LILI_DB_PASSWORD"],
    database=os.environ["KB_MYSQL_DB"],
)


def sql(query, *args):
    with mysql.cursor() as cur:
        cur.execute(query, args)
        return list(cur.fetchall())


sql("start transaction with consistent snapshot, read only")
lines = """from li_order o join li_order_item i on o.sn=i.order_sn where o.delete_flag=0 and i.delete_flag=0 and o.store_id in ('88001','88002') and i.sn in ('A1','A2','A3','A4','B1')"""
documents = """from li_kb_link l join li_kb_doc d on d.store_id=l.store_id and l.object_id=concat('DOC:',d.id,':',d.live)
join li_kb_revision r on r.doc_id=d.id and r.rev=d.live
where d.store_id in ('88001','88002') and l.predicate='HAS_DOCUMENT' and d.visibility='PUBLIC' and r.status='LIVE' and d.scope='SKU' and l.subject=concat('SKU:',d.sku)"""
direct = (
    """with items as (select o.store_id,i.sn,i.sku_id """
    + lines
    + """ and o.store_id=%s and i.sn=%s),
docs as (select d.store_id,d.sku,l.object_id """
    + documents
    + """)
select concat('PROMISE:',p.sku_id,':',p.revision,':',p.free_limit) from items i
join li_kb_binding b on b.store_id=i.store_id and b.item_sn=i.sn and b.sku_id=i.sku_id
join li_kb_promise p on p.store_id=b.store_id and p.sku_id=b.sku_id and p.revision=b.revision
union all select d.object_id from items i join docs d on i.store_id=d.store_id and i.sku_id=d.sku"""
)
nodes = {}
edges = set()


def node(store, key, value=""):
    code = store + "/" + key
    assert code not in nodes or nodes[code] == value
    nodes[code] = value
    return code


def add(a, b, rel):
    edges.add((a, b, rel))


for store, item, sku in sql("select o.store_id,i.sn,i.sku_id " + lines):
    add(node(store, "ITEM:" + item), node(store, "SKU:" + sku), "BOUGHT")
    for revision, limit in sql(
        """select p.revision,p.free_limit from li_kb_binding b join li_kb_promise p using(store_id,sku_id,revision)
        where b.store_id=%s and b.item_sn=%s and b.sku_id=%s""",
        store,
        item,
        sku,
    ):
        binding = node(store, "BIND:" + item)
        promise = f"PROMISE:{sku}:{revision}"
        add(node(store, "ITEM:" + item), binding, "BOUND")
        add(binding, node(store, promise, promise + ":" + str(limit)), "SNAPSHOT")
for store, sku, obj in sql("select d.store_id,d.sku,l.object_id " + documents):
    add(node(store, "SKU:" + sku), node(store, obj, obj), "VISIBLE")

with tempfile.TemporaryDirectory() as tmp:
    start = time.perf_counter()
    graph = kuzu.Database(
        str(Path(tmp) / "graph"), buffer_pool_size=64 << 20, max_num_threads=1
    )
    conn = kuzu.Connection(graph)
    conn.execute("CREATE NODE TABLE Entity(code STRING, val STRING, PRIMARY KEY(code))")
    conn.execute("CREATE REL TABLE Edge(FROM Entity TO Entity, kind STRING)")
    conn.execute("BEGIN TRANSACTION")
    for code, val in nodes.items():
        conn.execute(
            "CREATE (:Entity {code:$code, val:$val})", dict(code=code, val=val)
        )
    for a, b, rel in edges:
        conn.execute(
            "MATCH (a:Entity {code:$a}), (b:Entity {code:$b}) CREATE (a)-[:Edge {kind:$rel}]->(b)",
            dict(a=a, b=b, rel=rel),
        )
    conn.execute("COMMIT")
    build = round(1000 * (time.perf_counter() - start), 2)
    tests = []
    elapsed = {"mysqlTcp": [], "kuzuEmbedded": []}
    for store, item in [
        ("88001", "A1"),
        ("88001", "A2"),
        ("88001", "A3"),
        ("88001", "A4"),
        ("88002", "B1"),
        ("88001", "B1"),
        ("88002", "A1"),
        ("88001", "X"),
    ]:
        for step in range(11):
            start = time.perf_counter()
            expected = sorted(r[0] for r in sql(direct, store, item))
            mid = time.perf_counter()
            q = conn.execute(
                """MATCH (i:Entity {code:$code})-[a:Edge]->(s:Entity)-[b:Edge]->(t:Entity)
                WHERE (a.kind='BOUGHT' AND b.kind='VISIBLE') OR (a.kind='BOUND' AND b.kind='SNAPSHOT')
                RETURN t.val""",
                dict(code=store + "/ITEM:" + item),
            )
            actual = []
            while q.has_next():
                actual.append(q.get_next()[0])
            end = time.perf_counter()
            assert expected == sorted(actual), (item, expected, actual)
            if step:
                elapsed["mysqlTcp"].append((mid - start) * 1000)
                elapsed["kuzuEmbedded"].append((end - mid) * 1000)
        assert len(actual) > 0 if len(tests) < 5 else not actual
        assert any(x.startswith("PROMISE") for x in actual) == (
            len(tests) in [0, 1, 2, 4]
        )
        tests.append(dict(store=store, item=item, matched=expected))
    conn.close()
    graph.close()
mysql.close()
result = dict(
    nodes=len(nodes),
    edges=len(edges),
    buildMs=build,
    queries=len(elapsed["mysqlTcp"]),
    medianMs={k: round(statistics.median(v), 3) for k, v in elapsed.items()},
    tests=tests,
)
(ROOT / "verification/graph.json").write_text(json.dumps(result, indent=2))
print(result["medianMs"], len(tests))
