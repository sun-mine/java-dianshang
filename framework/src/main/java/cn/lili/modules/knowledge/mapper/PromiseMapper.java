package cn.lili.modules.knowledge.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 店铺归属取自真实订单。外连接保留尚未绑定承诺的本店历史订单。 */
public interface PromiseMapper {

    record Item(String skuId, String revision, Integer usedCount) {}

    record Promise(
            String storeId, String skuId, String revision, Integer freeLimit, String evidence) {}

    @Select(
            """
            SELECT i.sku_id AS skuId, b.revision, b.used_count AS usedCount
            FROM li_order_item i
            JOIN li_order o ON o.sn = i.order_sn AND o.delete_flag = 0
            LEFT JOIN li_kb_binding b ON b.store_id = o.store_id
              AND b.item_sn = i.sn AND b.sku_id = i.sku_id
            WHERE o.store_id = #{storeId} AND i.sn = #{itemSn} AND i.delete_flag = 0
            """)
    Item findItem(@Param("storeId") String storeId, @Param("itemSn") String itemSn);

    @Select(
            """
            SELECT store_id AS storeId, sku_id AS skuId, revision, free_limit AS freeLimit, evidence
            FROM li_kb_promise
            WHERE store_id = #{storeId} AND sku_id = #{skuId} AND revision = #{revision}
            """)
    Promise findPromise(
            @Param("storeId") String storeId,
            @Param("skuId") String skuId,
            @Param("revision") String revision);
}
