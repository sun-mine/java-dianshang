-- Test store and buyer only. No real contact information.
START TRANSACTION;
INSERT INTO li_store_detail(id,store_id,store_name,goods_management_category,commission_mode,commission_rate)
SELECT 88001,'88001','山岚器物','1348576427268399274','CATEGORY',0
WHERE NOT EXISTS(SELECT 1 FROM li_store_detail WHERE store_id='88001');
INSERT INTO li_freight_template(id,name,store_id,pricing_method,delete_flag)
SELECT 8800301,'山岚包邮','88001','FREE',0 WHERE NOT EXISTS(SELECT 1 FROM li_freight_template WHERE id=8800301);
INSERT INTO li_member(id,username,nick_name,disabled,have_store,password,delete_flag,point,total_point,mobile)
SELECT 880030,'kbshopper','验收买家',1,0,password,0,0,0,'19900880030' FROM li_member WHERE username='kb1owner'
AND NOT EXISTS(SELECT 1 FROM li_member WHERE username='kbshopper');
INSERT INTO li_member_address(id,member_id,name,mobile,consignee_address_id_path,consignee_address_path,detail,is_default,delete_flag)
SELECT 8800301,'880030','测试收件人','19900880030','110000,110100,110105','北京市,市辖区,朝阳区','演示仓库 01（禁止实际发货）',1,0
WHERE NOT EXISTS(SELECT 1 FROM li_member_address WHERE member_id='880030');
COMMIT;
