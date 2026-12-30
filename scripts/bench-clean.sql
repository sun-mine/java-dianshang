-- Only synthetic fixtures from bench.sql in this project's isolated demo DB.
START TRANSACTION;
DELETE b FROM li_kb_binding b JOIN li_order o ON b.item_sn=o.sn AND b.store_id=o.store_id
WHERE o.create_by='kb-bench' AND o.id BETWEEN 99000000 AND 99009999 AND o.sn REGEXP '^KBTEST[0-9]{4}$';
DELETE i FROM li_order_item i JOIN li_order o ON i.order_sn=o.sn AND i.id=o.id AND i.sn=o.sn
WHERE o.create_by='kb-bench' AND o.id BETWEEN 99000000 AND 99009999 AND o.sn REGEXP '^KBTEST[0-9]{4}$';
DELETE FROM li_order WHERE create_by='kb-bench' AND id BETWEEN 99000000 AND 99009999 AND sn REGEXP '^KBTEST[0-9]{4}$';
DELETE p FROM li_kb_promise p JOIN li_goods_sku g ON p.sku_id=g.id AND p.store_id=g.store_id
WHERE g.sn=concat('KBTEST-',g.id) AND g.id BETWEEN 99000000 AND 99000999 AND p.revision IN ('V1','V2','V3');
DELETE FROM li_goods_sku WHERE sn=concat('KBTEST-',id) AND id BETWEEN 99000000 AND 99000999 AND store_id IN ('88001','88002');
COMMIT;
