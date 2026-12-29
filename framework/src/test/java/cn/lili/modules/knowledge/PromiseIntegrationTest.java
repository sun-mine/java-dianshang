package cn.lili.modules.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import cn.lili.common.utils.JsonUtil;
import cn.lili.modules.knowledge.mapper.PromiseMapper;

import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** 只由 scripts/test-promises.sh 使用一次性 MySQL、Redis 执行。 */
@EnabledIfEnvironmentVariable(named = "KB_DB_PASS", matches = "[0-9a-f]{32}")
class PromiseIntegrationTest {
    record Rule(String store, String sku, String version, String text, int freeLimit) {}

    record Line(String store, String line, String sku, String version, int used) {}

    record Case(String sessionStore, String line, String expected, String cite) {}

    record Fixture(List<Rule> 规则, List<Line> 订单行, List<Case> 用例) {}

    @Test
    void replayAndCheckCache() throws Exception {
        var data =
                JsonUtil.fromJson(
                        Files.readString(Path.of("../docs/fixtures/双店铺售后验收样例.json")),
                        Fixture.class);
        var source =
                new UnpooledDataSource(
                        "com.mysql.cj.jdbc.Driver",
                        "jdbc:mysql://127.0.0.1:" + System.getenv("KB_MYSQL_PORT") + "/kb_test",
                        "kb",
                        System.getenv("KB_DB_PASS"));
        var db = new JdbcTemplate(source);
        for (Rule r : data.规则()) {
            db.update(
                    "INSERT INTO li_kb_promise VALUES (?,?,?,?,?)",
                    r.store(),
                    r.sku(),
                    r.version(),
                    r.freeLimit(),
                    r.text());
        }
        for (Line l : data.订单行()) {
            db.update("INSERT INTO li_order(sn,store_id) VALUES (?,?)", "O" + l.line(), l.store());
            db.update(
                    "INSERT INTO li_order_item(sn,order_sn,sku_id) VALUES (?,?,?)",
                    l.line(),
                    "O" + l.line(),
                    l.sku());
            if (l.version() != null) {
                db.update(
                        "INSERT INTO li_kb_binding VALUES (?,?,?,?,?)",
                        l.store(),
                        l.line(),
                        l.sku(),
                        l.version(),
                        l.used());
            }
        }
        var config = new Configuration(new Environment("kb", new JdbcTransactionFactory(), source));
        config.setLocalCacheScope(LocalCacheScope.STATEMENT);
        config.addMapper(PromiseMapper.class);
        var factory =
                new LettuceConnectionFactory(
                        "127.0.0.1", Integer.parseInt(System.getenv("KB_REDIS_PORT")));
        factory.afterPropertiesSet();
        try (var session = new SqlSessionFactoryBuilder().build(config).openSession(true)) {
            PromiseMapper mapper = spy(session.getMapper(PromiseMapper.class));
            var service = new PromiseService(mapper, new StringRedisTemplate(factory));
            var labels =
                    Map.of("FREE", "可免费", "PAID", "需付费", "MANUAL", "转人工", "EXHAUSTED", "免费次数已用完");
            assertThat(data.用例()).hasSize(7);
            for (Case c : data.用例()) {
                var result = service.check(c.sessionStore(), c.line());
                assertThat(result.map(a -> labels.get(a.decision().name())).orElse("不可访问，不泄露订单信息"))
                        .as(c.toString())
                        .isEqualTo(c.expected());
                assertThat(result.map(PromiseService.Advice::revision).orElse(null))
                        .isEqualTo(c.cite());
            }
            db.update("UPDATE li_kb_binding SET used_count=1 WHERE store_id='A' AND item_sn='L1'");
            assertThat(service.check("A", "L1").orElseThrow().remaining()).isZero();
            verify(mapper, times(1)).findPromise("A", "A-CUP", "A1");
            db.update("UPDATE li_order SET delete_flag=1 WHERE sn='OL1'");
            assertThat(service.check("A", "L1")).isEmpty();
        } finally {
            factory.destroy();
        }
    }

    @Test
    void tradeListenerAndProductTasksRespectTransactions() {
        var source =
                new UnpooledDataSource(
                        "com.mysql.cj.jdbc.Driver",
                        "jdbc:mysql://127.0.0.1:" + System.getenv("KB_MYSQL_PORT") + "/kb_test",
                        "kb",
                        System.getenv("KB_DB_PASS"));
        var db = new JdbcTemplate(source);

        var tx =
                new org.springframework.transaction.support.TransactionTemplate(
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                source));
        var tasks = new ProductTasks(db);
        db.update(
                "insert into li_goods_sku"
                    + " values(700,'60','C','杯子','隔热','绿色',0),(701,'60','C','杯子','隔热','蓝色',1)");
        tx.executeWithoutResult(
                status -> {
                    tasks.enqueue("60");
                    status.setRollbackOnly();
                });
        assertThat(db.queryForObject("select count(*) from li_kb_job", Integer.class)).isZero();
        tasks.enqueue("60");
        tasks.enqueue("60");
        assertThat(db.queryForList("select sku from li_kb_job", String.class))
                .containsExactly("700");
        db.update("insert into li_order values('TEST','C',0)");
        db.update(
                "insert into li_order_item"
                    + " values('REGULAR','TEST','700',null,0),('BONUS','TEST','700','GIFT',0)");
        db.update(
                "insert into li_kb_promise"
                    + " values('C','700','V1',1,'免费一次'),('C','700','V2',0,'需付费')");
        db.update("insert into li_kb_head values('C','700',1,'V1')");
        var trade = mock(cn.lili.modules.order.cart.entity.dto.TradeDTO.class);
        var order = mock(cn.lili.modules.order.order.entity.vo.OrderVO.class);
        when(order.getSn()).thenReturn("TEST");
        when(order.getStoreId()).thenReturn("C");
        when(trade.getOrderVO()).thenReturn(List.of(order));
        var event = new cn.lili.modules.order.order.event.TradeIntoDbEvent(this, trade);
        var handler = new OrderPromiseBinder(db);
        tx.executeWithoutResult(
                status -> {
                    handler.onOrder(event);
                    status.setRollbackOnly();
                });
        String query = "select concat(item_sn,'/',revision) from li_kb_binding where store_id='C'";
        assertThat(db.queryForList(query, String.class)).isEmpty();
        tx.executeWithoutResult(status -> handler.onOrder(event));
        db.update("update li_kb_head set version=2,revision='V2' where store_id='C'");
        tx.executeWithoutResult(status -> handler.onOrder(event));
        assertThat(db.queryForList(query, String.class)).containsExactly("REGULAR/V1");
    }
}
