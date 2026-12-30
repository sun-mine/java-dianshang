package cn.lili.controller.seller.knowledge;

import static cn.lili.common.enums.ResultUtil.data;
import static cn.lili.knowledge.Shop.*;

import cn.lili.common.vo.ResultMessage;
import cn.lili.knowledge.Shop;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/store/knowledge")
@ConditionalOnProperty(name = "lili.knowledge.enabled", havingValue = "true")
@RequiredArgsConstructor
public class OperationsController {
    private final Shop shop;
    private final JdbcTemplate db;

    public record Settings(int version, int upload, int search, int assist, int attempts) {}

    public record Grant(String member, String expected, String role) {}

    private static final Set<String> GRANTS = Set.of("editor", "agent", "none");

    @GetMapping("/operations")
    public ResultMessage<?> overview() {
        var u = shop.current();
        u.allow();
        var settings =
                db.query(
                        "select * from li_kb_settings where store_id=?",
                        (r, i) ->
                                new Settings(
                                        r.getInt("version"),
                                        r.getInt("upload_rate"),
                                        r.getInt("search_rate"),
                                        r.getInt("assist_rate"),
                                        r.getInt("max_attempts")),
                        u.store());
        var staff =
                db.queryForList(
                        """
                        select cast(c.member_id as char) as `member`,c.clerk_name as `name`,coalesce(s.role,'none') as `role`
                        from li_clerk c left join li_kb_staff s on s.store_id=c.store_id and s.member_id=c.member_id
                        where c.store_id=? and c.status=1 and c.delete_flag=0 and c.is_super=0 and c.shopkeeper=0 and c.member_id<>?
                        and (s.role is null or s.role<>'owner') order by c.id
                        """,
                        u.store(),
                        u.id());
        return data(
                Map.of(
                        "settings",
                        settings.isEmpty() ? new Settings(0, 12, 300, 20, 3) : settings.getFirst(),
                        "staff",
                        staff));
    }

    @PostMapping("/operations/settings")
    @Transactional
    public ResultMessage<?> save(@RequestBody Settings s) {
        var u = shop.current();
        u.allow();
        require(
                s.upload >= 1
                        && s.upload <= 60
                        && s.search >= 1
                        && s.search <= 600
                        && s.assist >= 1
                        && s.assist <= 60
                        && s.attempts >= 1
                        && s.attempts <= 5,
                "配置值越界");
        db.update(
                "insert into li_kb_settings(store_id) values(?) on duplicate key update"
                    + " version=version",
                u.store());
        require(
                db.update(
                                """
                                update li_kb_settings set version=version+1,upload_rate=?,search_rate=?,assist_rate=?,max_attempts=?
                                where store_id=? and version=?
                                """,
                                s.upload,
                                s.search,
                                s.assist,
                                s.attempts,
                                u.store(),
                                s.version)
                        == 1,
                "配置已变化，请刷新");
        shop.audit(u, "更新运营配置", s);
        return data(s.version + 1);
    }

    @PostMapping("/operations/role")
    @Transactional
    public ResultMessage<?> grant(@RequestBody Grant g) {
        var u = shop.current();
        u.allow();
        require(
                g.member != null
                        && g.member.matches("[1-9][0-9]{0,18}")
                        && !g.member.equals(u.id())
                        && g.role != null
                        && g.expected != null
                        && GRANTS.contains(g.role)
                        && GRANTS.contains(g.expected)
                        && !g.role.equals(g.expected),
                "不支持此角色变更");
        require(
                db.queryForList(
                                        """
                                        select id from li_clerk where store_id=? and member_id=? and is_super=0 and shopkeeper=0
                                        and status=1 and delete_flag=0 for update
                                        """,
                                        u.store(),
                                        g.member)
                                .size()
                        == 1,
                "员工不可用");
        var roles =
                db.queryForList(
                        "select role from li_kb_staff where store_id=? and member_id=? for update",
                        String.class,
                        u.store(),
                        g.member);
        require(g.expected.equals(roles.isEmpty() ? "none" : roles.getFirst()), "授权记录已变化");
        if (g.role.equals("none"))
            db.update(
                    "delete from li_kb_staff where store_id=? and member_id=?",
                    u.store(),
                    g.member);
        else
            db.update(
                    "insert into li_kb_staff values(?,?,?) on duplicate key update role=?",
                    u.store(),
                    g.member,
                    g.role,
                    g.role);
        int stopped = 0;
        if (g.expected.equals("editor")) {
            stopped =
                    db.update(
                            """
                            update li_kb_job set state='FAILED',epoch=epoch+1,error='上传人已撤权，需重新审核后手动重试'
                            where store_id=? and actor=? and state in ('QUEUED','READY','RUNNING') and kind<>'INDEX'
                            """,
                            u.store(),
                            g.member);
        }
        shop.audit(u, "变更工作台权限", g.member + " " + g.expected + "→" + g.role + " 停止 " + stopped);
        return data(stopped);
    }

    private record Area(String fields, String table, String search) {}

    // Only these constant SQL fragments are used for the projections and filters.
    private static final Map<String, Area> AREAS =
            Map.of(
                    "products",
                            new Area(
                                    "t.goods_name title,t.market_enable detail",
                                    "li_goods_sku t",
                                    "t.delete_flag=0 and concat_ws(' ',t.goods_name,t.id,t.sn)"),
                    "docs",
                            new Area(
                                    "t.title,concat(t.scope,' ',t.sku,' · V',t.version,'"
                                        + " ',r.status) detail",
                                    "li_kb_doc t join li_kb_revision r on r.doc_id=t.id and"
                                        + " r.rev=t.version",
                                    "concat_ws(' ',t.title,t.sku,r.status)"),
                    "events",
                            new Area(
                                    "t.action title,concat_ws(' · ',t.ref,t.actor,t.created_at)"
                                        + " detail",
                                    "li_kb_audit t",
                                    "concat_ws(' ',t.actor,t.action,t.ref)"),
                    "feedback",
                            new Area(
                                    "t.question title,concat(t.reason,if(t.resolved,' · 已处理',' ·"
                                        + " 待处理')) detail,t.resolved+0 resolved",
                                    "li_kb_feedback t",
                                    "concat_ws(' ',t.question,t.reason)"),
                    "applications",
                            new Area(
                                    "t.item_sn title,concat_ws(' · ',t.state,t.created_at)"
                                        + " detail,t.state",
                                    "li_kb_replacement t",
                                    "concat_ws(' ',t.item_sn,t.id,t.state)"),
                    "orders",
                            new Area(
                                    "t.sn title,concat_ws(' ·"
                                        + " ',t.order_status,t.pay_status,t.create_time) detail",
                                    "li_order t",
                                    "t.delete_flag=0 and concat_ws('"
                                        + " ',t.sn,t.trade_sn,t.order_status)"));

    @GetMapping("/history/{area}")
    public ResultMessage<?> history(
            @PathVariable String area, @RequestParam Map<String, String> params) {
        var u = shop.current();
        var a = AREAS.get(area);
        var cursor = params.getOrDefault("before", "0");
        var keyword = params.getOrDefault("q", "").strip();
        require(a != null && cursor.matches("[0-9]{1,20}") && keyword.length() <= 100, "无效查询");
        String pattern =
                "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        var rows =
                db.queryForList(
                        "select cast(t.id as char) id,"
                                + a.fields
                                + " from "
                                + a.table
                                + " where t.store_id=? and ("
                                + a.search
                                + " like ? escape '!') and (?='0' or t.id<cast(? as unsigned))"
                                + " order by t.id desc limit 21",
                        u.store(),
                        pattern,
                        cursor,
                        cursor);
        return data(
                Map.of(
                        "rows",
                        rows.subList(0, Math.min(rows.size(), 20)),
                        "next",
                        rows.size() > 20 ? rows.get(19).get("id") : ""));
    }

    @GetMapping("/target/{skuId}")
    public ResultMessage<?> target(@PathVariable String skuId) {
        var u = shop.current();
        shop.own(u.store(), skuId);
        return data(
                db.queryForMap(
                        "select cast(id as char) sku,goods_name,goods_id product,category_path"
                            + " category from li_goods_sku where store_id=? and id=? and"
                            + " delete_flag=0",
                        u.store(),
                        skuId));
    }
}
