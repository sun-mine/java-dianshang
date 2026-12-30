package cn.lili.controller.seller.knowledge;

import cn.lili.common.enums.ResultUtil;
import cn.lili.common.vo.ResultMessage;
import cn.lili.knowledge.Shop;
import cn.lili.modules.knowledge.OrderPromiseBinder;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** 本地试验店专用，模拟已付款的订单行，绝不触发真实结算、配送或通知。 */
@Profile("dev")
@ConditionalOnExpression("${lili.knowledge.demo:false} && ${lili.knowledge.enabled:false}")
@RestController
@RequiredArgsConstructor
public class DemoOrderController {
    private final OrderPromiseBinder binder;
    private final JdbcTemplate db;
    private final Shop shop;

    @PostMapping("/store/knowledge/demo-order")
    @Transactional
    public ResultMessage<String> create(@RequestParam String sku) {
        var u = shop.current();
        u.allow();
        Shop.require(u.store().matches("8800[12]"), "仅本地演示店可用");
        shop.own(u.store(), sku);
        String item = "D" + UUID.randomUUID().toString().substring(0, 8);
        long id = ThreadLocalRandom.current().nextLong(10000000000L, 90000000000L);
        db.update(
                """
                insert into li_order(id,sn,store_id,store_name,order_status,pay_status,delete_flag,create_by,create_time,flow_price,order_type)
                values(?,?,?,?,'COMPLETED','PAID',0,'kb-demo',now(),98,'NORMAL')
                """,
                id,
                "SO-" + item,
                u.store(),
                u.name());
        Shop.require(
                db.update(
                                """
                                insert into li_order_item(id,sn,order_sn,sku_id,goods_id,goods_name,num,flow_price,is_refund,delete_flag)
                                select ?,?,?,id,goods_id,goods_name,1,98,'NO_REFUND',0 from li_goods_sku where store_id=? and id=? and market_enable='UPPER'
                                """,
                                id,
                                item,
                                "SO-" + item,
                                u.store(),
                                sku)
                        == 1,
                "商品已下架");
        binder.bind(u.store(), "SO-" + item);
        return ResultUtil.data(item);
    }
}
