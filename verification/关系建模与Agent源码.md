# 商家知识关系与客服助手的工具调用

## 为什么同一只杯子会有两个售后答案

A1 和 A2 的 SKU 相同。下单时前者绑定 V1，后者绑定 V2。客服查询 A1 时只能按订单行绑定的版本核对，不能拿当前发布指针替代。清洁说明则查当前公开版，撤回后旧引用需要重新验证。两种生效时间决定了两条查询路径。

```mermaid
erDiagram
    STORE ||--o{ CLERK : employs
    CLERK ||--o| STAFF : grants
    STORE ||--o| SETTINGS : configures
    STORE ||--o{ PRODUCT : owns
    PRODUCT ||--o{ SKU : has
    STORE ||--o{ ORDER_HEADER : sells
    ORDER_HEADER ||--|{ ITEM : contains
    SKU ||--o{ ITEM : ordered
    SKU ||--o| HEAD : publishes
    SKU ||--o{ PROMISE : versions
    PROMISE o|--o| HEAD : current
    ITEM ||--o| BINDING : snapshot
    PROMISE ||--o{ BINDING : governs
    BINDING ||--o{ REPLACEMENT : consumes
    STORE ||--o{ JOB : imports
    JOB o|--o{ JOB : rows
    STORE ||--o{ DOC : manages
    DOC ||--|{ REVISION : versions
    REVISION ||--o{ CHUNK : splits
    REVISION ||--o{ LINK : visible_in
    STORE ||--o{ FEEDBACK : reviews
    STORE ||--o{ AUDIT : records
    ITEM ||--o| SANDBOX : simulates
    SANDBOX ||--o{ SANDBOX_EVENT : receives
```

图中描述业务关系。部分约束由 Java 事务和查询条件维护。实体对应上游 li_order、li_order_item、li_goods、li_goods_sku、li_clerk 和 [DB](../DB/) 中 li_kb_ 前缀的表。

| 实体与标识 | 约束、基数和生效时间 |
|---|---|
| 店铺、员工、授权 | 登录上下文给出 store_id 和 member_id，店长身份取自上游。每店每员工最多一条授权，撤权即影响后续请求。写入前加共享锁，撤权作废未完成代次。 |
| 店铺、商品、规格 | 一个商品可有多个 SKU。范围依次可选店铺、类目、商品、SKU。文档的 sku 列在非 SKU 范围存放对应范围标识。由后端在店内核实。 |
| 订单、订单行、绑定 | 一个订单对应多行。店铺和 item_sn 唯一定位绑定。历史无证据或赠品允许没有绑定，不能按新版本推算。 |
| 承诺、当前版本、补寄 | 承诺键为店铺、sku_id、revision。发布追加版本，当前指针面向新单。申请按店铺和 request_id 去重。已占额记录取消一次后才归还，查询缓存不裁决库存或额度。 |
| 任务、文档和切片 | 店内文件指纹去重。Excel 行关联 batch_id 和 sheet_row。文档键由店铺、范围、范围标识、标题组成。修订用 doc_id 和 rev 定位，片段再加 seq。只有上线版本参与答复。 |
| 资料关系、待办和审计 | 有向边用店铺、subject、predicate、object_id 标识。HAS_DOCUMENT 指向具体版本。发布替换关系，撤回删除关系。待办按店铺、问题和处理状态管理，与补写资料之间没有强制一对一外键。 |
| 沙箱和事件 | 只处理当前店铺沙箱订单行。每店事件号唯一。完整重放返回首次结果，更换金额、业务、运单或行号被拒绝。 |

## 独立图数据库对照

[脚本](../scripts/graph-compare.py) 在 MySQL 一致性只读快照中读取两店的 5 个订单行，用临时 Kuzu 数据库分别走「订单行 → 绑定 → 版本」和「订单行 → SKU → 已发布公开资料」两跳。键包含店铺，SKU 资料同时验证可见性、live 和关系版本。A4 允许读公开说明但没有承诺。两次跨店和一次不存在的订单查询都应为空。

[原始结果](graph.json) 给出 8 组逐项结果、建图耗时与各 80 次查询的中位耗时。每组先预热一次。MySQL 走本地 TCP，Kuzu 在进程内，样本小且机器有并行负载，耗时只供排查。这里没有多级类目继承或长路径推理，继续以 MySQL 为准，避免每次改版额外维护另一份线上关系。

## 追踪 OpenAI Agents SDK 的一次工具调用

阅读版本为 [openai-agents-python 的 51a3614](https://github.com/openai/openai-agents-python/tree/51a36140b7a682c2adc35245d68018b9fa2739f1)。本项目使用 Java 实现固定工具流程，没有接入该 Python SDK。对照时可沿下列顺序阅读。

1. [function_tool 和参数准备](https://github.com/openai/openai-agents-python/blob/51a36140b7a682c2adc35245d68018b9fa2739f1/src/agents/tool.py#L2905-L3072) 从函数签名生成 schema，解析 JSON、验证参数并转换成调用参数。上下文由运行时注入，同步函数和异步函数沿不同路径执行。对应项目的 Question 只接收商品、订单行和问题。接口从 [Shop.current](../manager-api/src/main/java/cn/lili/knowledge/Shop.java) 取当前店铺，不信任提问者给出的店铺身份。
2. [Agent.get_all_tools](https://github.com/openai/openai-agents-python/blob/51a36140b7a682c2adc35245d68018b9fa2739f1/src/agents/agent.py#L371-L405) 获取本地工具快照和 MCP 工具，按布尔值或运行时回调判断工具能否启用，再处理审批策略与合并。隐藏工具不能替代服务端鉴权。工作台的 [assist](../manager-api/src/main/java/cn/lili/controller/seller/knowledge/KnowledgeController.java) 固定先校验订单归属。权益问题走 checkReplacement，资料问题走 searchKnowledge 和 selectEvidence。退款、修改额度、发布均不交给模型。
3. [RunContextWrapper](https://github.com/openai/openai-agents-python/blob/51a36140b7a682c2adc35245d68018b9fa2739f1/src/agents/run_context.py#L214-L229) 提供依赖和用量上下文，不自动把这些信息加入模型输入。工作台的模型只见问题和候选公开片段。授权、订单状态和访问令牌留在 Java 服务。返回证据之前再次执行 stillLive，防止生成期间文档撤回。
4. [FunctionTool 配置](https://github.com/openai/openai-agents-python/blob/51a36140b7a682c2adc35245d68018b9fa2739f1/src/agents/tool.py#L3114-L3135) 传入错误处理、审批和超时配置。[运行循环](https://github.com/openai/openai-agents-python/blob/51a36140b7a682c2adc35245d68018b9fa2739f1/src/agents/run.py#L1887-L1912) 在超过轮数后交给错误处理器，未处理时抛出异常。工作台只有一次候选选择机会，[检索器](../manager-api/src/main/java/cn/lili/knowledge/SearchEngine.java) 按调用设超时，向量分支失败可保留关键词检索。证据不足时由服务端登记人工待办。模型没有发起补寄或写数据库的工具。

面试可以现场对比 A1 与 A2，再切换乙店查询 A1。可观测证据包括返回的工具顺序、成交版本、引用位置，以及转人工后的待办。该实现能解释工具边界和错误路径，未实现通用自主规划或 Claude Code 运行时。
