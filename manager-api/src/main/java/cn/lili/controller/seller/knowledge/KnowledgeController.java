package cn.lili.controller.seller.knowledge;

import static cn.lili.common.enums.ResultUtil.data;
import static cn.lili.knowledge.Shop.*;

import cn.lili.common.vo.ResultMessage;
import cn.lili.knowledge.*;
import cn.lili.modules.knowledge.PromiseService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.*;

@RestController
@RequestMapping("/store/knowledge")
@ConditionalOnProperty(name = "lili.knowledge.enabled", havingValue = "true")
@RequiredArgsConstructor
public class KnowledgeController {
    private final KnowledgeLibrary library;
    private final ImportWorker jobs;
    private final Shop shop;
    private final JdbcTemplate db;
    private final SearchEngine engine;
    private final PromiseService promises;
    private final Traffic traffic;

    @PostMapping("/imports")
    public ResultMessage<?> upload(@RequestParam String sku, @RequestPart MultipartFile file)
            throws IOException {
        var u = shop.current();
        u.allow("editor");
        traffic.check(u.store(), "upload", 12);
        return data(jobs.upload(u, sku, file));
    }

    /** Cursor is the last returned id. Newer jobs cannot shift rows on subsequent pages. */
    @GetMapping("/jobs")
    public ResultMessage<?> listJobs(@RequestParam Map<String, String> query) {
        var u = shop.current();
        long before, batch;
        int size;
        try {
            before = Long.parseLong(query.getOrDefault("before", "0"));
            batch = Long.parseLong(query.getOrDefault("batch", "0"));
            size = Integer.parseInt(query.getOrDefault("size", "20"));
        } catch (NumberFormatException invalid) {
            throw new cn.lili.common.exception.ServiceException("分页参数无效");
        }
        String filter = query.getOrDefault("failed", "false");
        require(Set.of("true", "false").contains(filter), "失败状态无效");
        boolean failed = Boolean.parseBoolean(filter);
        require(before >= 0 && batch >= 0 && size >= 1 && size <= 100, "分页参数无效");
        var output = new LinkedHashMap<String, Object>();
        var params = new ArrayList<Object>();
        params.add(u.store());
        String where = " where store_id=?";
        if (batch > 0) {
            var parent =
                    db.queryForList(
                            "select id,title,state from li_kb_job where store_id=? and id=? and"
                                    + " kind='XLSX'",
                            u.store(),
                            batch);
            require(parent.size() == 1, "批次不存在或不可见");
            output.put("parent", parent.getFirst());
            where += " and batch_id=?";
            params.add(batch);
        }
        output.put(
                "summary",
                db.queryForMap(
                        """
                        select count(*) total,count(case when state='DONE' then 1 end) completed,
                        count(case when state='FAILED' then 1 end) failed,
                        count(case when state not in ('DONE','FAILED') then 1 end) pending
                        from li_kb_job
                        """
                                + where,
                        params.toArray()));
        if (failed) where += " and state='FAILED'";
        if (before > 0) {
            where += " and id<?";
            params.add(before);
        }
        params.add(size + 1);
        var rows =
                db.queryForList(
                        """
                        select id,sku,title,kind,state,attempt,epoch,error,batch_id,sheet_row,created_at
                        from li_kb_job
                        """
                                + where
                                + " order by id desc limit ?",
                        params.toArray());
        int count = Math.min(size, rows.size());
        output.put("rows", rows.subList(0, count));
        output.put("next", rows.size() > size ? rows.get(size - 1).get("id") : null);
        return data(output);
    }

    @GetMapping("/jobs/{id}/original")
    @org.springframework.transaction.annotation.Transactional
    public org.springframework.http.ResponseEntity<byte[]> original(@PathVariable long id) {
        var u = shop.current();
        u.allow("editor");
        shop.lockWriter(u);
        var rows =
                db.queryForList(
                        """
                        select payload,kind from li_kb_job where store_id=? and id=? and kind in ('PDF','TXT','XLSX')
                        and payload is not null and batch_id is null
                        """,
                        u.store(),
                        id);
        require(rows.size() == 1, "原件不可用");
        var row = rows.getFirst();
        shop.audit(u, "下载原件", Long.toString(id));
        return org.springframework.http.ResponseEntity.ok()
                .header("Cache-Control", "private, no-store")
                .header(
                        "Content-Disposition",
                        "attachment; filename=source-"
                                + id
                                + "."
                                + row.get("kind").toString().toLowerCase(Locale.ROOT))
                .header("X-Content-Type-Options", "nosniff")
                .contentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM)
                .body((byte[]) row.get("payload"));
    }

    @GetMapping("/jobs/{id}")
    public ResultMessage<?> job(@PathVariable long id) {
        return data(
                db.queryForList(
                        "select id,title,state,attempt,epoch,error from li_kb_job where id=? and"
                                + " store_id=?",
                        id,
                        shop.current().store()));
    }

    @org.springframework.transaction.annotation.Transactional
    @PostMapping("/jobs/{id}/retry")
    public ResultMessage<?> retry(@PathVariable long id) {
        var u = shop.current();
        u.allow("editor");
        shop.lockWriter(u);
        int n =
                db.update(
                        """
                        update li_kb_job set attempt=0,state='READY',due=now(3),error=null,
                        actor=if(kind='INDEX',actor,?),max_attempts=coalesce((select max_attempts from li_kb_settings where store_id=?),3)
                        where store_id=? and id=? and state='FAILED' and (kind<>'INDEX' or ?='owner')
                        """,
                        u.id(),
                        u.store(),
                        u.store(),
                        id,
                        u.role());
        require(n == 1, "仅可重试失败任务，索引任务需店长操作");
        shop.audit(u, "重试任务", id);
        return data(id);
    }

    @PostMapping("/documents")
    public ResultMessage<?> draft(@RequestBody KnowledgeLibrary.Draft input) {
        return data(library.draft(shop.current(), input));
    }

    @PostMapping("/documents/{doc}/publish")
    public ResultMessage<?> publish(@PathVariable int doc, @RequestParam int version) {
        library.publish(shop.current(), doc, version);
        return data(doc);
    }

    @PostMapping("/documents/{doc}/withdraw")
    public ResultMessage<?> withdraw(@PathVariable int doc, @RequestParam int version) {
        library.withdraw(shop.current(), doc, version);
        return data(doc);
    }

    @GetMapping("/documents/{doc}/history")
    public ResultMessage<?> history(@PathVariable int doc) {
        return data(
                db.queryForList(
                        """
                        select r.* from li_kb_revision r join li_kb_doc d on d.id=r.doc_id
                        where d.store_id=? and d.id=? order by r.rev desc
                        """,
                        shop.current().store(),
                        doc));
    }

    @PostMapping("/feedback/{id}/resolve")
    public ResultMessage<?> resolve(@PathVariable int id) {
        var u = shop.current();
        u.allow("editor");
        require(
                db.update(
                                "update li_kb_feedback set resolved=1 where id=? and store_id=? and"
                                        + " resolved=0",
                                id,
                                u.store())
                        == 1,
                "请刷新");
        return data(id);
    }

    @GetMapping("/graph/{item}")
    public ResultMessage<?> graph(@PathVariable String item) {
        var u = shop.current();
        var rows =
                db.queryForList(
                        """
                        select i.sn,i.sku_id,i.goods_id,b.revision,p.evidence,g.category_path
                        from li_order_item i join li_order o on i.order_sn=o.sn
                        left join li_goods_sku g on g.store_id=o.store_id and g.id=i.sku_id
                        left join li_kb_binding b on b.store_id=o.store_id and b.item_sn=i.sn and b.sku_id=i.sku_id
                        left join li_kb_promise p on p.store_id=b.store_id and p.sku_id=b.sku_id and p.revision=b.revision
                        where o.store_id=? and i.sn=? and o.delete_flag=0 and i.delete_flag=0
                        """,
                        u.store(),
                        item);
        require(rows.size() == 1, "订单不可见");
        var r = rows.getFirst();
        return data(
                Map.of(
                        "order",
                        r,
                        "links",
                        db.queryForList(
                                """
                                select subject,predicate,object_id from li_kb_link where store_id=? and subject in (?,?,?,?)
                                """,
                                u.store(),
                                "SKU:" + r.get("sku_id"),
                                "PRODUCT:" + r.get("goods_id"),
                                "CATEGORY:" + r.get("category_path"),
                                "STORE:*")));
    }

    public record Question(String sku, String item, String question, String mode) {}

    @PostMapping("/search")
    public ResultMessage<?> search(@RequestBody Question q) {
        var u = shop.current();
        traffic.check(u.store(), "search", 300);
        return data(library.search(u, q.sku, q.question, q.mode == null ? "hybrid" : q.mode, true));
    }

    @PostMapping("/assist")
    public ResultMessage<?> assist(@RequestBody Question q) {
        var u = shop.current();
        String question = text(q.question, 400);
        traffic.check(u.store(), "assist", 20);
        String sku = q.sku;
        var tools = new ArrayList<String>();
        if (q.item != null && !q.item.isBlank()) {
            tools.add("getOrderItem");
            var lines =
                    db.queryForList(
                            """
                            select i.sku_id from li_order_item i join li_order o on i.order_sn=o.sn
                            where o.store_id=? and i.sn=? and o.delete_flag=0 and i.delete_flag=0
                            """,
                            String.class,
                            u.store(),
                            q.item);
            require(lines.size() == 1, "订单不可见");
            sku = lines.getFirst();
        }
        if (question.matches("(?s).*(退款|退货|换货|赔偿|赔付|理赔|索赔|维修|保修|质保|责任|负责|运费|邮费|报销).*")) {
            return manual(u, question, "涉及售后责任或费用，请人工核实", tools);
        }
        if (question.matches("(?s).*(补寄|免费|费用|权益).*")) {
            if (!tools.isEmpty()
                    && question.matches("(?s).*(补寄|杯盖).*")
                    && !question.matches("(?s).*(吸管|刷子|杯体|密封圈|配件|杯身).*")) {
                tools.add("checkReplacement");
                var a = promises.check(u.store(), q.item).orElse(null);
                if (a != null && a.revision() != null) {
                    String result =
                            switch (a.decision()) {
                                case FREE ->
                                        "按购买时的承诺，剩余免费补寄次数为 " + a.remaining() + " 次，提交时需核实订单状态。";
                                case EXHAUSTED -> "这笔订单的免费补寄次数已用完。";
                                default -> "该订单适用付费补寄。";
                            };
                    return data(
                            Map.of(
                                    "answer",
                                    result,
                                    "citation",
                                    a,
                                    "tools",
                                    tools,
                                    "source",
                                    "ORDER"));
                }
            }
            return manual(u, question, "请提供有效订单并人工核实权益", tools);
        }
        tools.add("searchKnowledge");
        try {
            var evidence = library.search(u, sku, question, "hybrid", false).hits();
            if (!evidence.isEmpty()) {
                tools.add("selectEvidence");
                int n =
                        engine.select(
                                question,
                                evidence.stream().map(e -> e.title() + " " + e.content()).toList());
                if (n > 0 && n <= evidence.size()) {
                    var e = evidence.get(n - 1);
                    if (library.stillLive(u, e))
                        return data(
                                Map.of(
                                        "answer",
                                        "您好，根据《" + e.title() + "》，" + e.content(),
                                        "citation",
                                        e,
                                        "tools",
                                        tools,
                                        "source",
                                        "RAG"));
                }
            }
        } catch (RuntimeException ex) {
            return manual(u, question, "检索或模型暂不可用", tools);
        }
        return manual(u, question, "缺少可靠公开证据", tools);
    }

    private ResultMessage<?> manual(Staff user, String q, String reason, List<String> tools) {
        db.update(
                "insert into li_kb_feedback(store_id,question,reason) values(?,?,?)",
                user.store(),
                q,
                reason);
        return data(Map.of("answer", reason + "，已转人工复核。", "tools", tools, "source", "MANUAL"));
    }
}
