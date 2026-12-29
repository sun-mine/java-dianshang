package cn.lili.knowledge;

import static cn.lili.knowledge.Shop.*;

import cn.lili.knowledge.Shop.Staff;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@RequiredArgsConstructor
public class Fulfillment {
    private final JdbcTemplate db;
    private final Shop shop;

    public record Draft(int expected, int base, int quota, String evidence) {}

    @Transactional
    public int draft(Staff u, String sku, Draft d) {
        u.allow("editor");
        shop.lockWriter(u);
        shop.own(u.store(), sku);
        require(d.quota >= 0 && d.quota <= 100, "请输入 0 至 100 次");
        String evidence = text(d.evidence, 1024);
        db.update(
                "insert into li_kb_head values(?,?,0,null) on duplicate key update version=version",
                u.store(),
                sku);
        int head =
                db.queryForObject(
                        "select version from li_kb_head where store_id=? and sku_id=? for update",
                        Integer.class,
                        u.store(),
                        sku);
        require(head == d.base, "线上版本已变化，请重新核对");
        if (d.expected == 0) {
            require(
                    db.queryForList(
                                    "select 1 from li_kb_draft where store_id=? and sku_id=?",
                                    u.store(),
                                    sku)
                            .isEmpty(),
                    "草稿已存在，请刷新");
            db.update(
                    "insert into li_kb_draft values (?,?,1,?,?,?)",
                    u.store(),
                    sku,
                    head,
                    d.quota,
                    evidence);
        } else {
            require(
                    db.update(
                                    "update li_kb_draft set"
                                        + " version=version+1,free_limit=?,evidence=?,base_version=?"
                                        + " where store_id=? and sku_id=? and version=?",
                                    d.quota,
                                    evidence,
                                    head,
                                    u.store(),
                                    sku,
                                    d.expected)
                            == 1,
                    "草稿已变化，请刷新");
        }
        shop.audit(u, "保存承诺", sku);
        return d.expected + 1;
    }

    @Transactional
    public String publish(Staff u, String sku, int expected, int base) {
        u.allow();
        shop.own(u.store(), sku);
        String v = "V" + (base + 1);
        require(
                db.update(
                                "update li_kb_head set revision=?,version=version+1 where"
                                        + " store_id=? and sku_id=? and version=?",
                                v,
                                u.store(),
                                sku,
                                base)
                        == 1,
                "线上版本已变化");
        require(
                db.update(
                                """
                                insert into li_kb_promise select store_id,sku_id,?,free_limit,evidence from li_kb_draft
                                where store_id=? and sku_id=? and version=? and base_version=?
                                """,
                                v,
                                u.store(),
                                sku,
                                expected,
                                base)
                        == 1,
                "草稿缺失或已更新");
        db.update("delete from li_kb_draft where store_id=? and sku_id=?", u.store(), sku);
        shop.audit(u, "发布承诺", sku + "/" + v);
        return v;
    }

    @Transactional
    public Map<String, Object> apply(Staff u, String item, String request) {
        u.allow();
        require(request != null && request.matches("[a-zA-Z0-9_-]{1,80}"), "请求号无效");
        var rows =
                db.queryForList(
                        """
                        select o.pay_status,o.order_status,i.is_refund,i.refund_price,i.flow_price,i.promotion_type,i.sku_id,i.sn
                        from li_order_item i join li_order o on o.sn=i.order_sn
                        where i.sn=? and o.store_id=? and i.delete_flag=0 and o.delete_flag=0 for update
                        """,
                        item,
                        u.store());
        require(rows.size() == 1 && item.equals(rows.getFirst().get("sn")), "订单行不可用");
        var order = rows.getFirst();
        var previous =
                db.queryForList(
                        "select id,item_sn,state from li_kb_replacement where store_id=? and"
                                + " request_id=? for update",
                        u.store(),
                        request);
        if (!previous.isEmpty()) {
            require(item.equals(previous.getFirst().get("item_sn")), "请求号已用于其他订单");
            return previous.getFirst();
        }
        require(
                "PAID".equals(order.get("pay_status"))
                        && !"CANCELLED".equals(order.get("order_status"))
                        && !"GIFT".equals(order.get("promotion_type"))
                        && order.get("flow_price") instanceof Number amount
                        && amount.doubleValue() > 0
                        && (order.get("is_refund") == null
                                || "NO_REFUND".equals(order.get("is_refund")))
                        && !(order.get("refund_price") instanceof Number refund
                                && refund.doubleValue() > 0),
                "请核实支付、退款或赠品状态");
        require(
                db.update(
                                """
                                update li_kb_binding b join li_kb_promise p using(store_id,sku_id,revision)
                                set b.used_count=b.used_count+1 where b.store_id=? and b.item_sn=? and b.sku_id=? and b.used_count<p.free_limit
                                """,
                                u.store(),
                                item,
                                order.get("sku_id"))
                        == 1,
                "无可用免费额度");
        db.update(
                "insert into li_kb_replacement(store_id,request_id,item_sn) values (?,?,?)",
                u.store(),
                request,
                item);
        var row =
                db.queryForMap(
                        "select id,item_sn,state from li_kb_replacement where store_id=? and"
                                + " request_id=?",
                        u.store(),
                        request);
        shop.audit(u, "补寄占额", row.get("id"));
        return row;
    }

    @Transactional
    public String transition(Staff u, long id, String next) {
        u.allow();
        require(Set.of("SENT", "CANCELLED").contains(next), "状态无效");
        var rows =
                db.queryForList(
                        "select item_sn,state from li_kb_replacement where store_id=? and id=? for"
                                + " update",
                        u.store(),
                        id);
        require(rows.size() == 1, "补寄单不存在");
        var row = rows.getFirst();
        if (next.equals(row.get("state"))) return next;
        require(
                db.update(
                                "update li_kb_replacement set state=? where store_id=? and id=? and"
                                        + " state='PENDING'",
                                next,
                                u.store(),
                                id)
                        == 1,
                "仅待处理可变更");
        if (next.equals("CANCELLED"))
            require(
                    db.update(
                                    "update li_kb_binding set used_count=used_count-1 where"
                                            + " store_id=? and item_sn=? and used_count>0",
                                    u.store(),
                                    row.get("item_sn"))
                            == 1,
                    "可退次数异常");
        shop.audit(u, next, id);
        return next;
    }
}
