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
public class KnowledgeLibrary {
    private final JdbcTemplate db;
    private final Shop shop;
    private final SearchEngine engine;

    public record Draft(
            String title,
            String sku,
            String scope,
            String visibility,
            String body,
            int expected,
            Integer docId) {
        public Draft(
                String title,
                String sku,
                String scope,
                String visibility,
                String body,
                int expected) {
            this(title, sku, scope, visibility, body, expected, null);
        }
    }

    public record Evidence(
            int doc, int revision, int chunk, String title, String content, int start, int end) {}

    public record Results(List<Evidence> hits, boolean degraded) {}

    record Fragment(String content, int start, int end) {}

    /** Indices point into the saved revision body, including original newline lengths. */
    static List<Fragment> fragments(String body) {
        var parts = new ArrayList<Fragment>();
        var lines =
                java.util.regex.Pattern.compile("[^\\r\\n\\u000B\\f\\u0085\\u2028\\u2029]+")
                        .matcher(body);
        while (lines.find()) {
            String line = lines.group();
            int start = lines.start() + line.length() - line.stripLeading().length();
            int end = lines.start() + line.stripTrailing().length();
            while (start < end) {
                int next = Math.min(end, start + 450);
                if (next < end && Character.isHighSurrogate(body.charAt(next - 1))) next--;
                parts.add(new Fragment(body.substring(start, next), start, next));
                start = next;
            }
        }
        return parts;
    }

    private static Evidence evidence(java.sql.ResultSet r) throws java.sql.SQLException {
        int seq = r.getInt("seq");
        String content = r.getString("content");
        Integer start = r.getObject("body_start", Integer.class),
                end = r.getObject("body_end", Integer.class);
        if (start == null || end == null) {
            // Before migration 006 the revision and sequence are the only source of offsets.
            var parts = fragments(r.getString("legacy_body"));
            require(
                    seq >= 0 && seq < parts.size() && parts.get(seq).content().equals(content),
                    "原文位置异常，需复核");
            start = parts.get(seq).start();
            end = parts.get(seq).end();
        }
        return new Evidence(
                r.getInt("id"), r.getInt("live"), seq, r.getString("title"), content, start, end);
    }

    private String target(String store, String sku, String scope) {
        if ("STORE".equals(scope)) return "*";
        shop.own(store, sku);
        return switch (scope) {
            case "SKU" -> sku;
            case "CATEGORY", "PRODUCT" -> {
                String field = scope.equals("PRODUCT") ? "goods_id" : "category_path";
                String key =
                        db.queryForObject(
                                "select " + field + " from li_goods_sku where id=? and store_id=?",
                                String.class,
                                sku,
                                store);
                yield text(key, 64);
            }
            default -> throw new IllegalArgumentException("不支持的适用范围");
        };
    }

    @Transactional
    public int draft(Staff u, Draft d) {
        u.allow("editor");
        shop.lockWriter(u);
        String key = target(u.store(), d.sku, d.scope);
        String title = text(d.title, 140);
        String body = text(d.body, 48000);
        require(Set.of("PUBLIC", "INTERNAL").contains(d.visibility), "可见范围无效");
        db.update(
                """
                insert into li_kb_doc(store_id,sku,title,scope,visibility) values(?,?,?,?,?)
                on duplicate key update id=id
                """,
                u.store(),
                key,
                title,
                d.scope,
                d.visibility);
        var row =
                db.queryForMap(
                        "select * from li_kb_doc where store_id=? and sku=? and title=? and scope=?"
                                + " for update",
                        u.store(),
                        key,
                        title,
                        d.scope);
        int id = (int) row.get("id");
        require(d.docId == null || d.docId == id, "适用范围已变化，不能把本次修订保存到另一篇资料");
        require(d.visibility.equals(row.get("visibility")), "更改可见范围需新建文档");
        require((int) row.get("version") == d.expected, "文档已存在或版本冲突，请从列表编辑");
        db.update("update li_kb_doc set version=version+1 where id=?", id);
        db.update(
                "insert into li_kb_revision(doc_id,rev,body,author) values(?,?,?,?)",
                id,
                d.expected + 1,
                body,
                u.id());
        shop.audit(u, "保存资料", id + "/" + (d.expected + 1));
        return id;
    }

    @Transactional
    public void publish(Staff u, int doc, int rev) {
        u.allow();
        var rows =
                db.queryForList(
                        """
                        select r.body,d.scope,d.sku from li_kb_doc d join li_kb_revision r on r.doc_id=d.id and d.version=r.rev
                        where d.store_id=? and d.id=? and d.version=? and r.status='DRAFT' for update
                        """,
                        u.store(),
                        doc,
                        rev);
        require(rows.size() == 1, "未找到待审版本");
        var parts = fragments(rows.getFirst().get("body").toString());
        require(!parts.isEmpty() && parts.size() <= 160, "请将文档拆分为 1～160 段");
        for (int i = 0; i < parts.size(); i++) {
            var part = parts.get(i);
            db.update(
                    "insert into li_kb_chunk(doc_id,rev,seq,content,body_start,body_end)"
                            + " values(?,?,?,?,?,?)",
                    doc,
                    rev,
                    i,
                    part.content(),
                    part.start(),
                    part.end());
        }
        db.update("update li_kb_revision set status='INDEXING' where doc_id=? and rev=?", doc, rev);
        db.update(
                """
                insert into li_kb_job(store_id,digest,title,sku,kind,actor,max_attempts)
                values(?,sha2(?,256),?,?,'INDEX',?,coalesce((select max_attempts from li_kb_settings where store_id=?),3))
                """,
                u.store(),
                "index:" + doc + "_" + rev,
                doc + "_" + rev,
                rows.getFirst().get("sku"),
                u.id(),
                u.store());
        shop.audit(u, "审核通过", doc + "/" + rev);
    }

    /** 必须在任务代次已校验的事务中切换指针。旧任务没有权力覆盖新版本。 */
    public void indexed(String store, int doc, int rev) {
        int n =
                db.update(
                        """
                        update li_kb_doc d join li_kb_revision r on r.doc_id=d.id and r.rev=d.version
                        set d.live=r.rev,r.status='LIVE'
                        where d.store_id=? and d.id=? and d.version=? and r.status='INDEXING'
                        """,
                        store,
                        doc,
                        rev);
        if (n == 0) {
            db.update(
                    "update li_kb_revision set status='STALE' where doc_id=? and rev=? and"
                            + " status='INDEXING'",
                    doc,
                    rev);
            return;
        }
        db.update(
                "update li_kb_revision set status='ARCHIVED' where doc_id=? and rev<>? and"
                        + " status='LIVE'",
                doc,
                rev);
        db.update(
                "delete from li_kb_link where store_id=? and object_id like ?",
                store,
                "DOC:" + doc + ":%");
        db.update(
                "insert into li_kb_link select"
                    + " store_id,concat(scope,':',sku),'HAS_DOCUMENT',concat('DOC:',id,':',live)"
                    + " from li_kb_doc where id=?",
                doc);
    }

    @Transactional
    public void withdraw(Staff u, int id, int version) {
        u.allow();
        require(
                db.update(
                                "update li_kb_doc set live=null,version=version where store_id=?"
                                        + " and id=? and version=? and live is not null",
                                u.store(),
                                id,
                                version)
                        == 1,
                "版本已变化");
        db.update(
                "update li_kb_revision set status='WITHDRAWN' where doc_id=? and status in"
                        + " ('LIVE','INDEXING')",
                id);
        db.update(
                "delete from li_kb_link where store_id=? and object_id like ?",
                u.store(),
                "DOC:" + id + ":%");
        shop.audit(u, "撤回资料", id);
    }

    private static final String AUTH =
            """
            from li_kb_doc d join li_goods_sku g on g.store_id=d.store_id and g.id=? and g.delete_flag=0
            where d.store_id=? and d.live is not null and (d.visibility='PUBLIC' or ?=1)
              and (d.scope='STORE' or (d.scope='SKU' and d.sku=cast(g.id as char character set utf8mb4) collate utf8mb4_bin)
              or (d.scope='PRODUCT' and d.sku=g.goods_id) or (d.scope='CATEGORY' and d.sku=g.category_path))
            """;

    public Results search(Staff u, String sku, String question, String mode, boolean internal) {
        question = text(question, 400);
        shop.own(u.store(), sku);
        var versions =
                db.queryForList(
                        "select concat(d.id,'_',d.live) " + AUTH,
                        String.class,
                        sku,
                        u.store(),
                        internal ? 1 : 0);
        var ranking = engine.rank(u.store(), versions, question, mode);
        List<Evidence> hits = new ArrayList<>();
        for (String key : ranking.keys()) {
            String[] k = key.split("_");
            if (k.length != 3) continue;
            var list =
                    db.query(
                            """
                            select d.id,d.live,c.seq,d.title,c.content,c.body_start,c.body_end,
                            case when c.body_start is null or c.body_end is null then r.body end legacy_body
                            from (select d.*
                            """
                                    + AUTH
                                    + """
                                    and d.id=? and d.live=?) d join li_kb_chunk c on c.doc_id=d.id and c.rev=d.live and c.seq=? join li_kb_revision r on r.doc_id=d.id and r.rev=d.live
                                    """,
                            (r, i) -> evidence(r),
                            sku,
                            u.store(),
                            internal ? 1 : 0,
                            k[0],
                            k[1],
                            k[2]);
            hits.addAll(list);
        }
        return new Results(hits, ranking.degraded());
    }

    public boolean stillLive(Staff u, Evidence e) {
        return !db.queryForList(
                        "select id from li_kb_doc where id=? and live=? and visibility='PUBLIC' and"
                                + " store_id=?",
                        e.doc,
                        e.revision,
                        u.store())
                .isEmpty();
    }
}
