package cn.lili.controller.seller.knowledge;

import cn.lili.common.enums.ResultUtil;
import cn.lili.common.vo.ResultMessage;
import cn.lili.knowledge.Shop;
import cn.lili.modules.knowledge.PromiseService;
import cn.lili.modules.knowledge.mapper.PromiseMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** Local comparative read path. Same entitlement and same minimal result for all strategies. */
@Profile("dev")
@ConditionalOnExpression("${lili.knowledge.demo:false} && ${lili.knowledge.enabled:false}")
@RestController
@RequiredArgsConstructor
public class BenchController {
    private final Shop shop;
    private final PromiseMapper mapper;
    private final PromiseService promises;
    private final JdbcTemplate db;

    @GetMapping("/store/knowledge/bench/metrics")
    public ResultMessage<?> metrics() throws java.sql.SQLException {
        var u = shop.current();
        u.allow();
        Shop.require("88001".equals(u.store()), "仅演示店");
        var pool = db.getDataSource().unwrap(com.alibaba.druid.pool.DruidDataSource.class);
        var gc = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans();
        var os =
                (com.sun.management.OperatingSystemMXBean)
                        java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        return ResultUtil.data(
                java.util.Map.of(
                        "hits",
                        promises.cacheHits(),
                        "lookups",
                        promises.cacheLookups(),
                        "gcMs",
                        gc.stream().mapToLong(b -> Math.max(0, b.getCollectionTime())).sum(),
                        "gcCount",
                        gc.stream().mapToLong(b -> Math.max(0, b.getCollectionCount())).sum(),
                        "poolWaits",
                        pool.getNotEmptyWaitCount(),
                        "poolWaitNs",
                        pool.getNotEmptyWaitNanos(),
                        "cpuNs",
                        os.getProcessCpuTime()));
    }

    @GetMapping("/store/knowledge/bench/{mode}/{item}")
    public ResultMessage<Integer> read(@PathVariable String mode, @PathVariable String item) {
        var u = shop.current();
        u.allow();
        Shop.require(item.matches("KBTEST[0-9]{4}") && u.store().equals("88001"), "仅基准数据");
        int remaining =
                switch (mode) {
                    case "join" ->
                            db.queryForObject(
                                    """
                                    select greatest(0,p.free_limit-b.used_count) from li_order_item i
                                    join li_order o on o.sn=i.order_sn
                                    join li_kb_binding b on b.store_id=o.store_id and b.item_sn=i.sn and b.sku_id=i.sku_id
                                    join li_kb_promise p on p.store_id=b.store_id and p.sku_id=b.sku_id and p.revision=b.revision
                                    where o.store_id=? and i.sn=? and o.delete_flag=0 and i.delete_flag=0
                                    """,
                                    Integer.class,
                                    u.store(),
                                    item);
                    case "split" -> {
                        var line = mapper.findItem(u.store(), item);
                        var p = mapper.findPromise(u.store(), line.skuId(), line.revision());
                        yield Math.max(0, p.freeLimit() - line.usedCount());
                    }
                    default -> promises.check(u.store(), item).orElseThrow().remaining();
                };
        return ResultUtil.data(remaining);
    }
}
