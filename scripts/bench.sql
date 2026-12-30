-- Local fixtures only. Same 500 product names in two stores.
CREATE TEMPORARY TABLE seq (n int PRIMARY KEY, shop int, sku bigint, item varchar(10), rev varchar(4));
SET SESSION cte_max_recursion_depth=10001;
INSERT INTO seq WITH RECURSIVE nums AS (SELECT 0 AS n UNION ALL SELECT n+1 FROM nums WHERE n<9999)
SELECT n,88001+n DIV 5000,99000000+500*(n DIV 5000)+MOD(n,500),concat('KBTEST',lpad(n,4,'0')),concat('V',1+mod(n DIV 500,3)) FROM nums;
START TRANSACTION;
INSERT INTO li_goods_sku(id,store_id,goods_id,goods_name,quantity,price,delete_flag,recommend,sn)
SELECT DISTINCT sku,shop,sku,concat('压测杯 ',mod(n,500)),10,88,0,0,concat('KBTEST-',sku) FROM seq;
INSERT INTO li_kb_promise SELECT DISTINCT shop,sku,rev,1,'免费补寄一次' FROM seq;
INSERT INTO li_order(id,sn,store_id,order_status,pay_status,delete_flag,create_by,create_time,flow_price,order_type)
SELECT 99000000+n,item,shop,'COMPLETED','PAID',0,'kb-bench','2020-01-01',88,'NORMAL' FROM seq;
INSERT INTO li_order_item(id,sn,order_sn,sku_id,goods_id,goods_name,num,flow_price,is_refund,delete_flag)
SELECT 99000000+n,item,item,sku,sku,concat('压测杯 ',mod(n,500)),1,88,'NO_REFUND',0 FROM seq;
INSERT INTO li_kb_binding SELECT shop,item,sku,rev,0 FROM seq;
COMMIT;
EXPLAIN SELECT p.free_limit,b.used_count FROM li_order_item i JOIN li_order o ON o.sn=i.order_sn
JOIN li_kb_binding b ON b.store_id=o.store_id AND b.item_sn=i.sn AND b.sku_id=i.sku_id
JOIN li_kb_promise p ON p.store_id=b.store_id AND p.sku_id=b.sku_id AND p.revision=b.revision
WHERE i.sn='KBTEST0001' AND o.store_id='88001' AND o.delete_flag=0 AND i.delete_flag=0;
