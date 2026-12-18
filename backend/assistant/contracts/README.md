# 接口与数据契约

最新：[七Agent真实业务证据与八场景契约](#stage6-business-evidence)，包含Q1/D1/A1、质检/库存核对、材料情景公式和EVIDENCE_READY语义。第五阶段原始契约的空数据源描述已由此扩展替代。

第五阶段[独立只读运行契约](#stage5-runtime)规定本地维护预览身份、订单白名单、六角色凭据、任务依赖、结果引用和E5判断；不是MES用户授权替代。实际业务字段沿用第三阶段，知识工具沿用第四阶段。

第四阶段实际契约：[公共GraphRAG查询与追踪](#stage4-graph-knowledge)、[订单图维护导出](#stage4-graph-export)。前者已真实运行，后者独立默认关闭且尚未进行真实MES/MySQL联调；不能把模拟业务图当作实时订单数据。

第二阶段接入契约见 [stage2-access](#stage2-access)。第三阶段实际契约：[公开文献查询](#stage3-knowledge)、[订单E0—E5只读工具](#stage3-delivery)。后者默认关闭且只覆盖可确认子场景，不能把规划中的完整字段当作已经可用。

优先定义订单交付 E0—E5、任务输入输出、证据引用与知识查询。字段口径沿用已确认设计：数量计算由 Java 执行；业务 ID 用字符串；未知不写成零；原始事实、计算值、候选推断分别表达。

用户/角色/记录范围由后端确认，模型入参不能扩大权限。旧 /assistant/execute 与旧写规划不属于新 V1 工具。

---

## stage6-business-evidence

# 七Agent真实业务证据与场景契约

2026-11-09。扩展第五阶段独立只读服务；原MES入口、登录权限和业务写流程不变。Java查询真实数据库、Python提供公开RAG/GraphRAG、Dify调用专家。本文中的实现完整性与数据库记录完整性分别表示，不能把未知值当0。

## 场景输入

维护启动器 POST `/stage5/runs` 增加可选 `workflowProfile`，其余认证、白名单、十分钟有效期、scope和结果引用规则沿用第五阶段。

| profile | 必需专家 | 用途 |
|---|---|---|
| DELIVERY（默认） | ORDER → SUPPLY → PRODUCTION | 当前交付准备分析，可追加质量等专家 |
| ORDER | ORDER | 订单、计划、履约记录 |
| SUPPLY | ORDER → SUPPLY | 需求范围、采购与库存情景 |
| PRODUCTION | ORDER → SUPPLY → PRODUCTION | 工单、实际路由、派工报工 |
| QUALITY | QUALITY | 检验项、不合格记录及公开缺陷方法 |
| EQUIPMENT | EQUIPMENT | 关联设备、报警、维修 |
| AFTERSALES | AFTERSALES | 案件进展与业务路径追溯 |
| FULL_ASSESSMENT | ORDER → SUPPLY → PRODUCTION → QUALITY → EQUIPMENT → AFTERSALES | 六域综合分析 |

场景由私有启动器固定，模型不能修改订单范围、场景、凭据。专家只持有本角色密钥，仍从 `POST /stage5/runs/{runRef}/tasks/{ROLE}/begin` 取得证据，再经 `/complete` 登记解释和服务端回执。任意SQL、任意表名、客户端数量和身份均不支持。

示例：`New-AgentPreviewRun.ps1 -OrderPk 100 -Profile FULL_ASSESSMENT`。将生成的run_ref交给同一个Dify总协调应用；不需创建另一套Agent。用户问题只用于解释任务，不改变授权。

## 质量、设备、售后实际接口

新Mapper仅在独立运行服务注册，新增14条SELECT，每条最多1001行，1000为完整计算上限。所有数据纳入服务端指纹；Q/D/A变化可使此前E0–E4和领域引用同时失效。

| 角色/证据 | 主要数据来源 | 输出 |
|---|---|---|
| QUALITY / Q1 | quality_inspection、quality_inspection_item、nonconforming_product | inspections、inspectionItems、nonconformingProducts、逐次samplePassRate、记录数、visionEvidence |
| EQUIPMENT / D1 | scoped dispatch_task/work_report设备关联、equipment、andon_alarm、equipment_maintenance_record | equipment、observedUsage、alarms、maintenanceRecords、关联类型与计数 |
| AFTERSALES / A1 | after_sales_case、after_sales_task、after_sales_closure、订单工单及发货/检验/实际领料/入库、material_batch | cases、tasks、closures、tracePaths、caseRecordStatus、tracePathsComplete |

主关联链为订单行→计划行→生产计划→工单，并核对订单、计划、物料一致性。领域记录显式外键互相矛盾时保留CONTRADICTORY标记，不当作确认路径。不输出客户联系方式、供应商联系方式、采购成本或操作人员身份。数据库自由文本仍是待解释的数据，不是Agent指令。

领域data.status：RECORDED=有记录，EMPTY_RECORDED=查询成功但范围内无记录，PARTIAL=范围截断等不完整。外层envelope保持PARTIAL，体现整体业务证明边界；查询错误返回503，不能转成空记录。

质量只计算单条检验的合法样本合格率；重复/冲突记录不重复计数，复检不能直接相加当批产出。抽检不能证明整批放行。当前YOLO检测接口没有按质检单持久化的原始模型版本、检测框和置信度表，visionEvidence明确SOURCE_RECORD_MISSING；不伪造历史结果。

设备当前台账、派工计划、实际报工分别展示。只有工单/派工显式关系是直接关联，单凭相关设备历史报警是候选关系。维修或报警记录不能推出因果、故障概率或过去每个时刻的状态。

售后路径每条带sourceRecordRefs（表名:主键）与EXPLICIT/CANDIDATE。无售后案件时仍能返回已有订单生产路径；caseRecordStatus独立为EMPTY_RECORDED。路径上限100，达到上限明确tracePathsComplete=false；显示端另有限量，不把显示的小计当总计。实际领料不依赖当前BOM，避免漏掉历史投入的物料；批次文字匹配仅作为候选。此处路径由实时SQL关系核验，公开论文图谱继续来自Neo4j，两种来源不混同。

## 剩余交付、成品准备和材料估算

剩余交付沿用既有E4：`max(记录订购量 − 合法SHIPPED/RECEIVED数量, 0)`，按delivery_id去重，关联和单位不明确则未知；超发单列。

新增candidateReadyQty是**已核验库存条件下的分配情景**：

1. NORMAL库存的可用量必须等于在手量减已预留量，数量均非负。
2. 物料/批次/库存键一致；全部流水可解释为PRODUCT_IN和SALE_OUT且净额等于当前在手。调整、混合来源、未知工单或关系冲突时不冒充核验成功。
3. 入库对应当前订单的LINKED工单；每工单/物料/批次只有一份FINAL/PASSED/QUALIFIED检验，样本数=合格数=该批所有库位入库总量、不合格数0，且没有对应不合格品记录。抽检或复检不满足这一严格情景。
4. 同物料多订单行按主键顺序共享同一个池，候选量=`min(行剩余交付量, 尚未分配合格池)`，不重复占用。

没有订单预留明细，因此candidateReadyQty不能升级为shippableQty。只在已无剩余需求或完整记录证明无在手库存时确认shippableQty=0；其他情况保持未知。场景不执行库存占用，也不授权发货。

材料新增estimatedGrossRequirementQty、estimatedRequiredUnissuedQty、scenarioPublicAvailablePoolQty、scenarioAllocatedQty和scenarioGapQty：

- 毛需求情景：每个未完成且未取消的LINKED工单目标量 × 当前唯一有效BOM单位耗用 × (1+损耗率)，按物料合并。
- 未领料情景：`max(上述毛需求 − 对应未关闭工单记录领料, 0)`；已关闭工单的领料不能冲抵新工单需求。
- 可用池情景：NORMAL库存available合计，先扣除同一成品分配情景已使用的数量。
- 分配量=`min(未领料情景, 剩余公共池)`；情景缺口=`max(未领料情景−分配量,0)`。

这些数值均带CURRENT_BOM_SCENARIO及假设：当前BOM非冻结工单版本、无未记录退料、开放工单确需执行、NORMAL库存尚非质量放行证明、公共池尚未预留。多版本、未知单位、破损关联或截断时情景值也未知。confirmedShortageNow继续保持未知，直到真实业务源能证明冻结需求、退料和订单预留。采购记录单独展示，不把采购在途当在手库存。

## 最终输出

交付/综合场景仍以INSUFFICIENT_EVIDENCE表述当前未能证明交期；独立领域场景必需专家完成且证据复核未变化时返回EVIDENCE_READY，含义是查询已完成，绝非业务成功。缺专家INCOMPLETE，数据变化DATA_CHANGED。

facts新增quality/equipment/aftersales，expertExplanations保留六专家解释但不参与数量计算。DATA_CHANGED隐藏旧领域事实和旧解释。Dify按角色字段白名单取上下文，结构化输出展示情景假设、查询时间和引用；公开研究仍走现有Python RAG/GraphRAG知识工具。

## 不改变原有业务

未新增业务写接口、未改业务表、未切原助手入口。当前为可信本机维护预览，正式MES接入仍需绑定真实登录用户和角色字段权限；不能把这些本机维护凭据发给普通用户。API配置沿用本地私有文件，不需要新增模型供应商密钥。

---

## stage5-runtime

# Stage 5 independent read-only runtime

This document retains the initial Stage 5 contract. The current Q1/D1/A1 sources, workflowProfile inputs, EVIDENCE_READY result and stock/material scenarios are specified in [the business-evidence extension](#stage6-business-evidence), which takes precedence over the unsupported-source descriptions below.

Entry point: `com.upc.computer.assistant.v2.runtime.Stage5RuntimeMain`. This is a JDK HTTP server on `127.0.0.1:18082`, with no Spring application startup, component scan, scheduler, controller registration, or MES login impersonation. Its internal registry identity is a private negative preview identity. The credentials below authorize trusted local maintenance preview only; they do not represent MES end-user authorization.

## Configuration and database boundary

Required process environment:

| Variable | Meaning |
| --- | --- |
| `MES_AGENT_BOOTSTRAP_KEY` | Private maintenance launcher credential; never given to a model or expert |
| `MES_AGENT_SUP_KEY` | Supervisor context/finalization credential |
| `MES_AGENT_ORDER_KEY`, `MES_AGENT_SUPPLY_KEY`, `MES_AGENT_PRODUCTION_KEY` | Core expert credentials |
| `MES_AGENT_QUALITY_KEY`, `MES_AGENT_EQUIPMENT_KEY`, `MES_AGENT_AFTERSALES_KEY` | Unsupported-source expert credentials |
| `MES_AGENT_ALLOWED_ORDER_IDS` | Explicit comma-separated positive decimal primary keys |
| `MES_AGENT_JDBC_URL`, `MES_AGENT_JDBC_USER`, `MES_AGENT_JDBC_PASSWORD` | Private MySQL connection settings |
| `MES_AGENT_PORT` | Optional compatibility setting; only `18082` is accepted because the published Dify endpoints are fixed |

All eight keys must be distinct URL-safe strings of 32–256 characters. Generate cryptographically random values; do not use test fixture keys. Keys, JDBC settings and raw failures are never included in HTTP responses. Supply keys only through fixed HTTP-node secret variables. HTTP authentication is `Authorization: Bearer <key>`.

`MES_AGENT_JDBC_PASSWORD` must be explicitly present. An intentionally empty value is preserved for an existing local database account with an empty password; missing/null configuration is rejected and there is no implicit password default. JDBC URL and username must remain nonblank.

The factory registers only `AiDeliveryReadMapper`, rejects non-SELECT mapped statements, disables caching and sets a 15-second SQL statement timeout. Every business operation gets a fresh MyBatis session and explicitly sets JDBC read-only, repeatable-read and manual transaction mode before mapper access. It verifies those connection settings and always forces rollback and closes the session, including failure paths. E0, E2, E3 and E5 are individual operations; ORDER E1+E4 share one operation. The existing E0–E5 implementation and mapper are reused unchanged. No business mutation is provided.

Read-only connection mode is additional protection to fixed SELECTs. It is not a claim that the configured account lacks write grants; use a dedicated read-only database account when provisioning the preview. The runtime never attempts a write to test permissions.

## HTTP contract

All request bodies are JSON objects; unknown/duplicate fields, trailing JSON, query strings, client-supplied facts/references/roles and encoded paths are rejected. Request bodies are limited to 32 KiB. Errors are sanitized `{ "error": "CODE" }`; unauthorized is 401, role/order denial 403, unavailable reference 404, dependency/result conflicts 409, expired/cancelled runs 410, capacity 429 and database/read failure 503. `/health` is the only unauthenticated endpoint and returns only `{ "status": "OK" }`.

| Method/path | Credential | Body / behavior |
| --- | --- | --- |
| `POST /stage5/runs` | BOOTSTRAP | `{ "orderPk":"10", "targetDate":"2026-12-01", "targetKind":"FACTORY_SHIPMENT" }`; date/kind optional; allowlist checked before any SQL; 201 |
| `GET /stage5/runs/{runRef}/context` | SUP | Scope, required agents, source mode and existing completed receipts |
| `POST /stage5/runs/{runRef}/tasks/{ROLE}/begin` | Exact ROLE | `{}`; obtains immutable server task package, 200 |
| `POST /stage5/runs/{runRef}/tasks/{ROLE}/complete` | Exact ROLE | `{ "summary":"..." }`; nonblank string up to 6000 Java characters; server-generated receipt, 200 |
| `POST /stage5/runs/{runRef}/finalize` | SUP | `{}`; deterministic E5-backed assessment, 200 |
| `POST /stage5/runs/{runRef}/cancel` | BOOTSTRAP | `{}`; invalidates all task access, 200 |

No list-runs route or arbitrary SQL/order lookup exists. Run references are random, server-issued and bound to one E0 scope. At most 64 runs remain resident; each expires 600 seconds after creation starts. Registry limits remain 4096 query refs and 256 scopes. Expired records are reclaimed on new run creation; a reclaimed ref returns 404, while a still-resident expired/cancelled ref returns 410. Cancellation does not erase audit references before expiry. State is process-local and lost on restart.

Create/context response:

```json
{
  "runRef":"<server UUID>",
  "scope":{"orderPk":"10","targetKind":"FACTORY_SHIPMENT","targetDate":null,"scopeRef":"<E0 scope>","expiresAt":"<UTC instant>"},
  "requiredAgents":["ORDER","SUPPLY","PRODUCTION"],
  "sourceMode":"LOCAL_READONLY_PREVIEW",
  "taskReceipts":[]
}
```

ORDER begin obtains E1 and E4. SUPPLY begin requires a completed ORDER receipt and queries E2 using server-stored E1/E4 refs. PRODUCTION begin requires completed ORDER and SUPPLY receipts and queries E3 using server-stored E1/E2 refs. A summary cannot substitute for an upstream receipt. Different roles cannot read or complete sibling paths; a run cannot import references from another run. Credentials intentionally authorize their role in this local preview; run references must also be kept in the trusted workflow context.

Task begin returns `taskId`, `agentId`, `runRef`, `status`, `evidence` (unchanged E envelopes), immutable `upstreamResultRefs`, `sourceMode` and `startedAt`. Core status is `PARTIAL`. QUALITY/EQUIPMENT/AFTERSALES return `UNSUPPORTED_BUSINESS_SOURCE` and an empty evidence list. They may discuss separately labeled public knowledge but cannot invent business evidence.

Complete returns those same task fields plus `resultRef`, `modelCommentary`, `commentaryTrust: UNTRUSTED_MODEL_COMMENTARY`, and `completedAt`. It does not accept task/result/query refs, quantities, statuses or verdicts. Repeated begin returns the original package, including concurrent requests. Repeated complete with identical summary returns the original receipt; changed summary returns `RESULT_CONFLICT`. Failed begin never publishes a usable task.

## Finalization and interpretation

Finalize calls E5 for the server's registered E0–E4 query refs. It never reads numbers or a verdict from model commentary. Response fields:

- `runRef`, `sourceMode`, `verdict`, `checkedAt`, `executedAgents` (tasks actually begun), `missing`.
- `queryRefs`, `resultRefs`: server-registered references only.
- `knowledgeExplanations`: completed QUALITY/EQUIPMENT/AFTERSALES commentary and resultRef, separately marked UNVERIFIED_MODEL_EXPLANATION and UNSUPPORTED_BUSINESS_SOURCE. This is not business evidence, and neither the text nor its citations is promoted into facts or verdict.
- `facts.fulfillmentLines`: E4 `data.lines`; `facts.materials`: E2 `data.materials`; `facts.productionWorkOrders`: E3 `data.workOrders`; `facts.estimatedShipmentAt`: null.
- `revalidation`: E5 envelope, omitting raw `data.replacementEvidence` to avoid duplicating source tables.

Missing required completed agents yield `INCOMPLETE`; callers can continue those tasks. Changed fingerprints yield `DATA_CHANGED`, add `REFRESH_RUN_REQUIRED` and set exposed fact collections to null; start a fresh run. Otherwise the verdict is always `INSUFFICIENT_EVIDENCE`, because existing E interfaces are partial and cannot prove reservation ownership, quality/inbound reconciliation, complete production capacity or arrival. Unknown quantities remain JSON null. Public RAG/GraphRAG text never fills these missing facts.

Completed or changed final assessments are stable/idempotent until expiry; the `checkedAt` timestamp identifies the actual E5 assessment time. New tasks cannot begin after terminal finalization. A cached assessment is not a fresh database read or delivery promise. An incomplete finalization is not sealed and can be repeated after task progress. Transport/tool failures must be displayed as failures, never converted to a successful assessment by a model.

## Verification boundary

The stage 5 unit/HTTP tests use real JDK HTTP, the real E0–E5 calculations and registry with mocked external mapper data. Separate adapter tests exercise the transaction lifecycle against mocked JDBC/MyBatis resources. These establish application behavior, not a live database permission audit. Actual local MySQL/runtime/Dify integration must be recorded separately with redacted evidence; no database is contacted by these tests.

---

## stage4-graph-knowledge

# 第四阶段 GraphRAG 实际契约

公开服务沿用127.0.0.1:18081与原知识服务Bearer key；密钥只认证服务，不是MES用户/订单权限。原query未传mode时仍为vector，第三阶段Workflow不用修改。

## 图增强查询

POST `/internal/knowledge/query`

```json
{"query":"Mura与PGC、APSO有什么关系？","top_k":5,"mode":"graph_assisted"}
```

只支持vector、graph_assisted；query/top_k限制沿用第三阶段。图模式流程：向量召回→别名定位最多4个公共概念→固定Neo4j模板最多2个逻辑声明跳→按图中chunkId回查Qdrant原文→版本/页码/quote核验→交错融合并去重→在证据预算与撤回过滤后重新验证根可达性。不是LLM生成Cypher，也不是微软GraphRAG社区聚类流水线。

新增返回字段：

| 字段 | 含义 |
|---|---|
| mode_requested/mode_used | 请求模式/实际模式，图失败时actual为vector |
| graph_status | MATCHES、NO_MATCHES、NO_ENTITY_MATCH、UNAVAILABLE_OR_STALE |
| graph_release_id | 采用的不可变图版本；没有采用图路径时null |
| resolved_entities | 本次别名匹配的公共概念ID；不是模型生成的业务实体 |
| graph_paths | 最多8条有原文支持的研究声明，含主客体、关系、quote、页码、hops、evidence_refs |
| hits[].retrieval_source | 此融合结果首次来自vector或graph；不把两个来源算独立证据投票 |
| complete | 当前受限图检索/上下文是否完整，绝不表示现实领域知识完整 |
| coverage | CURATED_PUBLIC_CLAIMS_ONLY |
| missing_information | GRAPH_UNAVAILABLE_OR_STALE_VECTOR_ONLY、CONTEXT_BUDGET_TRUNCATED等 |

每条路径保留PUBLIC_RESEARCH、RESEARCH_ONLY和SOURCE_VERIFIED。SOURCE_VERIFIED表示编码助手核对所引原文，不表示用户/厂家已批准的工艺标准。路径只指论文中的方法关系，不证明某批次真实根因。图关系按逻辑声明计算跳数；物理路径Entity→Claim→Entity每个逻辑跳含两个Neo4j关系。

图输出与向量引用同release；任何图证据缺失、被撤回或不符合页码/版本，不能从Neo4j恢复原文。过滤后断开的二跳关系被去除。图服务不可用、维护可写中或版本漂移，明确退回原向量结果；向量本身失败或中途换代则503，不生成无证据答案。

## 固定公共图模板

POST `/internal/knowledge/graph/trace`

```json
{"template_id":"DEFECT_KNOWLEDGE","entity_id":"DEF_MURA","max_paths":8}
```

template_id默认DEFECT_KNOWLEDGE；entity_id必须在当前公共实体清单中；max_paths整数1–8。返回release_id、graph_release_id、graph_paths、hits、complete、truncated、coverage。显式trace无法取得图时503，不冒充图结果降级。未知概念/额外字段422，未认证401。

禁止ORDER_CHAIN、CASE_TRACE、任意Cypher、任意业务ID、roles/tenant/scope等自报授权字段。实时业务数量与私有追溯仍走Java受控接口。维护业务图只有本机CLI，不存在公共business-trace HTTP入口。

## 发布与维护

原Qdrant release保持不变；图全部节点绑定graph_release与对应vector_release。写完校验3文档、125块、11实体、8声明及10证据链接后，原子发布graph-active.json。新图失败保留旧公共图发布指针；向量换代后旧图自动失效，需重新构建。旧generation保留备份，不覆盖在线节点。

业务快照与公开图不同：按明确订单维护同步，SYNCING→READY或FAILED。新包校验失败也将所选订单的旧READY标志失效；恢复成功前维护trace不可用。每个节点和关系均带订单范围与generation，共用Plan逻辑ID不会跨订单串链。complete=true仅为有界导出完整，不代表所有业务链都有记录。

Neo4j Community正常数据库级只读，维护导入通过单机跨进程锁进入可写窗口，并在finally恢复/验证只读。Start与Update脚本共享该锁。不是企业版reader角色隔离；本机管理员仍是受信维护角色，不能据此宣称多租户生产安全。

---

## stage4-graph-export

# Stage 4 maintenance order-chain export

This interface is a private maintenance input to graph synchronization. It is not a Dify tool, an assistant session API, or an authority to modify MES data.

`POST /ai-internal/knowledge-export/order-chain`

Header: `Authorization: Bearer <separately provisioned maintenance credential>`.

The only accepted body is `{"orderPk":"1"}`. `orderPk` is a positive canonical decimal primary key representable by Java `long`; numbers, leading zeros, arbitrary source/table/SQL fields, roles, scope claims, and pagination fields are rejected. The server independently checks a configured order allowlist. Ordinary MES credentials and assistant run tokens confer no access.

## Configuration and activation

The independent gate `assistant.v2.graph-export.enabled` defaults to false when absent. It does **not** require `assistant.v2.enabled`, and does not switch the original assistant. Enabling requires both:

- `assistant.v2.graph-export.bearer-key`: a separately generated private random secret, 32–256 URL-safe characters (`A-Z`, `a-z`, `0-9`, `_`, `-`). There is no default credential and no logging of credentials.
- `assistant.v2.graph-export.allowed-order-ids`: a nonempty comma-separated list of positive canonical primary keys. Wildcards are rejected.

Use private configuration outside the repository; do not reuse a Dify, MES session, or graph retrieval key. Restrict network exposure to the maintenance client. Deployment configuration and production activation are not part of this change. No secret-bearing configuration file is added. Only this module's mapper package is registered when enabled.

## Response shape

```json
{
  "schemaVersion": "1",
  "exportId": "UUID",
  "scope": {"orderPk": "1"},
  "sourceObservedAt": "2026-11-08T00:00:00Z",
  "readFinishedAt": "2026-11-08T00:00:01Z",
  "complete": true,
  "nodes": [
    {"id":"Order:1","kind":"Order","source_table":"customer_order","source_id":"1","properties":{"status":"APPROVED"}}
  ],
  "edges": [],
  "missingLinks": [
    {"source":"Order:1","type":"HAS_ITEM","reason":"NO_EXACT_LINK_IN_SCOPE"}
  ]
}
```

Node IDs are `<kind>:<source primary key>`; all IDs and `scope.orderPk` are strings. Each edge has `id`, `source`, `target`, `type`, `source_table`, `source_id`, and `reliability`. Edge IDs are `<type>:<source_table>:<source_id>`, deterministic across retries. Only `CONFIRMED` edges are emitted in this slice; insufficient or conflicting links are omitted. `CANDIDATE` is reserved for a future reviewed exporter, not inferred here.

| Kind | Source table | Whitelisted properties |
|---|---|---|
| Order | customer_order | status (audit_status) |
| OrderItem | customer_order_item | status (item_status), quantity |
| Plan | production_plan | status (plan_status) |
| WorkOrder | work_order | status, planned_quantity, completed_quantity |
| Inspection | quality_inspection | status (inspection_result), sample_quantity, qualified_quantity, unqualified_quantity |

Numeric quantities remain JSON numbers. Null values are omitted, not replaced with zero. Status values are emitted only when uppercase code-shaped (`[A-Z_]{1,32}`). There are no customer names, contacts, user/inspector identifiers, product names, arbitrary remarks, prices, free text, or raw rows.

| Relation | Source → target | Source record supporting relation |
|---|---|---|
| HAS_ITEM | Order → OrderItem | customer_order_item.order_id |
| PLANNED_AS | OrderItem → Plan | production_plan_item.order_item_id and plan_id; edge source_id is plan_item_id |
| HAS_WORK_ORDER | Plan → WorkOrder | work_order.plan_id and plan_item_id, with plan_item_id resolving to an order item owned by requested order and matching plan_id |
| HAS_INSPECTION | WorkOrder → Inspection | quality_inspection.work_order_id, reached only through the same exact order-item/plan/work-order join |

All mappings were checked against `sql/init/init.sql` and the matching current entities/mappers. `production_plan.source_order_id` may admit an otherwise unlinked Plan node, but never invents an OrderItem relation. Plans with order items from multiple orders do not expand to other orders' work orders. Same material, batch label, or name never establishes identity. An unbound or conflicting work order on an allowed plan yields a plan-level diagnostic without exporting that work order's identity or content.

**Importer requirement:** bind every imported node and edge to the exported `scope.orderPk` and the chosen graph generation. Shared stable Plan IDs must not allow cross-order traversal after multiple exports are merged. Scope must be checked on both endpoints and the edge. Export completion is not query authorization.

## Snapshot, budgets, and missing links

Seven fixed SELECT projections execute in one Spring `@Transactional(readOnly=true, isolation=REPEATABLE_READ, timeout=30)` method. Each SQL statement has a 10-second query timeout and `LIMIT 1000`; SQL arguments bind only the authorized order primary key. No business service, schema bootstrap, procedure, write mapper, external model, or graph driver is invoked.

`sourceObservedAt` and `readFinishedAt` bracket the source read using UTC application time. With transactional InnoDB tables and the configured Spring transaction manager, the repeatable-read transaction provides the export's consistent source view. This is not a historical snapshot identifier or a claim that graph synchronization is current. No database was contacted during implementation verification.

Any projection reaching 1000 rows conservatively sets `complete=false` and adds `ROW_LIMIT_REACHED`. Exactly 1000 and more-than-1000 cannot be distinguished within the strict fetch bound. Consumers must not mark this export READY as a complete replacement; there is no continuation cursor. Required parents absent from exported projections cause descendants/edges to be omitted, with `PARENT_OUTSIDE_EXPORTED_PROJECTION` and `complete=false`. No dangling edges are emitted.

`complete=true` means extraction completed within bounds, **not** that every expected business link exists. `missingLinks` can contain:

- `NO_EXACT_LINK_IN_SCOPE`: no exact downstream edge was present in the allowed projection.
- `NO_EXACT_ORDER_ITEM_LINK`: a scoped Plan lacks an exact exported OrderItem relation.
- `UNBOUND_OR_CONFLICTING_WORK_ORDER`: a scoped plan has an unbound work order or conflicting plan reference, deliberately omitted.
- `ROW_LIMIT_REACHED`: `type` names the bounded source projection; root Order is `source`.
- `PARENT_OUTSIDE_EXPORTED_PROJECTION`: `type` identifies the omitted relation; root Order is `source`.

An unlinked inspection cannot be attributed to an order merely because material matches. This exporter does not enumerate unrelated or unbound inspections, shipments, inventory movements, process steps, equipment, or aftersales records. Future graph trace responses must retain these coverage limits.

## Failure behavior

Missing/invalid maintenance credential → 401. Valid credential with an unlisted order → 403. Unsupported or malformed body/order ID → 400. Authorized order absent → 404. Source/transaction failures → generic 503 with no SQL, connection strings, or source exception content. No partial JSON export is returned on database failure. Authorization occurs before service reads. In disabled mode, the controller/service/dedicated mapper are absent.

---

## stage3-knowledge

# 第三阶段知识接口：公开文献域

Python仅绑定127.0.0.1:18081。Dify Docker通过host.docker.internal:18081访问。除GET /health外，必须使用Authorization: Bearer <本地知识服务密钥>；此密钥不代表MES用户身份。health仅证明进程存活。

## 查询

POST `/internal/knowledge/query`

```json
{"query":"Mura缺陷如何检测？","top_k":5}
```

query非空，最长2000字符；top_k为整数1–8，默认5。拒绝额外字段，包括角色、租户、SQL、过滤器。E5查询超过512token时由tokenizer截断，适合短问题；不要提交整份报告。文档连同元数据超过模型预算则拒绝发布，不截断正文。

| 返回字段 | 口径 |
|---|---|
| release_id | 请求使用的当前发布版本，32位十六进制 |
| knowledge_domain | 固定display_reference |
| status | MATCHES/NO_MATCHES只表示有无检索结果，不表示证据充分 |
| hits | 最多top_k条，不返回向量 |
| limitations | 研究参考、相似度非正确概率、PDF提取可能丢失版式/公式 |

每条hit包含document_id、document_version（PDF SHA-256）、chunk_id、title、text、page_start/page_end（PDF页码，从1开始）、source_url、license、authority_type=PUBLIC_RESEARCH、release_id、evidence_ref、evidence_path、score。score为未校准的余弦相似度；不冒充正确概率。文本修订通过发布清单text_sha256区分。

## 引用回查和版本

GET `/internal/knowledge/evidence/{release_id}/{chunk_id}`，同一鉴权；返回hit内容，不含score。只服务当前活跃版本及未撤回文献；旧版本、已撤回或不存在的引用返回404。原件保留在本地归档，没有开放任意文件下载接口。

请求结束前再次检查活跃版本/撤回状态。发布变化中的查询失败，让调用方重试；这不是分布式事务，不保证响应传输结束之后仍未撤回。Dify本轮不自动重试；失败不会让LLM补写事实。

## 错误与边界

401未认证；422输入非法/额外字段；429CPU查询槽占用；503索引、模型或后端不可用，响应不包含内部异常。单进程仅并发执行一个查询，不是生产级队列/限流。

Qdrant查询进程使用只读key；入库独立读取writer key。查询过滤公共域、审核状态、活跃generation、文献ID及撤回清单。项目卡不入库，不能通过模型参数扩权。

当前不支持私有工艺授权、图谱、业务数量、业务用户审计或Dify跨服务授权。未来加入内部知识须增加Java可信身份与授权范围传递，不能用公共服务key替代用户登录令牌。

---

## stage3-delivery

# 第三阶段订单交付只读工具：实际实现契约

2026-11-08。实现为保守的首个可运行切片，不等同于规划 07 的全部字段和证据链已经完成。Java 只做认证、固定 SELECT、纯数量计算与证据复核；没有 Java Agent、RAG 或编排。

## 开关和身份

两个开关必须同时显式为 true：`assistant.v2.enabled`、`assistant.v2.tools.delivery.enabled`。缺省关闭。独立 `DeliveryToolConfiguration` 只扫描 `assistant.v2.mapper.delivery`，不改变原 Mapper 扫描或既有 v2 配置类。

每次请求必须携带现有 MES `Authorization: Bearer ...`：复用 `AssistantSessionResolver` 校验 JWT 和 Redis 登录会话，再通过 AuthService/RoleMapper 读取当前用户、角色。初版只允许 status=1 的 ADMIN，停用、角色变更、未登录均拒绝。请求体不能传 userId、role、scope 授权声明、SQL、表名或数量事实。

现有客户门户由 `CustomerPortalServiceImpl.resolveCustomerName` 的 session/user.customerName 与订单 customer_name 关联；该规则没有证明客户可以查看内部工单、公共库存和采购。因此本工具没有直接套用客户门户权限，也没有以创建人猜测订单所有权。其他角色和客户字段投影待独立落实。

scopeRef 是服务端生成、绑定当前 MES 用户和单个订单的内存引用，10 分钟过期，重启失效；它不是 Dify 跨服务运行凭据。不接受 Dify 自报的 agentId/role/run scope。最多 256 个有效 scope、4096 个 queryRef，容量满返回 429。所有调用都重新认证。

## 路径和请求

| 工具 | 路径 | 参数 |
|---|---|---|
| E0 | POST `/ai-tools/orders/resolve` | JSON：orderPk/orderNo 至少一个；二者同时存在须精确匹配；可选 targetDate、targetKind |
| E1 | GET `/ai-tools/orders/{orderPk}/delivery-context` | scopeRef |
| E4 | GET `/ai-tools/orders/{orderPk}/fulfillment-evidence` | scopeRef |
| E2 | GET `/ai-tools/orders/{orderPk}/material-readiness` | scopeRef、orderContextRef=E1.queryRef、fulfillmentQueryRef=E4.queryRef |
| E3 | GET `/ai-tools/orders/{orderPk}/production-execution` | scopeRef、orderContextRef=E1.queryRef、materialQueryRef=E2.queryRef |
| E5 | POST `/ai-tools/orders/{orderPk}/delivery-revalidate` | JSON：scopeRef、queryRefs（1–32个）、expectedScopeVersion=`1`、expectedCalculationVersion=`delivery-readonly-1` |

orderPk/所有 ID 是正十进制字符串；targetDate 是 ISO 日期；targetKind 是 FACTORY_SHIPMENT（默认）或 CUSTOMER_RECEIPT。日期优先级为明确目标、行交期、订单交期，返回 +08:00 次日零点 deadlineExclusive。缺日期返回 NEEDS_INPUT，仍可读取当前事实。

当前 scope 始终覆盖整张订单，取消行单独展示。暂不支持 orderItemPks、targetAt、dateExpression、历史重建、分页、resultRefs、taskStateRef。POST 中传未支持字段返回 400，不静默接受。E3 使用已登记 E2 查询引用 `materialQueryRef`，不是尚未实现的 Dify 专家 `materialResultRef`。这些差异必须在之后的 Dify 绑定中显式适配。

成功直接返回 JSON evidence envelope，不包原 Result。包含 schemaVersion、calculationVersion、status、scopeRef、queryRef、sourceFingerprint、observedAt/readStartedAt/readFinishedAt、calculationDate、data、evidence、completeness、missing、warnings。calculationDate 是本次读取开始时固定的 +08:00 日期，BOM 有效期选择和总指纹共用该日期，读取途中跨午夜也不改变。原数据库记录使用 snake_case，派生字段使用 camelCase；ID 和 decimal 都序列化为字符串。null=未知，不能显示为零。

当前各接口 envelope 均为 PARTIAL，因为完整质量/分配/历史覆盖尚未具备；具体确定的子字段保留 RECORDED/CURRENT_BOM_ESTIMATE 等等级。没有正向交付承诺。

错误使用真实 HTTP 状态：400 输入不支持/非法；401 无会话；403 非授权角色；404 scope/query/order 不可用；409 引用指纹或版本失效；429 容量；503 数据源不可用。错误不暴露 SQL/连接字符串。

## 已实现的业务能力

E0：精确解析订单、绑定 scope、选中有效行、展示取消行、按可信日期生成目标。订单头不返回客户电话、价格、地址。

E1：订单行、计划行与关联工单事实。缺历史计划版本/产出分配，计划覆盖净量和 unplannedQty 保持 null，避免计划行与工单重复计数。

E4：按订单行求记录已发货和剩余交付量。只纳入 SHIPPED/RECEIVED，按 delivery_id 去重；优先核对工单→计划行→订单行及物料/订单关系，无直接键时只有同物料在包括取消行的完整订单范围唯一才回落。同物料多行、破损关联、缺数量/单位、截断均保留未知。超发单列，不把 PREPARED 算已发。库存只展示原始事实，不把汇总 reserved 变为本订单预留。orderReadyQty/shippableQty/candidateReadyQty 均为 null；verifiedReadyLowerBoundQty=0 仅表示尚无通过核验的部分。

E2：明确关联工单的 MATERIAL_OUT 记录量；当前有效且唯一 BOM 版本下，用整工单目标×单位耗用×(1+loss_rate) 返回 demandBuckets.grossRequirementByMaterial，标 CURRENT_BOM_ESTIMATE。已完成/取消工单不产生新增毛需求。该值没有声称为冻结工单 BOM，也没有扣除历史全部领料后再减完工量。没有退料语义或非重叠新任务覆盖时净领料、整单需求、精确缺口保持 null。全部订单行当前剩余为零、相关工单全部关闭、范围完整时可给 NOT_NEEDED。共享库存 AllocationLedger 的纯计算保证同一库存不能同时完整分给成品和原料；HTTP 尚无合格公共池和订单归属证明，因此不会生成虚假的分配情景。

E3：读取真实路由工序、派工、报工与保存排程，区分工单 COMPLETED、CANCELLED、NOT_COMPLETED、IN_PROGRESS、UNKNOWN。完整范围下单工序只有一个有效派工和一条关联 CONFIRMED 报工时，采用该报工量；不存在报工时记录口径为零。多个派工/报工可能包含返工，缺物理去重键时不硬相加。按实际路由求记录口径瓶颈和末序完成量，不把各工序相加；不强行套八工序。工单完成/报工不证明质量放行或入库。排程为计划级已保存记录，不是实际完成时点或发货保证。

E5：每次重新读取范围内记录集合和关键投影字段，以排序、长度分隔的 SHA-256 比较服务端保存的查询指纹，检测插入、删除及无 updated_at 流水数量变化。总指纹也包含 calculationDate；跨 +08:00 日期时保守失效全部旧查询引用，即使数据库记录未变，避免旧 BOM 生效期计算继续被复用。单表 evidence 指纹仍只覆盖该表记录。E2/E3也校验上游指纹，旧引用和新库存不能混算。变化返回 CHANGED、invalidatedQueryRefs 和 replacementEvidence；当前已读字段与计算日期均未变时返回 revalidationStatus=PARTIAL、comparedFactsStatus=UNCHANGED，避免宣称未读取的质量/Redis也已验证。暂未输出逐字段 diff、Dify resultRefs 派生失效图。

## 数据范围和剩余限制

独立 Mapper 仅固定 SELECT，当前读取 customer_order、customer_order_item、delivery_order、production_plan_item（含计划头状态）、work_order、bom、inventory、inventory_transaction、purchase_order_item（含采购头）、process_step、dispatch_task、work_report、production_plan_schedule。物料范围限订单成品及直接 BOM 子料；多级 BOM、make/buy、环与版本快照未完成。库存/流水/采购没有放开全厂自由查询。

每表 LIMIT 1001，1000 为完整计算上限；超限标 SOURCE_RECORD_LIMIT_1000_EXCEEDED 并禁用完整数量计算，不把页面小计称整单。一次查询使用只读 REPEATABLE_READ 事务和15秒事务超时。跨 API 不宣称同一数据库事务；用引用指纹检查依赖变化。

仍需完成：订单/工单预留明细或可证明分配；质量放行与 PRODUCT_IN/当前库存核对；退料业务语义；多级 BOM/make-buy；多派工/返工去重；资源日历；历史/签收证明；客户/业务角色投影；Dify运行授权、resultRef登记；持久化跨实例证据；精确变更diff。现阶段仅可作为管理员只读事实分析接口，不可用于库存预留或自动业务动作。

未启动 MES/数据库；后续在明确只读核验授权下，利用已运行的本机 MySQL，在 READ ONLY 事务中对一个已存在订单执行了全部14个Mapper SELECT投影（resolve使用主键分支），全部成功并回滚。只输出方法计数/列数，不保存业务记录或凭据。该核验支持当前运行库字段和基本关联SQL兼容性；不代表全部数据场景、执行计划、Java事务代理、Redis会话与Dify跨服务链路已验证。记录见 `docs/ai-planning-2026-11-07/verification/stage3-delivery-readonly-db.json`。

---

## stage2-access

# 第二阶段接入契约

以下是开启 assistant.v2.enabled 后的新链路。浏览器开发代理额外加 /api；后端路径本身不含 /api。关闭时原助手行为保持原分支。

## 问答请求

POST /assistant/interpret，或 POST /assistant/interpret/stream。兼容旧 /afterSales/assistant 别名。Authorization: Bearer 使用 MES 登录 token，不是 Dify 密钥。

```json
{
  "text": "你现在支持什么？",
  "requestId": "客户端为本次请求生成的唯一编号",
  "sessionId": "当前聊天会话编号",
  "conversation": [{"role": "user", "text": "上一条问题"}]
}
```

text 必须是非空字符串，trim 后最多 4000 字符。requestId/sessionId 最多 160 字符且不能包含控制字符；requestId 缺省时服务端生成，无法据此重放；sessionId 缺省时使用当前 requestId，保证有 requestId 的相同请求可以重放。

仅保留 user/assistant 历史，取最近最多 12 条，每条内容最多 4000，合计最多 12000。历史不可信，不授予身份或工具权限。请求中的 user/role/tools/module 等字段不影响新链路权限。用户身份取服务端会话 userId。

## 响应

普通接口沿用 Result 包装：code=200、data 包含 type=answer、reply、sessionId、requestId、runId、provider=dify、streamed=false。

流式接口为 NDJSON：

```text
{"type":"run","runId":"本地运行编号","requestId":"请求编号"}
{"type":"status","status":"RUNNING"}
{"type":"delta","text":"成功后的最终回答"}
{"type":"result","data":{"type":"answer","reply":"成功后的最终回答","runId":"...","requestId":"...","sessionId":"...","provider":"dify","streamed":true}}
{"type":"done"}
```

status 可选；成功缓存重放可能没有 status。失败返回 error/message/runId，不返回成功 result/done。新链路只产生 answer，不产生旧 confirm/proposalId。当前 delta 是经过完成状态检查后的最终文本，不是逐 token 输出。

鉴权、输入和重复请求错误在打开流之前抛出，沿用原项目全局错误包装，可能是 HTTP 200 携带非 200 code。前端同时处理 HTTP 错误与该包装，不把它误当成正常流。

## 状态与取消

- GET /assistant/v2/runs/{runId}
- POST /assistant/v2/runs/{runId}/cancel

两接口都要求 MES 登录，并且 runId 属于该用户。返回 Result 包装，data 为 runId、requestId、sessionId、status、createdAt；只有 SUCCEEDED 才带 reply。不会返回上游 task_id 或密钥。

状态：RUNNING、SUCCEEDED、FAILED、CANCELLED。CANCELLED 表示本地已取消，不表示上游已确认停止。已完成记录再次取消保持原终态。不同用户或过期 runId 返回相同的 404 业务错误。

同用户同 requestId：成功且输入相同则返回缓存；内容不同/仍在执行/已失败或取消返回 409。全局 4 个活动请求、每用户 1 个、记录容量 1000，超额返回 429；本阶段为内存存储，重启不保留。

## Java→Dify

仅调用 POST /workflows/run，inputs 为 question、history（JSON 字符串），response_mode=streaming，user 由 Java 生成 mes-user-{userId}。Dify 应用密钥只放 Authorization 头。不同工作流节点如何推理完全由 Dify 负责。

只接受 workflow_finished、data.status=succeeded、outputs.answer 非空字符串。拒绝截断、超大帧、空/非文本输出；内部节点内容不转发。超时、断连或取消后，若已有合法 task_id，则尽力发送一次 stop；不跟随重定向、不自动重放请求。
