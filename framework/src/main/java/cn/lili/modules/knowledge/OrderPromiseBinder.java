package cn.lili.modules.knowledge;

import cn.lili.modules.order.order.event.TradeIntoDbEvent;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 在原订单事务内绑定已持久化的实际订单行（VO 的行号可能重新生成）。 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "lili.knowledge.enabled", havingValue = "true")
public class OrderPromiseBinder {
    private final JdbcTemplate db;

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void onOrder(TradeIntoDbEvent event) {
        event.getTradeDTO().getOrderVO().forEach(order -> bind(order.getStoreId(), order.getSn()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void bind(String store, String order) {
        db.update(
                """
                INSERT INTO li_kb_binding(store_id,item_sn,sku_id,revision)
                SELECT o.store_id,i.sn,i.sku_id,h.revision FROM li_order o JOIN li_order_item i ON o.sn=i.order_sn
                JOIN li_kb_head h ON h.store_id=o.store_id AND h.sku_id=i.sku_id
                WHERE o.store_id=? AND o.sn=? AND o.delete_flag=0 AND i.delete_flag=0
                AND h.revision IS NOT NULL AND coalesce(i.promotion_type,'')<>'GIFT'
                ON DUPLICATE KEY UPDATE revision=li_kb_binding.revision
                """,
                store,
                order);
    }
}
