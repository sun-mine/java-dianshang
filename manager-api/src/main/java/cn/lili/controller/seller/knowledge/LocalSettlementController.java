package cn.lili.controller.seller.knowledge;

import static cn.lili.common.enums.ResultUtil.data;
import static cn.lili.knowledge.Shop.require;

import cn.lili.common.vo.ResultMessage;
import cn.lili.knowledge.Shop;
import cn.lili.modules.knowledge.OrderPromiseBinder;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** No gateway clients. Only the authenticated owner can drive orders created by this sandbox. */
@RestController
@Profile("dev")
@ConditionalOnExpression("${lili.knowledge.demo:false} && ${lili.knowledge.enabled:false}")
@RequestMapping("/store/knowledge/sandbox")
@RequiredArgsConstructor
public class LocalSettlementController {
    private final Shop shop;
    private final JdbcTemplate db;
    private final OrderPromiseBinder binder;

    public record Event(String eventId, String kind, long amountFen, String tracking) {}

    private Shop.Staff owner() {
        var u = shop.current();
        u.allow();
        require(u.store().matches("8800[12]"), "仅限演示店铺");
        return u;
    }

    @PostMapping("/orders")
    @Transactional
    public ResultMessage<?> create(@RequestParam String sku) {
        var u = owner();
        shop.own(u.store(), sku);
        long id = ThreadLocalRandom.current().nextLong(100000000000L, 900000000000L);
        String item = "SB" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String sn = "LAB-" + item;
        int count =
                db.update(
                        """
                        insert into li_order(id,sn,store_id,store_name,order_status,pay_status,delete_flag,create_by,create_time,flow_price,order_type)
                        select ?,?,store_id,store_name,'UNPAID','UNPAID',0,'kb-sandbox',now(),price,'NORMAL' from li_goods_sku
                        where store_id=? and id=? and price>0 and market_enable='UPPER' and auth_flag='PASS' and delete_flag=0
                        """,
                        id,
                        sn,
                        u.store(),
                        sku);
        require(count == 1, "请使用已审核在售商品");
        db.update(
                """
                insert into li_order_item(id,sn,order_sn,sku_id,goods_id,goods_name,num,flow_price,is_refund,delete_flag)
                select ?,?,?,s.id,s.goods_id,s.goods_name,1,o.flow_price,'NO_REFUND',0 from li_goods_sku s
                join li_order o on o.store_id=s.store_id and o.sn=? where s.id=? and s.store_id=?
                """,
                id,
                item,
                sn,
                sn,
                sku,
                u.store());
        binder.bind(u.store(), sn);
        db.update(
                """
                insert into li_kb_sandbox(store_id,item_sn,amount_fen,state)
                select store_id,?,round(flow_price*100),'UNPAID' from li_order where sn=? and store_id=?
                """,
                item,
                sn,
                u.store());
        shop.audit(u, "沙箱建单", item);
        return data(snapshot(u.store(), item));
    }

    private Map<String, Object> snapshot(String store, String item) {
        var rows =
                db.queryForList(
                        "select * from li_kb_sandbox where store_id=? and item_sn=?", store, item);
        require(rows.size() == 1, "沙箱订单不可用");
        return rows.getFirst();
    }

    @GetMapping("/orders/{item}")
    public ResultMessage<?> inspect(@PathVariable String item) {
        var u = owner();
        return data(
                Map.of(
                        "order",
                        snapshot(u.store(), item),
                        "events",
                        db.queryForList(
                                "select * from li_kb_sandbox_event where store_id=? and item_sn=?"
                                        + " order by received_at,event_id",
                                u.store(),
                                item)));
    }

    @PostMapping("/orders/{item}/events")
    @Transactional
    public ResultMessage<?> event(@PathVariable String item, @RequestBody Event e) {
        var u = owner();
        String store = u.store(), tracking = Objects.requireNonNullElse(e.tracking, "");
        require(
                e.eventId != null
                        && e.eventId.matches("[a-zA-Z0-9_-]{1,64}")
                        && e.kind != null
                        && item.matches("SB[0-9a-f]{16}"),
                "事件编号或订单行无效");
        var rows =
                db.queryForList(
                        """
                        select s.* from li_kb_sandbox s join li_order o on s.store_id=o.store_id and o.sn=concat('LAB-',s.item_sn)
                        where s.store_id=? and s.item_sn=? and o.create_by='kb-sandbox' and o.delete_flag=0 for update
                        """,
                        store,
                        item);
        require(rows.size() == 1, "沙箱订单不可用");
        var order = rows.getFirst();
        var seen =
                db.queryForList(
                        "select * from li_kb_sandbox_event where store_id=? and event_id=? for"
                                + " update",
                        store,
                        e.eventId);
        if (!seen.isEmpty()) {
            var saved = seen.getFirst();
            require(
                    item.equals(saved.get("item_sn"))
                            && e.kind.equals(saved.get("kind"))
                            && tracking.equals(saved.get("tracking"))
                            && e.amountFen == ((Number) saved.get("amount_fen")).longValue(),
                    "事件号已被其他请求占用");
            return data(saved.get("resulting_state"));
        }
        String current = order.get("state").toString();
        long total = ((Number) order.get("amount_fen")).longValue();
        boolean logistics = Set.of("SHIP", "DELIVER").contains(e.kind);
        require(
                logistics
                        ? tracking.matches("LOCAL-[A-Z0-9]{1,30}") && e.amountFen == 0
                        : tracking.isEmpty() && e.amountFen == total,
                "金额或模拟运单号不匹配");
        String next =
                switch (e.kind) {
                    case "PAY" -> {
                        require(current.equals("UNPAID"), "订单不能重复付款");
                        yield "PAID";
                    }
                    case "SHIP" -> {
                        require(current.equals("PAID"), "需要先付款");
                        yield "SHIPPED";
                    }
                    case "DELIVER" -> {
                        require(
                                current.equals("SHIPPED") && tracking.equals(order.get("tracking")),
                                "发货信息不匹配");
                        yield "DELIVERED";
                    }
                    case "REFUND" -> {
                        require(Set.of("PAID", "DELIVERED").contains(current), "当前状态不能全额退款");
                        require(
                                db.queryForList(
                                                "select id from li_kb_replacement where store_id=?"
                                                        + " and item_sn=? and state='PENDING' for"
                                                        + " update",
                                                store,
                                                item)
                                        .isEmpty(),
                                "请先处理待补寄申请");
                        yield "REFUNDED";
                    }
                    default -> throw new cn.lili.common.exception.ServiceException("未知沙箱事件");
                };
        db.update(
                "insert into"
                    + " li_kb_sandbox_event(store_id,event_id,item_sn,kind,amount_fen,tracking,resulting_state)"
                    + " values(?,?,?,?,?,?,?)",
                store,
                e.eventId,
                item,
                e.kind,
                e.amountFen,
                tracking,
                next);
        db.update(
                "update li_kb_sandbox set state=?,tracking=if(?='SHIP',?,tracking) where store_id=?"
                        + " and item_sn=?",
                next,
                e.kind,
                tracking,
                store,
                item);
        String status =
                switch (next) {
                    case "PAID" -> "PAID";
                    case "SHIPPED" -> "DELIVERED";
                    case "REFUNDED" -> "CANCELLED";
                    default -> "COMPLETED";
                };
        int updated =
                db.update(
                        """
                        update li_order set order_status=?,pay_status=?,update_time=now(3),
                          payment_time=if(?='PAY',now(3),payment_time),
                          logistics_time=if(?='SHIP',now(3),logistics_time),
                          logistics_no=if(?='SHIP',?,logistics_no),
                          complete_time=if(?='DELIVER',now(3),complete_time),
                          deliver_status=case ? when 'PAY' then 'UNDELIVERED' when 'SHIP' then 'DELIVERED'
                            when 'DELIVER' then 'RECEIVED' else deliver_status end
                        where store_id=? and sn=? and create_by='kb-sandbox'
                        """,
                        status,
                        next.equals("REFUNDED") ? "CANCEL" : "PAID",
                        e.kind,
                        e.kind,
                        e.kind,
                        tracking,
                        e.kind,
                        e.kind,
                        store,
                        "LAB-" + item);
        require(updated == 1, "沙箱订单同步失败");
        if (next.equals("REFUNDED"))
            db.update(
                    "update li_order_item set is_refund='ALL_REFUND', refund_price=flow_price where"
                        + " sn=? and order_sn=?",
                    item,
                    "LAB-" + item);
        shop.audit(u, "沙箱" + e.kind, item + " " + e.eventId);
        return data(next);
    }
}
