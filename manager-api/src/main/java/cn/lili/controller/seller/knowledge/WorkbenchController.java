package cn.lili.controller.seller.knowledge;

import static cn.lili.common.enums.ResultUtil.data;

import cn.lili.common.vo.ResultMessage;
import cn.lili.knowledge.*;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/store/knowledge")
@ConditionalOnProperty(name = "lili.knowledge.enabled", havingValue = "true")
@RequiredArgsConstructor
public class WorkbenchController {
    private final Shop shop;
    private final JdbcTemplate db;
    private final Fulfillment fulfillment;

    @GetMapping("/overview")
    public ResultMessage<?> overview(@RequestParam(defaultValue = "") String filter) {
        var u = shop.current();
        String s = u.store(), like = "%" + Shop.text("x" + filter, 100).substring(1) + "%";
        var out = new LinkedHashMap<String, Object>();
        out.put("me", u);
        out.put(
                "items",
                db.queryForList(
                        """
                        select i.sn,i.order_sn,i.goods_name,i.sku_id,o.pay_status,o.order_status,b.revision,b.used_count,p.free_limit
                        from li_order_item i join li_order o on o.sn=i.order_sn
                        left join li_kb_binding b on b.store_id=o.store_id and b.item_sn=i.sn and b.sku_id=i.sku_id
                        left join li_kb_promise p on p.store_id=b.store_id and p.sku_id=b.sku_id and p.revision=b.revision
                        where o.store_id=? and o.delete_flag=0 and i.delete_flag=0 and (i.sn like ? or i.order_sn like ? or i.goods_name like ?)
                        order by o.create_time desc,i.sn limit 60
                        """,
                        s,
                        like,
                        like,
                        like));
        out.put(
                "products",
                db.queryForList(
                        """
                        select cast(g.id as char) sku,g.goods_name,g.quantity,g.market_enable,coalesce(h.version,0) base,h.revision,
                        p.free_limit,p.evidence,d.version draft,d.free_limit quota,d.evidence draftText
                        from li_goods_sku g left join li_kb_head h on h.store_id=g.store_id and h.sku_id=cast(g.id as char character set utf8mb4) collate utf8mb4_bin
                        left join li_kb_promise p on p.store_id=h.store_id and p.sku_id=h.sku_id and p.revision=h.revision
                        left join li_kb_draft d on d.store_id=h.store_id and d.sku_id=h.sku_id
                        where g.store_id=? and g.delete_flag=0 and (g.goods_name like ? or g.id like ?) order by g.id limit 100
                        """,
                        s,
                        like,
                        like));
        out.put(
                "applications",
                db.queryForList(
                        "select id,item_sn,state,created_at from li_kb_replacement where store_id=?"
                            + " order by id desc limit 40",
                        s));
        out.put(
                "events",
                db.queryForList(
                        "select actor,action,ref,created_at from li_kb_audit where store_id=? order"
                            + " by id desc limit 50",
                        s));
        out.put(
                "jobs",
                db.queryForList(
                        "select id,sku,title,kind,state,attempt,epoch,error from li_kb_job where"
                            + " store_id=? order by id desc limit 100",
                        s));
        out.put(
                "feedback",
                db.queryForList(
                        "select id,question,reason,resolved+0 resolved from li_kb_feedback where"
                            + " store_id=? order by id desc limit 60",
                        s));
        out.put(
                "docs",
                db.queryForList(
                        """
                        select d.*,r.status,r.author,r.body from li_kb_doc d join li_kb_revision r on r.doc_id=d.id and r.rev=d.version
                        where d.store_id=? order by d.id desc limit 100
                        """,
                        s));
        return data(out);
    }

    @PostMapping("/promises/{sku}/draft")
    public ResultMessage<?> draft(@PathVariable String sku, @RequestBody Fulfillment.Draft draft) {
        return data(fulfillment.draft(shop.current(), sku, draft));
    }

    @PostMapping("/promises/{sku}/publish")
    public ResultMessage<?> publish(
            @PathVariable String sku, @RequestParam int expected, @RequestParam int base) {
        return data(fulfillment.publish(shop.current(), sku, expected, base));
    }

    @PostMapping("/items/{item}/replacements")
    public ResultMessage<?> apply(@PathVariable String item, @RequestParam String requestId) {
        return data(fulfillment.apply(shop.current(), item, requestId));
    }

    @PostMapping("/replacements/{id}/{next}")
    public ResultMessage<?> transition(@PathVariable long id, @PathVariable String next) {
        return data(fulfillment.transition(shop.current(), id, next));
    }
}
