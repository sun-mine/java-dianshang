package cn.lili.modules.knowledge;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 成功商品组与其资料任务共用商品事务，轮询器只会读取已提交任务。 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "lili.knowledge.enabled", havingValue = "true")
public class ProductTasks {
    private final JdbcTemplate db;

    public void enqueue(String goodsId) {
        db.update(
                """
                insert into li_kb_job(store_id,digest,title,payload,sku,kind,actor)
                select store_id,sha2(concat_ws('|',id,goods_name,selling_point,simple_specs),256),
                concat('商品资料 ',id),concat_ws(' ',goods_name,selling_point,simple_specs),id,'TEXT','system'
                from li_goods_sku where goods_id=? and delete_flag=0
                on duplicate key update digest=li_kb_job.digest
                """,
                goodsId);
    }
}
