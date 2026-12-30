"""Fail closed on partial, duplicate or undersized measurements."""

import itertools, json, statistics
from pathlib import Path

v = Path(__file__).resolve().parents[1] / "verification"
rows = json.loads((v / "full.json").read_text())
modes = {"join": "单 SQL", "split": "拆分无缓存", "cold": "冷启动", "warm": "预热缓存"}
dist = {"uniform": "均匀", "hot80": "80% 热点"}
keys = list(itertools.product((10, 50, 100), dist, modes))


def key(row):
    return row["threads"], row["distribution"], row["mode"]


assert len(rows) == 72 and {(key(r), r["repeat"]) for r in rows} == set(
    itertools.product(keys, (1, 2, 3))
), f"Expected all 72 unique measurements, got {len(rows)}"
assert all(
    r["seconds"] >= 60
    and r["n"] > 0
    and r["hits"] <= r["lookups"]
    and r["p50"] <= r["p95"] <= r["p99"]
    for r in rows
)


def total(field, data=rows):
    return sum(r[field] for r in data)


def peak(field, data=rows):
    return max(r[field] for r in data)


def med(field, data):
    return statistics.median(r[field] for r in data)


def goodput(data):
    return statistics.median((r["n"] - r["failures"]) / r["seconds"] for r in data)


n = total("n")
errors = total("failures")
output = [
    f"""# 双实例订单承诺读取压测

共验证 72 组，正式计量 {n:,} 个请求。成功 {n - errors:,} 个，超时、业务错误或返回值不符共 {errors:,} 个，合计失败率 {errors / n:.5%}。预热请求不计入。这里只读剩余次数，不能换算为支付或补寄写入能力。

[原始数据](full.json) · [执行计划](explain.tsv) · [造数](../scripts/bench.sql) · [隔离启动](../scripts/soak.sh) · [请求脚本](../scripts/bench.py) · [报告脚本](../scripts/report-bench.py)

## 测试条件与限制

- 同机回环 HTTP。系统报告 Apple A18 Pro，8 GiB 内存。JDK 21.0.8、MySQL 9.7.0、Redis 8.10.1。两份同一版本的 manager-api 交替收请求，每实例指定 Xms64m、Xmx260m、ActiveProcessorCount=2，进程 nice 8。MySQL 缓冲池 64 MiB，MySQL、Redis 和应用监听端口与主工作台分离。
- 两店各 500 个 SKU，每个 SKU 有 3 个版本，合计 10,000 个订单行。以甲店店长访问本店 5,000 行，随机均匀或 80% 请求固定同一行。每次检查接口成功且剩余次数为 1。每组 20 秒预热，正式测 60 秒，3 轮不同随机种子。程序计时共约 96 分钟，含 24 分钟预热。
- 首组结束 {rows[0]["timestamp"]}，末组结束 {rows[-1]["timestamp"]}。前段电脑休眠和会话过期使墙钟跨度变长，保留第 1 至 37 组检查点。从第 38 组起使用同一份指标版应用包，重新登录并续跑。失败的全组认证尝试未计入有效分组。全部数据都检查程序计时，不能解读为 96 分钟连续无中断运行。期间同机有编译、模型和浏览器测试。各路径按固定次序运行，机器负载和次序均可能影响结果。
- 冷启动指预热后只清测试 SKU 的承诺缓存，正式测量期间会逐渐回暖。预热缓存复用相同分布。两条缓存路径都要查订单、绑定和已用额度。缓存命中按业务 hits / lookups 计算，不采用包含登录等请求的 Redis 全局命中率。
- 下表的成功请求/秒、P50、P95、P99 均为 3 次组内指标的中位数，括号为成功吞吐最小值到最大值。分位数按全部请求耗时计算，单位毫秒。SELECT 是 MySQL 全实例 Com_select 增量除以总请求数，含鉴权、采样和后台任务。

| 并发 | 分布 | 路径 | 成功请求/秒（范围） | P50 | P95 | P99 | 业务命中率 | SELECT/请求 | 失败 |
|---:|---|---|---:|---:|---:|---:|---:|---:|---:|"""
]
groups = {}
for k in keys:
    c, d, m = k
    data = groups[k] = [r for r in rows if key(r) == k]
    q = [(r["n"] - r["failures"]) / r["seconds"] for r in data]
    ratio = (
        f"{total('hits', data) / total('lookups', data):.2%}"
        if total("lookups", data)
        else "—"
    )
    output.append(
        f"| {c} | {dist[d]} | {modes[m]} | {goodput(data):.1f}（{min(q):.0f}–{max(q):.0f}） | {med('p50', data):.2f} | {med('p95', data):.2f} | {med('p99', data):.2f} | {ratio} | {total('Com_select', data) / total('n', data):.3f} | {total('failures', data)} |"
    )
output += ["", "## 如何选读取路径", ""]
wins = 0
for c, d in itertools.product((10, 50, 100), dist):
    base = groups[c, d, "join"]
    cached = groups[c, d, "warm"]
    delta = goodput(cached) / goodput(base) - 1
    wins += delta > 0
    output.append(
        f"- {c} 并发、{dist[d]}，预热缓存相对单 SQL 的成功吞吐变化 {delta:+.1%}，P95 变化 {med('p95', cached) - med('p95', base):+.2f} ms。"
    )
output += [
    f"""
6 种条件中，预热缓存有 {wins} 种成功吞吐高于单 SQL。三轮样本与背景负载不足以证明因果。面试时应同时展示基线、波动和 SQL 次数。对只有一次窄联表的读取，先使用执行计划和线上分布验证，再决定是否保留额外网络往返。承诺原文按固定版本缓存，实际扣减仍使用数据库事务。

## 资源与一致性

下表每行汇总同一路径的 18 组。CPU 是两个 JVM 进程在测量期间合计占用的平均核心数，取组间中位数。GC 为 JVM 收集器累计次数和耗时。锁等待与慢查询是全库计数增量，慢查询阈值为 100 ms。

| 路径 | CPU 核 | GC 次数 | GC 累计 ms | 连接池等待次数 | 行锁等待次数 | 行锁等待 ms | 慢查询 |
|---|---:|---:|---:|---:|---:|---:|---:|"""
]
for m, label in modes.items():
    data = [r for r in rows if r["mode"] == m]
    output.append(
        f"| {label} | {med('apiCpuCores', data):.2f} | {total('gcCount', data):,} | {total('gcMs', data):,} | {total('poolWaits', data):,} | {total('Innodb_row_lock_waits', data)} | {total('Innodb_row_lock_time', data)} | {total('Slow_queries', data)} |"
    )
output.append(f"""
- Druid 的 notEmptyWaitCount 有计数，报告累计 {total("poolWaits"):,} 次。当前包使用 Druid 1.2.16，其 takeLast 路径只累计次数，poolWaitNs 采样值合计 {total("poolWaitNs")}。耗时指标不可用，不能据此推断等待时长为零。
- 测量窗口末尾的 kbJobs 最大 Pending 为 {peak("pendingAtEnd")}，最大 lag 为 {peak("lagAtEnd")}。窗口内 CANCELLED 补偿审计增量共 {total("compensations")}。只读基准没有主动发起补寄取消，窗口末尾采样也不能排除中途短暂积压。补偿与重投见[双实例用例](acceptance.json)和[独立故障演练](failover.json)。
- 复测可执行 `scripts/soak.sh`，中断后使用 `scripts/soak.sh --resume`，完成后运行 `python3 scripts/report-bench.py`。复测会更新 full.json，若更改机器、版本或测试顺序，应同步更新环境说明。
""")
(v / "压测报告.md").write_text("\n".join(output))
print(n, errors, wins)
