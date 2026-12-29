package cn.lili.knowledge;

import cn.lili.common.exception.ServiceException;
import cn.lili.common.security.context.UserContext;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
@RequiredArgsConstructor
public class Shop {
    private final JdbcTemplate db;

    public record Staff(String store, String id, String role, String name) {
        public void allow(String... roles) {
            require("owner".equals(role) || Arrays.asList(roles).contains(role), "无此操作权限");
        }
    }

    public Staff current() {
        var user = UserContext.requireStoreUser();
        String store = UserContext.requireNonBlankStoreId();
        var roles =
                db.queryForList(
                        "select role from li_kb_staff where store_id=? and member_id=?",
                        String.class,
                        store,
                        user.getId());
        String role =
                Boolean.TRUE.equals(user.getIsSuper())
                        ? "owner"
                        : roles.stream().findFirst().orElse("none");
        require(!"none".equals(role), "未分配工作台角色");
        return new Staff(store, user.getId(), role, user.getStoreName());
    }

    public static void require(boolean value, String error) {
        if (!value) throw new ServiceException(error);
    }

    public static String text(String value, int length) {
        require(value != null && !value.isBlank() && value.length() <= length, "内容为空或过长");
        return value.strip();
    }

    public static String sku(String value) {
        require(value != null && value.matches("[1-9][0-9]{0,18}"), "SKU 格式错误");
        return value;
    }

    public void own(String store, String id) {
        require(
                !db.queryForList(
                                "select id from li_goods_sku where store_id=? and id=? and"
                                        + " delete_flag=0",
                                store,
                                sku(id))
                        .isEmpty(),
                "商品不可用");
    }

    /** Serialize write admission with revocation; called from an active transaction. */
    public void lockWriter(Staff u) {
        if ("system".equals(u.id())) return;
        var roles =
                db.queryForList(
                        """
                        select if(c.is_super=1,'owner',s.role) from li_clerk c
                        left join li_kb_staff s on c.store_id=s.store_id and c.member_id=s.member_id
                        where c.store_id=? and c.member_id=? and c.delete_flag=0 and c.status=1 for share
                        """,
                        String.class,
                        u.store(),
                        u.id());
        require(roles.stream().anyMatch(x -> "editor".equals(x) || "owner".equals(x)), "编辑权限已撤销");
    }

    public void audit(Staff u, String action, Object ref) {
        db.update(
                "insert into li_kb_audit(store_id,actor,action,ref) values (?,?,?,?)",
                u.store(),
                u.id(),
                action,
                ref.toString());
    }
}
