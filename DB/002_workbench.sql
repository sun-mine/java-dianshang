SET NAMES utf8mb4;
CREATE TABLE li_kb_staff(store_id varchar(64),member_id varchar(64),role enum('owner','editor','agent') not null,primary key(store_id,member_id));
CREATE TABLE li_kb_head(store_id varchar(64),sku_id varchar(64),version int not null,revision varchar(64),primary key(store_id,sku_id));
CREATE TABLE li_kb_draft(store_id varchar(64),sku_id varchar(64),version int not null,base_version int not null,free_limit int not null,evidence varchar(1024) not null,primary key(store_id,sku_id));
CREATE TABLE li_kb_replacement(
 id bigint primary key auto_increment,store_id varchar(64) not null,request_id varchar(80) not null,item_sn varchar(64) not null,
 state enum('PENDING','SENT','CANCELLED') not null default 'PENDING',created_at datetime default current_timestamp,
 unique(store_id,request_id),key(store_id,item_sn,state));
CREATE TABLE li_kb_audit(id bigint primary key auto_increment,store_id varchar(64),actor varchar(64),action varchar(40),ref varchar(128),created_at datetime default current_timestamp,key(store_id,id));
CREATE TABLE li_kb_doc(id int primary key auto_increment,store_id varchar(64) not null,sku varchar(64) not null,title varchar(150) not null,
 scope enum('STORE','CATEGORY','PRODUCT','SKU') not null,visibility enum('PUBLIC','INTERNAL') not null,version int not null default 0,live int,
 unique(store_id,sku,title,scope));
CREATE TABLE li_kb_revision(doc_id int,rev int,body mediumtext not null,author varchar(64),status varchar(20) not null default 'DRAFT',
 primary key(doc_id,rev),created_at datetime default current_timestamp);
CREATE TABLE li_kb_job(id bigint primary key auto_increment,store_id varchar(64),digest char(64),title varchar(150),payload mediumblob,sku varchar(64),
 kind varchar(20),actor varchar(64),state varchar(16) default 'READY',attempt int default 0,epoch int default 0,
 due datetime(3) default current_timestamp(3),error varchar(500),unique(store_id,digest),key(state,due,id));
CREATE TABLE li_kb_chunk(doc_id int,rev int,seq int,content text,primary key(doc_id,rev,seq));
CREATE TABLE li_kb_feedback(id bigint primary key auto_increment,store_id varchar(64),question varchar(512),reason varchar(60),resolved boolean default false,created_at datetime default current_timestamp,key(store_id,resolved,id));
CREATE TABLE li_kb_link(store_id varchar(64),subject varchar(100),predicate varchar(32),object_id varchar(100),primary key(store_id,subject,predicate,object_id));
