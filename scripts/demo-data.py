"""Create only local fixtures, using a private per-installation password."""

import hashlib
import os
import secrets
import subprocess
from pathlib import Path

import bcrypt

pw = Path(".kb/demo-password")
if not pw.exists():
    pw.write_text(secrets.token_hex(8))
pw.chmod(0o600)
hashed = bcrypt.hashpw(
    hashlib.md5(pw.read_bytes()).hexdigest().encode(), bcrypt.gensalt()
).decode()
sql = [
    "START TRANSACTION;",
    """UPDATE li_setting SET setting_value=JSON_SET(setting_value,'$.loginBypassEnabled',cast('true' as json)) WHERE id='VERIFICATION_SETTING';""",
]
for shop in [1, 2]:
    sid = 88000 + shop
    name = ["", "山岚器物", "松间杂货"][shop]
    sql.append(
        f"INSERT INTO li_store(id,store_name,store_disable,delete_flag,self_operated,member_id,member_name,store_end_time) VALUES({sid},'{name}','OPEN',0,0,'{sid * 10}','kb{shop}owner','2035-01-01');"
    )
    for i, role in enumerate(["owner", "editor", "agent"]):
        uid = sid * 10 + i
        login = "kb" + str(shop) + role
        sql.append(f"""INSERT INTO li_member(id,username,nick_name,disabled,have_store,password,store_id,delete_flag,point,total_point,mobile) VALUES({uid},'{login}','{login}',1,1,'{hashed}','{sid}',0,0,0,'19900{uid}');
        INSERT INTO li_clerk(id,clerk_name,member_id,store_id,is_super,status,delete_flag,shopkeeper) VALUES({uid},'{login}','{uid}','{sid}',{int(i == 0)},1,0,{int(i == 0)});
        INSERT INTO li_store_role(id,name,store_id,delete_flag) VALUES({uid},'{role}','{sid}',0);
        INSERT INTO li_clerk_role(id,clerk_id,role_id) VALUES({uid},'{uid}','{uid}');
        INSERT INTO li_store_menu(id,permission,title,delete_flag,level,parent_id,sort_order) VALUES({uid},'/store/knowledge/*','商家知识',0,2,'0',90);
        INSERT INTO li_store_menu_role(id,menu_id,role_id,store_id,is_super,delete_flag) VALUES({uid},'{uid}','{uid}','{sid}',1,0);
        INSERT INTO li_kb_staff VALUES('{sid}','{uid}','{role}');""")
    for n, product in enumerate(
        [
            "云岭保温杯 · 雾蓝 500 ml",
            "折叠咖啡滤架",
            "琥珀玻璃壶",
            "岩灰保温杯 · 750 ml",
        ]
    ):
        sku = sid * 100 + n
        sql.append(
            f"INSERT INTO li_goods_sku(id,store_id,store_name,goods_id,goods_name,market_enable,auth_flag,quantity,price,delete_flag,recommend,sn) VALUES({sku},'{sid}','{name}','{sku}','{product}','UPPER','PASS',300,98,0,0,'KB-{sku}');"
        )
    sku = sid * 100
    for v, cap in [("V1", shop), ("V2", 0)]:
        msg = f"购买本款可免费补寄杯盖 {cap} 次。" if cap else "本款杯盖需付费补寄。"
        sql.append(
            f"INSERT INTO li_kb_promise VALUES('{sid}','{sku}','{v}',{cap},'{msg}');"
        )
    sql.append(f"INSERT INTO li_kb_head VALUES('{sid}','{sku}',2,'V2');")
    for idx in range(4):
        tag = ("A" if shop == 1 else "B") + str(idx + 1)
        num = sku * 10 + idx
        sql.append(f"""INSERT INTO li_order(id,sn,store_id,store_name,order_status,pay_status,delete_flag,create_by,create_time,flow_price,order_type) VALUES({num},'SO-{tag}','{sid}','{name}','COMPLETED','PAID',0,'demo',NOW(),98,'NORMAL');
        INSERT INTO li_order_item(id,sn,order_sn,sku_id,goods_id,goods_name,num,flow_price,is_refund,delete_flag) VALUES({num},'{tag}','SO-{tag}','{sku}','{sku}','云岭保温杯 · 雾蓝 500 ml',1,98,'NO_REFUND',0);""")
        if idx < 3:
            sql.append(
                f"INSERT INTO li_kb_binding VALUES('{sid}','{tag}','{sku}','{'V2' if idx == 1 else 'V1'}',{int(idx == 2)});"
            )
sql.append("COMMIT;")
subprocess.run(
    [
        "/usr/local/mysql/bin/mysql",
        "--no-defaults",
        "-h127.0.0.1",
        "-P23378",
        "-uworkbench",
        "--default-character-set=utf8mb4",
        "lilishop",
    ],
    input="\n".join(sql),
    text=True,
    env=dict(os.environ, MYSQL_PWD=Path(".kb/key").read_text().strip()),
    check=True,
)
