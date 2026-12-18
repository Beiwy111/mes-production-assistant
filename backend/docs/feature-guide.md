# MES 实训答辩｜两人分工与课件对照

按 2026-12-18 整理后的本地源码核对。沿用 [12 月 6 日任务清单](training-checklist.txt) 的 26 个编号，便于对照旧分工。**23 项已实现（按课件功能计），公网部署未完成，JavaFX 未采用，1 项个人贡献待核对。** 这里包含选做、技术路线和架构细项，不能直接换算为课程得分。

**建议用同一张工单讲完全程。** 你讲订单怎样变成可执行的生产任务，讲到送检。队友沿用工单号和批次号，讲质检结果怎样变成一笔可信的入库流水，再回到大屏查看结果。

## 两个人各准备六个模块

| 你，生产执行与系统部署 | 队友，质量库存与数据展示 |
| --- | --- |
| [生产计划与RMI](#planning) | [质检追溯与POI](#quality) |
| [主管派工与RabbitMQ](#dispatch) | [仓储入库与库存对账](#warehouse) |
| [操作员生产与报工](#production) | [MySQL复制与读写分离](#replication) |
| [Memcached缓存](#cache) | [SOAP工单与Neo4j](#traceability) |
| [Docker与分布式状态](#cluster) | [实时大屏与地图](#dashboard) |
| [Nginx与浏览器优化](#load-balancing) | [日志监控与性能优化](#observability) |

## Source directories

| 功能 | 后端 | 前端 |
| --- | --- | --- |
| 生产计划 | [planning](../src/main/java/com/upc/computer/modules/planning/) | [planning](../../frontend/src/modules/planning/) |
| 主管派工 | [dispatch](../src/main/java/com/upc/computer/modules/dispatch/) | [dispatch](../../frontend/src/modules/dispatch/) |
| 操作员生产 | [production](../src/main/java/com/upc/computer/modules/production/) | [production](../../frontend/src/modules/production/) |
| 质量检验 | [quality](../src/main/java/com/upc/computer/modules/quality/) | [quality](../../frontend/src/modules/quality/) |
| 仓储管理 | [warehouse](../src/main/java/com/upc/computer/modules/warehouse/) | [warehouse](../../frontend/src/modules/warehouse/) |
| 指挥中心 | [dashboard](../src/main/java/com/upc/computer/modules/dashboard/) | [dashboard](../../frontend/src/modules/dashboard/) |
| 工单追溯 | [traceability](../src/main/java/com/upc/computer/modules/traceability/) | [traceability](../../frontend/src/modules/traceability/) |
| 实时推送 | [realtime](../src/main/java/com/upc/computer/modules/realtime/) | [realtime](../../frontend/src/modules/realtime/) |
| 运行监控 | [observability](../src/main/java/com/upc/computer/modules/observability/) | [observability](../../frontend/src/modules/observability/) |

后端的缓存、分布式协调、读写分离、消息和远程调用分别在 [cache](../src/main/java/com/upc/computer/modules/cache/)、[cluster](../src/main/java/com/upc/computer/modules/cluster/)、[replication](../src/main/java/com/upc/computer/modules/replication/)、[messaging](../src/main/java/com/upc/computer/modules/messaging/) 和 [integration](../src/main/java/com/upc/computer/modules/integration/)。[后端测试](../src/test/java/com/upc/computer/modules/) 与源码同名分包。跨角色的事务在 [MesWorkflowService](../src/main/java/com/upc/computer/service/MesWorkflowService.java) 统一处理。独立进程和部署配置见 [services](../services/) 与 [deploy](../deploy/training/)。

## 课件逐项对照

“主”指《专业工程实训 4-3(1)》页码，主课件第 5、6 页内容重复。“架构图”见 9.26、10.8、10.10 第 2 页。其余用课件文件名中的日期标识。缓存课件第 2 至 17 页主要是原理和命令示例。反射、代理、多线程属于前置知识，可结合 RMI 代理和异步消息说明。

| 编号 | 内容 | 课件 | 状态 | 已有证据与适用范围 | 源码与讲解 |
| --- | --- | --- | --- | --- | --- |
| 01 | Java RMI | 主 4 | 已实现 | 计划向导跨进程查库存，可用量仅供参考。 | [planning](#planning)<br>[InventoryQueryRemote.java](../../backend/services/integration-contracts/src/main/java/com/upc/training/contracts/InventoryQueryRemote.java#L1) · [IntegrationConfiguration.java](../../backend/services/integration-service/src/main/java/com/upc/training/integration/IntegrationConfiguration.java#L21) · [IntegrationQueries.java](../../backend/services/integration-service/src/main/java/com/upc/training/integration/IntegrationQueries.java#L12) · [TrainingIntegrationClient.java](../../backend/src/main/java/com/upc/computer/modules/integration/TrainingIntegrationClient.java#L23) · [ManualPlanWizard.vue](../../frontend/src/modules/planning/components/ManualPlanWizard.vue#L27) |
| 02 | RabbitMQ 异步消息 | 主 4 | 已实现 | 派工等业务写待发表，独立服务接收、重试、去重并处理死信。 | [dispatch](#dispatch)<br>[OutboxStore.java](../../backend/src/main/java/com/upc/computer/modules/messaging/OutboxStore.java#L12) · [OutboxRelay.java](../../backend/src/main/java/com/upc/computer/modules/messaging/OutboxRelay.java#L6) · [TrainingEventConfiguration.java](../../backend/src/main/java/com/upc/computer/modules/messaging/TrainingEventConfiguration.java#L20) · [NotificationConsumer.java](../../backend/services/notification-service/src/main/java/com/upc/training/notification/NotificationConsumer.java#L18) · [InboxRepository.java](../../backend/services/notification-service/src/main/java/com/upc/training/notification/InboxRepository.java#L15) |
| 03 | Web Service | 主 4 | 已实现 | 内嵌 Tomcat 承载 SOAP 服务，WSDL 描述工单追溯接口。 | [traceability](#traceability)<br>[TraceSoapController.java](../../backend/services/integration-service/src/main/java/com/upc/training/integration/TraceSoapController.java#L16) · [SoapCodec.java](../../backend/services/integration-contracts/src/main/java/com/upc/training/contracts/SoapCodec.java) · [TrainingIntegrationClient.java](../../backend/src/main/java/com/upc/computer/modules/integration/TrainingIntegrationClient.java#L23) · [WorkOrderView.vue](../../frontend/src/modules/traceability/WorkOrderView.vue#L153) |
| 04 | 微服务拆分 | 主 2、4 | 已实现 | 库存对账查询、文件、集成和通知可独立运行。业务写事务仍保留在 MES。 | [cluster](#cluster)<br>[InventoryQueryMain.java](../src/main/java/com/upc/computer/modules/warehouse/InventoryQueryMain.java) · [InventoryReads.java](../src/main/java/com/upc/computer/modules/warehouse/InventoryReads.java) · [IntegrationApplication.java](../../backend/services/integration-service/src/main/java/com/upc/training/integration/IntegrationApplication.java) · [NotificationApplication.java](../../backend/services/notification-service/src/main/java/com/upc/training/notification/NotificationApplication.java) · [compose.yaml](../../backend/deploy/training/compose.yaml#L111) |
| 05 | Docker 容器 | 主 4 | 已实现 | 本机 Docker Linux 虚拟机运行 Compose 组合。 | [cluster](#cluster)<br>[java.Dockerfile](../../backend/deploy/training/java.Dockerfile#L1) · [compose.yaml](../../backend/deploy/training/compose.yaml#L111) · [build-deployment.py](../../tools/training/build-deployment.py) · [Start-TrainingStack.ps1](../../tools/training/Start-TrainingStack.ps1) |
| 06 | 公网云平台部署 | 主 4 | 未完成 | 已准备独立版本、HTTPS 入口和部署预检，实际云主机及云端恢复回滚未验收。 | [cluster](#cluster)<br>[部署准备 · README.md](../../backend/deploy/training/README.md#L1) · [部署准备 · prepare-deployment.py](../../tools/training/prepare-deployment.py) |
| 07 | 高频数据缓存 | 9.24 第 1 页 | 已实现 | Memcached 缓存物料清单、工艺、工序、静态库位等参考数据。 | [cache](#cache)<br>[ReferenceCacheInterceptor.java](../../backend/src/main/java/com/upc/computer/modules/cache/ReferenceCacheInterceptor.java#L16) · [ProductionReferenceCache.java](../../backend/src/main/java/com/upc/computer/modules/cache/ProductionReferenceCache.java#L12) · [MemcachedBackend.java](../../backend/src/main/java/com/upc/computer/modules/cache/MemcachedBackend.java#L19) · [ReferenceCacheConfiguration.java](../../backend/src/main/java/com/upc/computer/modules/cache/ReferenceCacheConfiguration.java) |
| 08 | 修改后的缓存更新 | 9.24 第 1 页 | 已实现 | 版本随业务写入更新，旧键清理可重试，下次读取回填。 | [cache](#cache)<br>[ReferenceWriteAspect.java](../../backend/src/main/java/com/upc/computer/modules/cache/ReferenceWriteAspect.java#L9) · [ReferenceRevisionStore.java](../../backend/src/main/java/com/upc/computer/modules/cache/ReferenceRevisionStore.java#L21) · [ProductionReferenceCache.java](../../backend/src/main/java/com/upc/computer/modules/cache/ProductionReferenceCache.java#L12) |
| 09 | MySQL 主从复制 | 9.26 第 1 页 | 已实现 | 主库 101、从库 102，以 GTID 跟踪事务，复制可能有延迟。 | [replication](#replication)<br>[compose.yaml](../../backend/deploy/training/compose.yaml#L25) · [replicate-stack.py](../../tools/training/replicate-stack.py#L1) · [ReplicaHealth.java](../../backend/src/main/java/com/upc/computer/modules/replication/ReplicaHealth.java#L19) |
| 10 | 读写分离 | 9.26 第 1 页 | 已实现 | 指定历史查询可去从库，未追平回主库。当前库存、放行和写操作走主库。 | [replication](#replication)<br>[TrainingDataSources.java](../../backend/src/main/java/com/upc/computer/modules/replication/TrainingDataSources.java#L19) · [ReadReplicaAspect.java](../../backend/src/main/java/com/upc/computer/modules/replication/ReadReplicaAspect.java#L17) · [QualityReportHistoryService.java](../../backend/src/main/java/com/upc/computer/modules/quality/QualityReportHistoryService.java#L35) · [WarehouseLedgerQuery.java](../../backend/src/main/java/com/upc/computer/modules/warehouse/WarehouseLedgerQuery.java#L28) |
| 11 | 多个 Tomcat | 10.8 第 1 页 | 已实现 | mes-a、mes-b 部署同一应用，各自运行内嵌 Tomcat。 | [cluster](#cluster)<br>[ComputerApplication.java](../../backend/src/main/java/com/upc/computer/ComputerApplication.java) · [pom.xml](../../backend/pom.xml#L1) · [compose.yaml](../../backend/deploy/training/compose.yaml#L126) |
| 12 | Nginx 与多用户验证 | 10.8 第 1 页 | 已实现 | 轮询、最少连接、IP 哈希三套配置，已有多客户端及节点故障恢复记录。 | [load-balancing](#load-balancing)<br>[round-robin.conf](../../backend/deploy/training/nginx/round-robin.conf#L10) · [least-connections.conf](../../backend/deploy/training/nginx/least-connections.conf#L13) · [ip-hash.conf](../../backend/deploy/training/nginx/ip-hash.conf#L13) · [nginx-acceptance.py](../../tools/training/nginx-acceptance.py) |
| 13 | 分布式状态 | 主 2、架构图 | 已实现 | 两节点共享 Redis 登录态、持久待办，有版本冲突校验、调度互斥与重复确认保护。 | [cluster](#cluster)<br>[AuthServiceImpl.java](../../backend/src/main/java/com/upc/computer/service/impl/AuthServiceImpl.java#L164) · [ScheduledLeader.java](../../backend/src/main/java/com/upc/computer/modules/cluster/ScheduledLeader.java#L17) · [ProposalLock.java](../../backend/src/main/java/com/upc/computer/modules/cluster/ProposalLock.java#L14) · [MesRuntimeStore.java](../../backend/src/main/java/com/upc/computer/service/MesRuntimeStore.java) · [003_core_task_persistence.sql](../../sql/training/003_core_task_persistence.sql) |
| 14 | 文件共享 | 架构图 | 已实现 | 独立文件服务统一保存客户附件与临时会话图片。已验证同机双节点通过网络读写。 | [cluster](#cluster)<br>[FileServiceMain.java](../src/main/java/com/upc/computer/controller/FileServiceMain.java) · [CustomerFiles.java](../src/main/java/com/upc/computer/modules/storage/CustomerFiles.java) · [cloud.yaml](../deploy/training/cloud.yaml) · [compose.yaml](../../backend/deploy/training/compose.yaml#L134) · [application.yaml](../../backend/src/main/resources/application.yaml) |
| 15 | 统计图与地图 | 10.15 第 1 页 | 已实现 | Vue、ECharts、中国业务地图和三维展示，使用后端业务快照。 | [dashboard](#dashboard)<br>[CommandCenterView.vue](../../frontend/src/modules/dashboard/CommandCenterView.vue#L1) · [CommandChart.vue](../../frontend/src/modules/dashboard/components/CommandChart.vue) · [ChinaBusinessMap.vue](../../frontend/src/modules/dashboard/components/ChinaBusinessMap.vue#L14) · [CommandCenterService.java](../../backend/src/main/java/com/upc/computer/modules/dashboard/CommandCenterService.java#L28) · [CommandCenterMapper.java](../../backend/src/main/java/com/upc/computer/mapper/CommandCenterMapper.java#L13) |
| 16 | 实时数据刷新 | 10.15 第 1 页 | 已实现 | 已从单纯轮询升级为 WebSocket 通知后回查，重连补读，保留 30 秒轮询。 | [dashboard](#dashboard)<br>[RealtimeConfiguration.java](../../backend/src/main/java/com/upc/computer/modules/realtime/RealtimeConfiguration.java) · [RealtimeHub.java](../../backend/src/main/java/com/upc/computer/modules/realtime/RealtimeHub.java#L42) · [productionEvents.js](../../frontend/src/modules/realtime/productionEvents.js#L11) · [useProductionRealtime.js](../../frontend/src/modules/realtime/useProductionRealtime.js#L8) · [useCommandCenter.js](../../frontend/src/modules/dashboard/useCommandCenter.js#L9) |
| 17 | 页面与数据压缩 | 主 7 | 已实现 | Nginx 对符合条件的资源和 JSON 启用 gzip，版本化资源长期缓存。 | [load-balancing](#load-balancing)<br>[round-robin.conf](../../backend/deploy/training/nginx/round-robin.conf#L17) · [frontend-delivery-audit.py](../../tools/training/frontend-delivery-audit.py) |
| 18 | 日志管理 | 主 8、10.17 | 已实现 | Log4j2 滚动日志，traceId 追踪请求和异步环节。 | [observability](#observability)<br>[log4j2-spring.xml](../../backend/src/main/resources/log4j2-spring.xml#L1) · [RequestTraceFilter.java](../../backend/src/main/java/com/upc/computer/modules/observability/RequestTraceFilter.java#L23) · [TraceConfiguration.java](../../backend/src/main/java/com/upc/computer/modules/observability/TraceConfiguration.java) |
| 19 | 运行分析与故障诊断 | 主 2、8 | 已实现 | 管理员查看指标趋势、告警、恢复时间线和关联日志。 | [observability](#observability)<br>[TrainingOperations.java](../../backend/src/main/java/com/upc/computer/modules/observability/TrainingOperations.java#L28) · [OperationsSnapshot.java](../../backend/src/main/java/com/upc/computer/modules/observability/OperationsSnapshot.java) · [history.py](../../backend/services/operations-monitor/history.py#L103) · [log_index.py](../../backend/services/operations-monitor/log_index.py) · [OperationsView.vue](../../frontend/src/modules/observability/OperationsView.vue#L1) |
| 20 | 性能瓶颈优化 | 主 8 | 已实现 | JMeter 同环境对照，批量查送检数，减少逐行重复查询。 | [observability](#observability)<br>[core-read-baseline.jmx](../../tools/performance/jmeter/core-read-baseline.jmx#L1) · [core-performance-baseline.py](../../tools/training/core-performance-baseline.py) · [QualityServiceImpl.java](../../backend/src/main/java/com/upc/computer/service/impl/QualityServiceImpl.java#L95) · [MesWorkflowService.java](../../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java#L1321) |
| 21 | Apache POI | 10.17 第 1 页 | 已实现 | 服务端生成含摘要、检测项、版本历史的 XLSX。 | [quality](#quality)<br>[QualityExcelController.java](../../backend/src/main/java/com/upc/computer/modules/quality/QualityExcelController.java) · [QualityExcelExporter.java](../../backend/src/main/java/com/upc/computer/modules/quality/QualityExcelExporter.java#L10) · [QualityWorkbook.java](../../backend/src/main/java/com/upc/computer/modules/quality/QualityWorkbook.java#L9) · [quality.js](../../frontend/src/modules/quality/api/quality.js) · [QualityReportPanel.vue](../../frontend/src/modules/quality/components/QualityReportPanel.vue#L121) |
| 22 | Jackson 或 Fastjson | 10.17 第 1 页 | 已实现 | 采用 Jackson，OutboxStore 写事件 JSON，InboxRepository 读回。 | [dispatch](#dispatch)<br>[OutboxStore.java](../../backend/src/main/java/com/upc/computer/modules/messaging/OutboxStore.java#L12) · [InboxRepository.java](../../backend/services/notification-service/src/main/java/com/upc/training/notification/InboxRepository.java#L15) |
| 23 | 每人至少两个额外组件 | 10.17 选做 | 待核对 | 已有四个可讲实例，见下方分配。个人实际贡献还需两人核实。 | [cluster](#cluster) [quality](#quality) [dashboard](#dashboard)<br>[JwtUtil.java](../../backend/src/main/java/com/upc/computer/common/JwtUtil.java#L41) · [DifyWorkflowClient.java](../../backend/src/main/java/com/upc/computer/assistant/v2/agent/DifyWorkflowClient.java#L31) · [QualitySampleEvidenceService.java](../../backend/src/main/java/com/upc/computer/modules/quality/QualitySampleEvidenceService.java#L153) · [CommandCenterMapper.java](../../backend/src/main/java/com/upc/computer/mapper/CommandCenterMapper.java#L13) |
| 24 | Neo4j 安装与部分数据迁移 | 10.10 选做 | 已实现 | 独立容器保存授权订单的节点和关系，只复制所需数据。 | [traceability](#traceability)<br>[compose.yaml](../../backend/deploy/training/compose.yaml#L207) · [prepare-graph.py](../../tools/training/prepare-graph.py) · [publish-business-graph.py](../../tools/training/publish-business-graph.py) · [business_store.py](../../backend/assistant/rag/src/mes_knowledge/graph/business_store.py#L7) |
| 25 | 混合数据库访问 | 10.10 选做 | 已实现 | MySQL 记业务账，RabbitMQ 触发按订单同步，Neo4j 展示关系并核对来源。 | [traceability](#traceability)<br>[graph-sync.py](../../tools/training/graph-sync.py#L72) · [TrainingGraphSource.java](../../backend/src/main/java/com/upc/computer/modules/traceability/TrainingGraphSource.java) · [TrainingGraphReader.java](../../backend/src/main/java/com/upc/computer/modules/traceability/TrainingGraphReader.java#L26) · [TrainingBusinessGraph.vue](../../frontend/src/modules/traceability/TrainingBusinessGraph.vue#L1) |
| 26 | JavaFX | 主 7 | 未采用 | 未引入 JavaFX。10.15 推荐的 Web 可视化方案已完成，若明确要求 JavaFX 则还缺这一项。 | [dashboard](#dashboard)<br>[Web 实现 · CommandCenterView.vue](../../frontend/src/modules/dashboard/CommandCenterView.vue#L1) · [Web 实现 · CommandChart.vue](../../frontend/src/modules/dashboard/components/CommandChart.vue) |

## 组件复用怎么答

必做三类两人都要能指到代码。Log4j2 见 [observability](#observability)，POI 见 [quality](#quality)，Jackson 见 [dispatch](#dispatch)。额外组件按下表准备，每人讲清输入、调用方法和返回结果。

| 主讲 | 额外组件 | 现场打开 | 能说明的行为 |
| --- | --- | --- | --- |
| 你 | JJWT | [JwtUtil.java](../../backend/src/main/java/com/upc/computer/common/JwtUtil.java#L41) | 用 builder 生成令牌，parserBuilder 验证令牌。登录状态还要结合 Redis。 |
| 你 | OkHttp | [DifyWorkflowClient.java](../../backend/src/main/java/com/upc/computer/assistant/v2/agent/DifyWorkflowClient.java#L31) | 多 Agent 助手调用 Dify 时分别设置连接、读取和整体超时。现场只看代码。 |
| 队友 | Hutool | [QualitySampleEvidenceService.java](../../backend/src/main/java/com/upc/computer/modules/quality/QualitySampleEvidenceService.java#L153) | DigestUtil 对请求字段求摘要，识别同一编号被用于不同内容。 |
| 队友 | MyBatis | [CommandCenterMapper.java](../../backend/src/main/java/com/upc/computer/mapper/CommandCenterMapper.java#L13) | 用 @Select 查订单，先按订单汇总明细数量，避免关联多行重复统计。 |

以上是建议主讲分配。个人开发贡献应按实际提交、调试和测试记录说明。若老师要求每人亲自新增两个组件，现有项目调用只能证明项目使用过，不能单凭依赖表证明个人完成。

## 10 分钟演练顺序

| 时间 | 主讲 | 演示与交接 |
| --- | --- | --- |
| 0–1 分钟 | 你 | 画出浏览器 → Nginx → 两个 MES 节点 → 主从数据库。指出查询和通知为何单独部署。 |
| 1–3 分钟 | 你 | 打开计划向导和派工页。讲库存参考、缓存、订单数量校验，顺着改派事件讲异步通知。 |
| 3–5 分钟 | 你 | 用 10 件报 6 件后断网的例子讲重试。把工单号、批次号、送检量交给队友。 |
| 5–7 分钟 | 队友 | 找到同批检验单，区分抽样与整批数量，展示 Excel 和人工选位入库后唯一流水。 |
| 7–9 分钟 | 队友 | 展示历史流水读库、工单追溯和地图。重点演示一条 WebSocket 提示如何触发一次新的 HTTP 查询。 |
| 9–10 分钟 | 队友 | 展示质检列表优化数据及适用范围，说明监控如何定位故障。两人一起说明云部署边界。 |

每人也要会回答对方的一个问题。你解释为什么库存确认必须走主库，队友解释重复发送一条消息为什么不会多出一条通知。时间紧时先演示五段业务，把三种负载策略和图谱细节留给提问。

## 演示前核对

- **看版本和环境。** [部署说明](../../backend/deploy/training/README.md) 对应独立实训环境。普通开发启动不保证所有模块开启。前端构建时分别核对 `VITE_TRAINING_INTEGRATION`、`VITE_TRAINING_POI`、`VITE_TRAINING_REALTIME`、`VITE_TRAINING_GRAPH`、`VITE_TRAINING_GRAPH_AUTO_SYNC`、`VITE_TRAINING_OPERATIONS`。后端还要启用对应服务，自动图谱和历史监控分别看 `-WithGraphSync`、`-WithMonitoring`。
- **选一张可追溯的演示单。** 提前确认同一工单在五个角色页能查到，图谱已授权该订单。没有演示环境时展示已有记录和源码。故障注入、实际报工和入库只用隔离副本，不在原业务库操作。助手只展示调用代码，不确认方案。
- **分清历史验收和现场运行。** [11 月 30 日组件、性能与故障验收](../../docs/training/acceptance.md) 提供双节点和性能基线。[12 月 7 日五段业务与大屏记录](../../docs/training/2026-12-07-training-update.md) 补充 12 台正常批、10 台返修批、18 个大屏观察点，以及图谱自动同步与监控。[12 月 18 日五项修复](../../docs/training/2026-12-18-five-fixes-completion.md) 覆盖订单超排、报工重试、改派与重排刷新、从库探针和旧检验批量。这次整理是代码与记录核查，没有重新启动整套环境。

## planning

**生产计划与RMI**

**计划向导为什么能显示库存，紧急插单又怎么避免多排？**

计划员打开生产计划工作台，选产品后看现存量和可用量。缺料、故障或插单时先预览影响范围，确认时再核对版本和订单剩余量。

> 计划向导 → MES 客户端 → RMI 注册表 → 独立查询服务 → 库存参考。保存计划另走主库事务。

**代码入口**　[计划页面](../../frontend/src/modules/planning/components) · [远程客户端](../../backend/src/main/java/com/upc/computer/modules/integration) · [RMI契约](../../backend/services/integration-contracts/src/main/java/com/upc/training/contracts) · [远程查询服务](../../backend/services/integration-service/src/main/java/com/upc/training/integration) · [查询测试](../../backend/services/integration-service/src/test/java/com/upc/training/integration) · [PlanRescheduleEngine.java](../../backend/src/main/java/com/upc/computer/modules/planning/PlanRescheduleEngine.java) · [PlanRescheduleDialog.vue](../../frontend/src/modules/planning/components/PlanRescheduleDialog.vue)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [ManualPlanWizard.vue · 27](../../frontend/src/modules/planning/components/ManualPlanWizard.vue#L27) | 页面显示库存参考和服务不可用提示 |
| [MesPlannerSchedulingService.java · 739](../../backend/src/main/java/com/upc/computer/service/MesPlannerSchedulingService.java#L739) | 计划向导按物料编码调用 inventory，汇总库存 |
| [TrainingIntegrationClient.java · 23](../../backend/src/main/java/com/upc/computer/modules/integration/TrainingIntegrationClient.java#L23) | 查找 InventoryQuery 代理，调用 remote.query |
| [InventoryQueryRemote.java · 1](../../backend/services/integration-contracts/src/main/java/com/upc/training/contracts/InventoryQueryRemote.java#L1) | 共享 Java 远程接口，查 Remote、RemoteException |
| [IntegrationConfiguration.java · 21](../../backend/services/integration-service/src/main/java/com/upc/training/integration/IntegrationConfiguration.java#L21) | 建立注册表，导出对象并绑定名字 |
| [IntegrationQueries.java · 12](../../backend/services/integration-service/src/main/java/com/upc/training/integration/IntegrationQueries.java#L12) | 独立进程校验签名并查库存 |
| [PlanRescheduleService.java · 114](../../backend/src/main/java/com/upc/computer/modules/planning/PlanRescheduleService.java#L114) | confirm 重新核对预览版本 |
| [OrderLineAllocationGuard.java · 41](../../backend/src/main/java/com/upc/computer/modules/planning/OrderLineAllocationGuard.java#L41) | requireCapacity 检查订单行剩余额度 |

### 两人互问

**远程代理和普通 Java 调用差在哪？**

调用方拿到代理，方法参数和返回值跨进程传输。连接可能超时，所以查询失败要提示不可用，不能把未知库存显示成零。

**需求 10 件，紧急插单已占 10 件，普通入口还能再排 10 件吗？**

不能。先按统一顺序锁订单，再核对订单行和有效计划。已完成的计划仍计入，取消才释放。即使两个人同时保存，后一个也要重读。

### 测试与记录

- [integration-query-audit.py](../../tools/training/integration-query-audit.py)
- [OrderLineAllocationRegressionTest.java](../../backend/src/test/java/com/upc/computer/modules/planning/OrderLineAllocationRegressionTest.java)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

### 业务细节

计划员或管理员在「生产计划工作台 → 计划列表 → 重排」查看预览。计划详情中的「动态重排」使用同一入口。取消预览无需回退。完成确认后，在受影响计划的「详情 → 版本」可查到调整原因、确认账号、版本与时间。

| 情景 | 输入及计算依据 |
|---|---|
| 缺料 | 选择物料、生效日和预计足量到料日。按尚未下发计划的开工顺序，用有效 BOM、损耗和主库可用量分配共享库存。可下调情景可用量做试算。到料日未定时标示待定。 |
| 设备故障 | 选择实际设备及停用、恢复日期。用设备工序的开始与结束时间判断重叠。恢复日零时起可用，未受影响的设备与计划保留原安排。 |
| 紧急插单 | 选择已审核、尚有未排数量的订单行和最早开工日。校验有效 BOM、主库库存及对其他计划的用料影响，按实际工艺路线、标准工时和可用设备排出紧急草稿。等早可开工的设备优先选对其他计划干扰较少的一台。 |

现有计划按自然日整体平移，保留批次内部工序时段及持续时间。已下发工单、已开工任务的占用固定。缺失恢复日期、设备排程或有效工艺时，页面显示阻断原因。订单行的预计可交日取覆盖该行数量的最后一批预计完工日期，整单取各未交行的最晚日期。未排足的行显示待定。可交日是生产齐套估算，物流运输不在此模型内。客户要求交期保存在原订单，不随重排改写。

### 接口与持久化

三个接口均为 POST，使用现有 MES 登录鉴权。路径前缀为 `/mes/planner/reschedule/{计划号}`。

| 路径后缀 | 行为 |
|---|---|
| `/options` | 读取主库物料、设备、待插单订单行及计划的默认选择。 |
| `/preview` | 在主库只读事务中计算关联计划、订单行、原预计日期、新预计日期和该情景的预览版本。 |
| `/confirm` | 接收原情景、预览版本和调整原因。在主库可串行化事务中锁定入口计划并重新计算，再更新计划、明细、工序以及版本历史。有冲突返回业务码 409。确认身份取自服务器验证的登录会话。 |

复用现有排程和历史表，无新增数据库迁移。每份被改动的计划在 `production_plan_history` 留一条 `RESCHEDULE` 记录，其中保存计划调整前后日期、订单行依据和确认人。紧急插单创建一份关联实际订单行的草稿，继续走原有发布、提交和派工流程。接口写入失败时，整笔调整及历史一起回滚。已经确认的业务调整需要后续留痕修订，撤回代码不会撤销历史业务操作。

### 隔离验收

`tools/training/plan-reschedule-audit.py` 只接受 23306 上名称为 `mes_demo_replan_数字` 的专用副本和受限测试账号，真实前端入口为 28190。它创建独立测试订单、设备、物料和时段，验证预览无写入、权限、库存及版本冲突、拆批、并发确认、历史写入失败的事务回滚，以及真实浏览器内的故障重排。测试 JSON、数据库配置和登录口令保存在项目外。

```powershell
# $run 是隔离副本目录，MES_PLAN_TEST_PASSWORD 由当前终端传入。
py -3 tools/training/plan-reschedule-audit.py --config "$run/private.json" --output "$run/checks/plan-reschedule.json"
```

## dispatch

**主管派工与RabbitMQ**

**主管改派后，谁应该收到通知？消息队列停了会怎样？**

在工单派工页找一条异常任务。指出原操作员、剩余数量和目标设备，再说明改派时要重查人、机和任务版本。

> 业务变更与待发事件一起写 MySQL → 发布器发送给 RabbitMQ → 通知服务去重入库 → 确认消费。

**代码入口**　[业务事件](../../backend/src/main/java/com/upc/computer/modules/messaging) · [通知服务](../../backend/services/notification-service/src/main/java/com/upc/training/notification) · [事件测试](../../backend/src/test/java/com/upc/computer/modules/messaging) · [通知测试](../../backend/services/notification-service/src/test/java/com/upc/training/notification) · [DispatchExceptionController.java](../../backend/src/main/java/com/upc/computer/modules/dispatch/DispatchExceptionController.java) · [DispatchView.vue](../../frontend/src/modules/dispatch/views/DispatchView.vue)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [DispatchExceptions.vue · 1](../../frontend/src/modules/dispatch/components/DispatchExceptions.vue#L1) | 积压、超时、故障等异常入口 |
| [MesWorkflowService.java · 1321](../../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java#L1321) | createDispatch 创建派工 |
| [DispatchExceptionService.java · 152](../../backend/src/main/java/com/upc/computer/modules/dispatch/DispatchExceptionService.java#L152) | apply 复核资源，181 行发出改派或催办事件 |
| [OutboxStore.java · 12](../../backend/src/main/java/com/upc/computer/modules/messaging/OutboxStore.java#L12) | append 用 Jackson 把事件写成 JSON，保存到待发表 |
| [OutboxRelay.java · 6](../../backend/src/main/java/com/upc/computer/modules/messaging/OutboxRelay.java#L6) | 领取、发送、标记已发或安排重试 |
| [TrainingEventConfiguration.java · 20](../../backend/src/main/java/com/upc/computer/modules/messaging/TrainingEventConfiguration.java#L20) | RabbitMQ 交换机、发布确认和定时任务 |
| [NotificationConsumer.java · 18](../../backend/services/notification-service/src/main/java/com/upc/training/notification/NotificationConsumer.java#L18) | 手动确认消费，失败重试或进死信队列 |
| [InboxRepository.java · 15](../../backend/services/notification-service/src/main/java/com/upc/training/notification/InboxRepository.java#L15) | 解析事件并去重，保存收件箱 |
| [RealtimeHub.java · 42](../../backend/src/main/java/com/upc/computer/modules/realtime/RealtimeHub.java#L42) | 按账号和角色决定谁收刷新提示 |

### 两人互问

**业务成功后消息没发出去怎么办？**

数据库中还有待发记录，发布器会重试。如果消息已发但确认丢失，可能重复投递，消费端按 eventId 去重。不能承诺消息只传一次。

**原操作员也收到了消息，会看到新操作员的派工详情吗？**

原操作员只收到刷新提示，用自己的权限重新查列表。新操作员才是新通知的收件人。提醒和业务详情分别控制权限。

### 测试与记录

- [001_event_outbox.sql](../../sql/training/001_event_outbox.sql)
- [002_notification_dedup.sql](../../sql/training/002_notification_dedup.sql)
- [notification-fault-audit.py](../../tools/training/notification-fault-audit.py)
- [PlanningChangeScopeTest.java](../../backend/src/test/java/com/upc/computer/modules/realtime/PlanningChangeScopeTest.java)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

### 业务细节

生产主管打开「工单派工 → 异常联查」，按异常类型或业务编号查找任务。点击「联查」可查看工单、计划、下发时间、操作员、设备、报警号、报工单和历史处置。已处理的任务可从「工单派工」列表所在行再次进入。

| 页面提示 | 判定依据 |
| --- | --- |
| 任务积压 | 同一操作员或同一设备有至少 2 张仍有余量的待接派工。列表分别显示两种排队数。 |
| 超时未接单 | 派工仍待接收，有下发时间且未登记接单，已等满 30 分钟。换人重新下发后重新计时。 |
| 设备故障/停用 | 设备标记故障、维保或报废，或该设备有未关闭的设备报警。报警未登记设备时，按明确关联的派工号查找。 |

积压阈值和接单时限分别由 Spring 配置 `mes.dispatch.exceptions.backlog-threshold` 和 `mes.dispatch.exceptions.accept-timeout-minutes` 控制。默认值分别为 2 张和 30 分钟。两项都是演示业务规则，可按车间规则设置。

### 主管如何处置

- 催办时填写原因并确认。当前操作员在派工通知里查看催办；主管可核对发送账号、时间和接收人。
- 调整时选择目标操作员和设备并填写原因。系统按当前工序、岗位、车间、设备类型、报警和在途占用筛选组合。新调入的资源已有待接派工时也会被排除。普通派工仍允许在同一人或设备上排队。
- 换人后，任务回到待接单，新操作员接单后可继续剩余工作。仅更换设备时保留接单人；已开工任务回到已接收，操作员需重新开工。
- 已报数量取同一派工的已提交、已确认报工之和，剩余数量为派工数减有效报工。若该和数与派工表累计不符或数量越界，页面提示核对并停用调整。原报工单保留提交人、设备和数量。
- 两位主管查看了同一版本时，第一笔有效确认生效。另一位会看到冲突原因和最新详情，需重新选择。处置记录保留操作时的登录账号、原因、调整前后人员设备和当时数量。

### 部署与接口

在目标 MES 环境用 MySQL 客户端连接到指定数据库，执行 `SOURCE D:/mes-production-assistant/sql/migrations/dispatch_supervisor_action.sql`。该迁移可重复运行，只新建主管处置回执表。应用账号需要读写该表。验收脚本仅供独立副本使用。

接口使用已有主管/管理员权限和 MES 登录令牌，前缀为 `/mes/manager/dispatch-exceptions`。四个接口均使用 `POST`。

| 路径 | 用途 |
| --- | --- |
| `/list` | 取得异常派工与本次查询的阈值和时间。 |
| `/{派工号}/detail` | 取得异常依据、当前版本、可选人员设备、有效数量、各笔报工和历史。 |
| `/{派工号}/remind` | 提交详情中的 `version` 和 `reason`。 |
| `/{派工号}/adjust` | 再提交 `targetOperatorId` 和 `targetEquipmentId`。 |

确认时从主库锁定派工和资源，再校验版本和资格。过期或资源冲突返回 MES 业务码 `409`。归属更新与主管处置回执在同一事务内。操作员通知复用原通知服务，独立部署关闭消息服务时从已提交的回执读取。

### Windows 独立验收

`tools/training/dispatch-exception-audit.py` 使用真实浏览器会话、MES 受保护接口和 MySQL 数据核对。专用后端代理入口为 `http://127.0.0.1:28290`，测试数据库必须位于本机 `23306`、名称为 `mes_demo_dispatch_数字`，并使用仅拥有该库权限的 `dx_` 账号。脚本先核对 HTTP 服务能读到专用标记，再临时腾出副本里三个演示操作员，结束时恢复原派工状态。测试用业务单据保留供复查。

在已安装 PyMySQL、Requests、Playwright 的 Python 环境中，从仓库根目录运行。`$run` 指向副本目录，私有 JSON 需含 `database`、`username` 和 `password`；`MES_DISPATCH_TEST_PASSWORD` 从当前终端传入，使用已安装的 Chromium 时可指定 `MES_TEST_CHROMIUM`。

```powershell
py -3 -X utf8 tools/training/dispatch-exception-audit.py --config "$run/private.json" --output "$run/checks/dispatch.json"
```

## production

**操作员生产与报工**

**操作员报工后断网，刷新再点一次会不会多生产一批？**

打开“我的派工”，按接单、开工、停复工、报工、送检的顺序说明。用任务 10 件、先报 6 件的例子讲重试。

> 前端保存本次请求编号和原内容 → 后端按派工、人员、编号确定报工单号 → 已成功就核对并返回原回执。

**代码入口**　[操作台](../../frontend/src/modules/production/components) · [生产页面](../../frontend/src/modules/production/views) · [MyDispatchView.vue](../../frontend/src/modules/production/views/MyDispatchView.vue) · [ProductionTimePanel.vue](../../frontend/src/modules/production/components/ProductionTimePanel.vue)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [OperatorProcessWorkbench.vue · 1](../../frontend/src/modules/production/components/OperatorProcessWorkbench.vue#L1) | 操作员表单、待确认状态和恢复入口 |
| [MesWorkflowService.java · 1504](../../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java#L1504) | acceptDispatch 接单，随后是开工检查 |
| [OperatorProductionTime.java · 124](../../backend/src/main/java/com/upc/computer/modules/production/OperatorProductionTime.java#L124) | netSeconds 扣除停工时段 |
| [workReportRetry.js · 2](../../frontend/src/modules/production/utils/workReportRetry.js#L2) | 按账号保留请求编号和字段，restoreOriginal 恢复原内容 |
| [MesWorkflowService.java · 1715](../../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java#L1715) | submitReport 从 1715 行起核对 requestId、数量、时间和备注 |
| [MesWorkflowService.java · 1865](../../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java#L1865) | submitToInspection 进入送检 |

### 两人互问

**界面只剩 4 件时，为什么重试仍显示 6 件？**

前一次可能已经成功。把 6 改成 4 并生成新编号，就可能再记一笔。保留原编号和原内容，可以向服务端取回同一笔回执。

**如果真的填错了呢？**

明确修正时仍沿用同一编号。若原单已成功且内容不同，后端拒绝覆盖，可恢复原内容核对。结果未明时先不继续送检。

### 测试与记录

- [OperatorProcessWorkbench.test.js](../../frontend/src/modules/production/components/OperatorProcessWorkbench.test.js)
- [workReportRetry.test.js](../../frontend/src/modules/production/utils/workReportRetry.test.js)
- [operator-production-audit.py](../../tools/training/operator-production-audit.py)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

### 业务细节

操作员进入「我的派工」，点对应行的「停复工记录」。正在生产且有剩余数量的任务可以选择缺料、设备故障、质量、工艺或安全异常，填写原因后点「上报并停工」。系统把派工、工单、设备和当前登录人关联到一张安灯单。主管在「工单派工」对应行的同名入口可以核对停工时间、复工时间、原因、操作账号、报警号和逐笔报工。

操作员也可以从「工序报工」处理当前派工。停工期间原派工继续占用人员和设备，新增报工受服务端校验。恢复后要填写处理结果并确认复工。对于设备故障，原设备的故障状态和未关闭的设备报警均会阻止复工；缺料上报保留设备原状态。停复工与安灯处理各有自己的操作记录。主管调整到可用备用设备后，新安排仍须走原接单或开工流程，打开的停工还要由当前操作员确认恢复。

### 数量与时间如何核对

- **本工序已报量**取该派工的已提交和已确认报工合计。与派工表累计不一致时，页面同时展示两个数，并阻止新增报工，供主管核对。
- **工单齐套完成量**沿用现有计算方式。同工序的并行派工先合计，再取八道生产工序中的最小完成量。八道工序各报 10 台时，齐套完成 10 台。质检和仓储继续使用原有放行与入库规则。
- **已报有效工时**取已提交、已确认报工的净秒数。每笔依据实际登记区间计算，从本次人员设备的开工时间起，扣除与之重叠的停工时段及先前已计时段。重叠仅扣一次。每笔原报工表的小时数保留两位小数，页面汇总使用净秒数。尚未登记报工的运行时间不会提前计入。
- 开始时间优先预填本次开工或上次有效报工结束时间。结束时间留空时取服务端提交时间。对缺少实际开工时间的历史记录，由操作员填写已知的开始时间。部署以前的报工保留原登记工时，页面注明历史笔数。
- 停工的截止时间取复工时间；仍在停工时显示截至本次查询的已停时长。操作员刷新页面或重发同一报工，服务端按原请求回执核对，避免增加数量。

### 数据库与部署

在选定的 MES 数据库中执行 `sql/migrations/operator_production_time.sql`。脚本幂等创建 `mes_dispatch_work_event`，记录开工、停工、复工和报工计时回执。它使用现有派工、安灯、设备与报工表。已有业务记录无需回填。更新前后端后，未执行迁移的库会在新面板显示启用提示。

前端通过原有 `POST /mes/action` 提交 `productionTimeDetail`、`stopProduction`、`resumeProduction`，沿用原登录会话。详情接收 `dispatchId`；停工需提交详情版本 `version`、唯一 `requestId`、原因类型 `category` 和说明 `reason`；复工提交版本、请求标识和恢复说明。类型取 `MATERIAL`、`EQUIPMENT`、`QUALITY`、`PROCESS` 或 `SAFETY`。冲突返回业务码 409。主管和管理员可查看详情，停复工写入核对派工实际归属。

### Windows 独立验收

验收脚本 `tools/training/operator-production-audit.py` 使用副本网页、实际业务 API、两个操作端角色及设备处理账号，并与 MySQL 原始记录交叉核对。网页地址为 `http://127.0.0.1:28390`，后端为 `28388`，数据库必须是本机 `23306` 上的 `mes_demo_operator_数字`，并使用权限仅限本库的 `op_` 账号。验收所需的原始数据来自仓库公开的演示快照。通过网页发起停复工、模拟成功回执丢失后刷新重试，并完成八道工序的报工。60 分钟场景通过调整专用测试记录的时间戳复现。脚本退出时会恢复测试临时腾出的原派工。

先在独立副本应用本次迁移及联测主管换机所需的 `dispatch_supervisor_action.sql`。使用安装了 PyMySQL、Requests、Playwright 的 Python，从仓库根目录在 PowerShell 执行以下命令。`$run` 为副本目录，`private.json` 需含 `database`、`username` 和 `password`。演示账号密码由进程变量 `MES_OPERATOR_TEST_PASSWORD` 提供，可用 `MES_TEST_CHROMIUM` 指向已安装的 Chromium。

```powershell
py -3 -X utf8 tools/training/operator-production-audit.py --config "$run/private.json" --output "$run/checks/operator.json"
```

## cache

**Memcached缓存**

**计划员反复打开同一份物料清单，哪些查询能省下来？**

物料清单（BOM）、工艺路线、工序和静态库位目录经常查。展示缓存白名单和命中计数，再指出实时库存、占用判断和最终确认仍查主库。

> 允许缓存的查询 → 按用户、角色、参数和版本找缓存 → 未命中查库并回填 → 资料变更后用新版本，旧键清理可重试。

**代码入口**　[后端](../../backend/src/main/java/com/upc/computer/modules/cache) · [测试](../../backend/src/test/java/com/upc/computer/modules/cache) · [compose.yaml](../../backend/deploy/training/compose.yaml)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [ReferenceCacheInterceptor.java · 16](../../backend/src/main/java/com/upc/computer/modules/cache/ReferenceCacheInterceptor.java#L16) | MyBatis 拦截器限定可缓存的查询及上下文 |
| [ProductionReferenceCache.java · 12](../../backend/src/main/java/com/upc/computer/modules/cache/ProductionReferenceCache.java#L12) | get 读取版本、处理命中和回源，回填有效期 300 秒 |
| [MemcachedBackend.java · 19](../../backend/src/main/java/com/upc/computer/modules/cache/MemcachedBackend.java#L19) | 实际 get、set、delete 协议操作 |
| [ReferenceWriteAspect.java · 9](../../backend/src/main/java/com/upc/computer/modules/cache/ReferenceWriteAspect.java#L9) | 拦截 BOM、路线和工序等写操作 |
| [ReferenceRevisionStore.java · 21](../../backend/src/main/java/com/upc/computer/modules/cache/ReferenceRevisionStore.java#L21) | mutate 更新版本，retryInvalidations 处理失效 |
| [ReferenceCacheController.java · 12](../../backend/src/main/java/com/upc/computer/modules/cache/ReferenceCacheController.java#L12) | 管理员看 hits、misses、contentLoads、fallbacks |

### 两人互问

**命中缓存是不是完全不访问数据库？**

仍可能读版本号。节省的是反复读取整份业务明细的开销。Memcached 不可用时回源查询，不能让缓存故障阻断生产。

**为什么不把库存决策也缓存五分钟？**

两位主管可能同时看到同一份可用量。库存随领用和入库改变，提交时必须按最新记录复核。课件的 add 是命令示例，项目使用 get、set 和 delete。

### 测试与记录

- [004_reference_cache.sql](../../sql/training/004_reference_cache.sql)
- [reference-cache-audit.py](../../tools/training/reference-cache-audit.py)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

## cluster

**Docker与分布式状态**

**两台 MES 之间切换，为什么不用重新登录？项目拆成了几个服务？**

在 Compose 里指出 mes-a、mes-b 是同一后端的两份实例。在云部署配置中打开 inventory-query 和 file-service，两个进程共用核心镜像，各自有独立的入口、端口和健康检查。库存对账的读操作经过只读账号，服务失联会回到原查询。盘点写入、版本校验和事务仍由 MES 完成。

> 浏览器 → Nginx → 任一 MES 内嵌 Tomcat → 共享 Redis 登录态、MySQL 持久状态。云配置下，两个节点经内部 HTTP 调用统一文件服务。

**代码入口**　[部署](../../backend/deploy/training) · [节点协调](../../backend/src/main/java/com/upc/computer/modules/cluster) · [身份校验](../../backend/src/main/java/com/upc/computer/modules/security) · [节点测试](../../backend/src/test/java/com/upc/computer/modules/cluster) · [实训表结构](../../sql/training) · [Start-TrainingStack.ps1](../../tools/training/Start-TrainingStack.ps1) · [application-training-core.yaml](../../backend/src/main/resources/application-training-core.yaml)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [compose.yaml · 126](../../backend/deploy/training/compose.yaml#L126) | 对比 126、147 行两个 MES 节点，查看共享卷和各自日志卷 |
| [java.Dockerfile · 1](../../backend/deploy/training/java.Dockerfile#L1) | 镜像如何运行已打包的 Java 程序 |
| [pom.xml · 1](../../backend/pom.xml#L1) | 搜索 spring-boot-starter-web，说明内嵌 Tomcat |
| [AuthServiceImpl.java · 164](../../backend/src/main/java/com/upc/computer/service/impl/AuthServiceImpl.java#L164) | 共享 Redis 登录会话的写入、读取和退出 |
| [ScheduledLeader.java · 17](../../backend/src/main/java/com/upc/computer/modules/cluster/ScheduledLeader.java#L17) | 通过数据库连接持有 GET_LOCK，避免两边同时调度 |
| [ProposalLock.java · 14](../../backend/src/main/java/com/upc/computer/modules/cluster/ProposalLock.java#L14) | 方案确认的跨节点互斥，只读讲解 |
| [JwtUtil.java · 41](../../backend/src/main/java/com/upc/computer/common/JwtUtil.java#L41) | 额外组件 JJWT 创建令牌并校验签名 |
| [DifyWorkflowClient.java · 31](../../backend/src/main/java/com/upc/computer/assistant/v2/agent/DifyWorkflowClient.java#L31) | 额外组件 OkHttp 设置连接、读取、整次调用超时，只读讲解 |

### 两人互问

**双节点就是两个微服务吗？**

同一代码运行两份解决分摊请求。拆出独立查询、通知等进程才体现按职责分服务。五段生产业务没有各自独立部署。

**云化做到了哪一步？**

[云部署预检](../../tools/training/cloud-preflight.py) 检查域名、证书、独立密钥、卷和端口。本机使用临时证书验证了 HTTPS。上传文件由独立服务保存到持久卷，节点 A 上传、节点 B 取回，图片还会核对用户和会话。尚未在两台物理机或公网云主机上验收，也没有验证云端容灾。

### 测试与记录

- [cluster-audit.py](../../tools/training/cluster-audit.py)
- [003_core_task_persistence.sql](../../sql/training/003_core_task_persistence.sql)
- [README.md](../../backend/deploy/training/README.md)
- [README.md](../../sql/demo/README.md)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

## load-balancing

**Nginx与浏览器优化**

**怎么证明两个 Tomcat 都在处理请求？浏览器下载量又是怎么降下来的？**

指向同一个 /api/ 入口。对比三份配置中的 upstream，再看重复请求返回的 X-MES-Instance 和 Network 中的 Content-Encoding。

> 普通 MES 接口转发到 mes_nodes。助手对话走独立网关。带版本的静态资源长期缓存，入口 HTML 要重新验证。

**代码入口**　[三种策略](../../backend/deploy/training/nginx) · [nginx-acceptance.py](../../tools/training/nginx-acceptance.py)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [round-robin.conf · 10](../../backend/deploy/training/nginx/round-robin.conf#L10) | 默认轮询，两个节点和故障参数 |
| [least-connections.conf · 13](../../backend/deploy/training/nginx/least-connections.conf#L13) | least_conn 优先给当前活跃连接较少的节点 |
| [ip-hash.conf · 13](../../backend/deploy/training/nginx/ip-hash.conf#L13) | ip_hash 按来源 IP 分配 |
| [round-robin.conf · 16](../../backend/deploy/training/nginx/round-robin.conf#L16) | gzip 类型和体积门槛，静态缓存及 WebSocket 转发 |
| [RequestTraceFilter.java · 23](../../backend/src/main/java/com/upc/computer/modules/observability/RequestTraceFilter.java#L23) | 定位 X-MES-Instance 和 X-Trace-Id |

### 两人互问

**三种策略如何验证？**

一次启用一套。轮询看两节点分布，最少连接要保留进行中的长连接，IP 哈希用不同网段客户端。浏览器共用出口时可能集中到同一节点。

**节点坏了，正在执行的报工是否一定成功？**

不能保证。可用节点承接后续请求，原连接可能中断。报工结果不明时参照 [production](#production) 用原编号核对。前端传输方面，历史样本入口 JS 从 709449 字节压到 273468 字节。

### 测试与记录

- [nginx-acceptance.py](../../tools/training/nginx-acceptance.py)
- [frontend-delivery-audit.py](../../tools/training/frontend-delivery-audit.py)
- [cluster-performance.py](../../tools/training/cluster-performance.py)
- [acceptance.md](../../docs/training/acceptance.md)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

## quality

**质检追溯与POI**

**一批送检 100 件，只抽检 5 件，系统该记多少？**

从成品质检记录打开检验单，找送检批量、抽样结果和返修复检记录。展示质检报告导出，将编号、数量和版本与页面核对。

> 报工送检 → 记录批量依据 → 质检判定及复检历史 → 合格后生成待入库任务。报表读已保存的记录。

**代码入口**　[质检页面](../../frontend/src/modules/quality/views) · [质检组件](../../frontend/src/modules/quality/components) · [导出服务](../../backend/src/main/java/com/upc/computer/modules/quality) · [导出测试](../../backend/src/test/java/com/upc/computer/modules/quality) · [QualityExceptionController.java](../../backend/src/main/java/com/upc/computer/modules/quality/QualityExceptionController.java) · [quality.js](../../frontend/src/modules/quality/api/quality.js)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [QualityExceptions.vue · 1](../../frontend/src/modules/quality/components/QualityExceptions.vue#L1) | 按物料、设备和批次查看异常 |
| [QualityExceptionQuery.java · 45](../../backend/src/main/java/com/upc/computer/modules/quality/QualityExceptionQuery.java#L45) | trend 统计趋势，detail 查原检和返修 |
| [QualityTraceEvidence.java · 55](../../backend/src/main/java/com/upc/computer/service/QualityTraceEvidence.java#L55) | productionQuotaLots 按检验编号和 ID 核对批量 |
| [MesWorkflowService.java · 3927](../../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java#L3927) | normalInspectionSubmittedQty 计算占用额度 |
| [QualityReportPanel.vue · 121](../../frontend/src/modules/quality/components/QualityReportPanel.vue#L121) | VITE_TRAINING_POI 控制实训导出入口 |
| [QualityExcelExporter.java · 10](../../backend/src/main/java/com/upc/computer/modules/quality/QualityExcelExporter.java#L10) | 在只读事务中读取质检记录 |
| [QualityWorkbook.java · 9](../../backend/src/main/java/com/upc/computer/modules/quality/QualityWorkbook.java#L9) | Apache POI 的 XSSFWorkbook 生成三张表 |
| [QualitySampleEvidenceService.java · 153](../../backend/src/main/java/com/upc/computer/modules/quality/QualitySampleEvidenceService.java#L153) | 额外组件 Hutool 计算内容摘要，对比同一请求的内容 |

### 两人互问

**抽检合格 5 件，是否还能再送检 95 件？**

如果可靠记录证明整批 100 件已经送检且仍占用额度，就不能再送 95 件。抽检数只说明检了多少件。缺少可靠批量依据要先核对，最终可入库量还要看放行判定。

**怎么证明用了 POI？**

打开 QualityWorkbook.render，指出 XSSFWorkbook 和三个工作表的创建代码。实训入口由服务端生成质检摘要、检测项、检验版本历史。

### 测试与记录

- [LegacyInspectionQuotaTest.java](../../backend/src/test/java/com/upc/computer/service/LegacyInspectionQuotaTest.java)
- [quality-export-audit.py](../../tools/training/quality-export-audit.py)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

### 业务细节

质检员在「成品质量追溯」或「物料质量追溯」点「异常联查」。可以组合选择物料、来源报工设备、完整批次号和登记日期，再从明细进入检验履历。物料入口支持来料和半成品类别。也可以用原追溯入口搜索检验单号，选中后点「查看历次检验与返修」。

### 趋势和数量

趋势按不合格品登记时间统计，一条登记计一次。每日图包含零登记的日期，展开可查看每天各类缺陷的条数。默认展示最后一条匹配登记所在日及此前 29 天。手动选择的区间上限为 366 天。登记数量按单据和物料原单位列在明细里；登记条数、样本不合格件数和失败检验项条数各有独立口径。

设备关联取自不合格品明确引用的报工；登记没有引用报工时才用检验单的来源报工。系统核对工单、物料、批次，再展示报工保存的设备。筛选「未关联设备」可找出证据不全的记录。此关联供追溯使用，设备是否造成缺陷还需现场核实。

来料登记保存原始来料批量，生产送检保存本次实际送检量。历史单可依据原送检回执、来自生产报工的建单快照，或来料建单时明确保存的批量恢复。缺少依据显示「未记录」。每轮抽检、合格和不合格数显示在对应检验快照中。

### 返修与复检

1. 在「不合格品」选择「返工修复」，填写实际返修措施后确认。关联原单已判失败时，记录指向修前的判定轮次，原单进入「复检处理」。
2. 质检员登记本轮抽检量和结论。复检失败须填写不合格件数，一个失败结论本身不会登记为已报废。再次返修将保留新的一组修前、修后关联。
3. 如果原流程单独下达返修派工，系统按不合格品、派工、返修报工和子检验单关联，可从两张检验单查到同一组记录。历史数据只有在原回执中的不合格品号与子单实际报工、派工、工单及物料对应时才关联。同批、同工单的其他检验仍分别保留。
4. 展开「历次检验记录」可查每次判定时的抽检量、判定人、备注，以及当时保存的项目实测值。历史数据没有原始轮次时只展示可核对的当前表头，并标明缺口。
5. 在联查页输入完整检验单号，可以查回已删除原单留存的检验快照。遇到业务编号复用时，可以按记录身份选择当前或历史单。历史快照不能发起入库。

### 成品入库校验

初检未通过、待复检、复检未通过及已关闭的检验单均不能确认成品入库。有合格样本的失败单同样受此限制。两个质检提交入口、历史待办补齐和仓储确认共用当前质检放行规则。仓储确认时锁定并重读源质检单，核对单据身份、批量、抽检结果和本次放行数。有效成品通过或原有明确让步接收判定按送检批量扣除已登记样本不合格数；缺少批量或样本数量不自洽时需先核对。检验通过会生成待办，库存变动仍须仓储确认并产生唯一流水。已经过账的历史流水按原事实保留。

新生产送检单在建单时保存批量，抽检量由质检员实际登记。工单的常规送检额度也使用这份批量回执。对一批 100 台抽检 5 台，不会因此重新释放 95 台送检额度。

### 部署与复测

在目标 MES 数据库执行 `sql/migrations/quality_exception_trace.sql`。迁移幂等新建送检批量回执和返修关联表；检验快照与项目快照继续使用已有 `quality_inspection_round`、`quality_inspection_round_item`。本功能依赖原有质检历史迁移。

联查使用现有质检与管理员权限。只读操作均通过 `POST /mes/quality/exceptions` 下的 `/options`、`/trend`、`/find` 和 `/{inspectionId}/detail` 调用。趋势支持类别、物料、设备、批次、起止日期和页码；设备 ID 取 0 表示无可核实关联。

Windows 验收使用本机独立前端 28490、后端 28488、MySQL 23306。测试脚本只接受名称为 `mes_demo_quality_数字` 的副本及仅拥有该库权限的 `qc_` 用户。它通过真实网页和业务 API 操作，与 MySQL 快照、库存余额及流水核对；对照数据和模拟旧待办只写入验收副本。安装 PyMySQL、Requests、Playwright，并用 `MES_QUALITY_TEST_PASSWORD` 提供演示口令。可用 `MES_TEST_CHROMIUM` 指定本机 Chromium。

```powershell
py -3 -X utf8 tools/training/quality-exception-audit.py --config "$run/private.json" --output "$run/checks/quality.json"
```

## warehouse

**仓储入库与库存对账**

**质检通过了，为什么仓库还要确认？两人同时点会入库两次吗？**

在入库页查同一批次的源检验单和可入库量。再按物料、仓库、库位和批次对照账面、实盘及流水。

> 检验放行 → 生成待办 → 人工选位 → 锁定并复核源检验单和已有凭证 → 写库存与流水。

**代码入口**　[仓储页面](../../frontend/src/modules/warehouse/views) · [仓储组件](../../frontend/src/modules/warehouse/components) · [WarehouseReconciliationController.java](../../backend/src/main/java/com/upc/computer/modules/warehouse/WarehouseReconciliationController.java) · [WarehouseLedgerQuery.java](../../backend/src/main/java/com/upc/computer/modules/warehouse/WarehouseLedgerQuery.java)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [MesWorkflowService.java · 256](../../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java#L256) | afterInspectionPassed 处理质检放行 |
| [WarehouseInboundHub.vue · 1](../../frontend/src/modules/warehouse/views/WarehouseInboundHub.vue#L1) | 人工选库位和确认的入口 |
| [MesWorkflowService.java · 2487](../../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java#L2487) | confirmInbound 核对待办、放行、来源、数量和重复凭证 |
| [InventoryReconciliation.vue · 1](../../frontend/src/modules/warehouse/components/InventoryReconciliation.vue#L1) | 库存联查与实盘记录界面 |
| [WarehouseReconciliation.java · 174](../../backend/src/main/java/com/upc/computer/modules/warehouse/WarehouseReconciliation.java#L174) | detail 查差异，count 核对版本及盘点请求编号 |

### 两人互问

**质检已通过，为什么还没看到库存增加？**

通过代表允许进入下一环节。仓管员确认实际存放位置并通过复核后才过账。如果放行记录改变，旧页面上的数量不能直接用。

**怎么防止重复入库？**

事务中锁定源质检单并核对入库凭证。已过账就拒绝，历史流水来源不清也要先核对。12 月 7 日记录中，正常批 12 台与返修批 10 台最终对应两笔入库流水。

### 测试与记录

- [WarehouseReconciliationTest.java](../../backend/src/test/java/com/upc/computer/modules/warehouse/WarehouseReconciliationTest.java)
- [warehouse-reconciliation-audit.py](../../tools/training/warehouse-reconciliation-audit.py)
- [five-stage-e2e-audit.py](../../tools/training/five-stage-e2e-audit.py)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

### 业务细节

### 仓管员操作

1. 从「仓储管理 → 库存容量查询 → 库存异常联查」选择物料，填完整批次和库位，点「查询库存」。同名库位可用仓库编号区分。「仅显示差异或待核」会列出账实有差额、账与流水不符、期初余额未知或有待核流水的记录。
2. 点「核对」查看该物料在该批次、库位的当前账面、预留、可用、启用时余额和原始过账流水。采购流水显示采购单，成品入库显示工单和可验证的源质检单。流水保留经办人、时间和原备注。旧记录缺少的编号会显示「未关联」。
3. 清点后填写实盘数量。发现差异时写下现场情况，可选「待核查」并关联本范围的一笔流水。实盘为零可以明确填 0。选定物料、仓库、已登记库位及批次后，「核对指定库位实物」也支持账面尚无此批次的盘盈。登记只保存盘点时点的账面、实盘、差额、原因、单据和登录人。后续收发不改写原盘点。
4. 点「查看缺料影响」或在明细点「查看此物料的缺料影响」。逐行核对生产计划、工单、尚需数量、可覆盖量和预计缺口。每种物料单独使用自己的计量单位。
5. 从「仓储管理 → 入库 → 成品入库」点待办，核对源质检单、批量、抽检数和可入库量，再选择库位并确认。若页面期间有新的检验记录，刷新放行状态并重新选位。每个源质检单只允许成功入库一次。

### 数量与来源

| 栏目 | 口径 |
| --- | --- |
| 当前账面 | 同物料、仓库、库位、批次下的在库数量之和。可用量和预留量另列。 |
| 盘点时差额 | 该次实盘减该次账面。未盘点显示「未盘点」。明细显示最近 20 次，数据库保留全部登记。 |
| 流水推算 | 启用时账面，加启用后的可信入库，减启用后的可信出库。新出现的组合从零起算。旧流水可浏览。只有历史流水、没有启用时余额的组合标记「期初待核」。 |
| 来源待核 | 库存主键和流水维度冲突、无主键且维度不足、方向未识别时，保留原记录供追查并排除其数量。待核状态优先于「相符」。 |
| 缺料估算 | 使用正常状态库存的可用量。先覆盖已下达工单，再覆盖已发布计划余量，最后覆盖草案和待审计划；各组按用料日排序。领料登记与流水有差异会提示复核。无领料任务的需求按计划或工单、有效 BOM 和损耗估算。查询时不修改计划，不预留库存。 |

「出入库记录」提供「库存过账流水」与「业务操作记录」两个来源。一次收货可以同时产生账务流水和操作日志。对账使用前者。来料采购按待收余量过账，成品按本次质检放行数量入库。跨库位销售出库为每个实际扣减库位各写一笔。

### 数据库与验收

在选定的 MES 库先完成原有质检历史和 P1 质检批量迁移，再执行 `sql/migrations/warehouse_inventory_reconciliation.sql`。在 Windows 的 MySQL 客户端内可使用下列命令。

```sql
SELECT DATABASE();
SOURCE D:/mes-production-assistant/sql/migrations/warehouse_inventory_reconciliation.sql
```

迁移新增启用时点、期初余额、实盘记录三张表及归集流水的只读视图。重复执行会保留首次启用的账面基准。成品确认在同一事务中锁定源质检单，重新核验当前放行状态、批量、来源身份及页面检验版本，使用唯一来源流水号提交库存、库位、条码及待办。采购确认锁采购单，领料与扫码按实际库存行扣账。

独立验收脚本使用 Windows 本机前端 28590、后端 28588 与隔离的 MySQL 23306。它先验证数据库名、账号权限和网页连接的物料标记，再创建演示单据。依赖 PyMySQL、Requests、Playwright 和 Chromium。实训副本的本地连接文件、演示用户口令和浏览器路径分别通过参数、`MES_WAREHOUSE_TEST_PASSWORD`、`MES_TEST_CHROMIUM` 提供。

```powershell
py -3 -X utf8 tools/training/warehouse-reconciliation-audit.py --config "$run/private.json" --output "$run/checks/warehouse.json"
```

## replication

**MySQL复制与读写分离**

**如果从库慢了，仓库会拿着旧库存办理入库吗？**

先讲复制怎样同步数据，再讲程序怎样选择数据库。打开质检历史或已过账流水的查询入口，对照历史验收记录中实际查询连接的 server_id。

> 主库 101 接收写入 → 从库 102 复制事务 → 仅指定历史查询先检查追平状态 → 满足条件读 102，否则读 101。

**代码入口**　[数据源与路由](../../backend/src/main/java/com/upc/computer/modules/replication) · [主从测试](../../backend/src/test/java/com/upc/computer/modules/replication) · [replica-routing-audit.py](../../tools/training/replica-routing-audit.py)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [compose.yaml · 25](../../backend/deploy/training/compose.yaml#L25) | 主库及 42 行起的从库配置，分别设置 server-id 和 GTID |
| [replicate-stack.py · 1](../../tools/training/replicate-stack.py#L1) | 实训副本的复制初始化脚本，只读查看 |
| [TrainingDataSources.java · 19](../../backend/src/main/java/com/upc/computer/modules/replication/TrainingDataSources.java#L19) | 路由数据源默认主库 |
| [ReplicaHealth.java · 19](../../backend/src/main/java/com/upc/computer/modules/replication/ReplicaHealth.java#L19) | inspect 比较已执行的事务集合，GTID_SUBSET 返回 1 代表覆盖 |
| [ReadReplicaAspect.java · 17](../../backend/src/main/java/com/upc/computer/modules/replication/ReadReplicaAspect.java#L17) | 判断现有事务、健康状态和断连回退策略 |
| [TrainingHistory.java · 11](../../backend/src/main/java/com/upc/computer/modules/replication/TrainingHistory.java#L11) | 生产、质检、库存三类历史查询 |
| [QualityReportHistoryService.java · 35](../../backend/src/main/java/com/upc/computer/modules/quality/QualityReportHistoryService.java#L35) | 质检历史报表使用 @ReadReplica |
| [WarehouseLedgerQuery.java · 28](../../backend/src/main/java/com/upc/computer/modules/warehouse/WarehouseLedgerQuery.java#L28) | 已过账仓储流水使用 @ReadReplica |

### 两人互问

**读请求是否全部交给从库？**

只有明确标注且满足条件的历史查询才分流。写入、当前库存、放行核验、入库和已有写事务继续用主库，读写分离不能代替事务校验。

**怎么证明从库没有落后？**

对本次读取，取主库已执行事务集合，在从库做包含判断。未覆盖、不可达或状态未知时回主库。历史演练看到 102 → 101 → 102，这不能保证复制永远零延迟。

### 测试与记录

- [ReplicaProbeContractTest.java](../../backend/src/test/java/com/upc/computer/modules/replication/ReplicaProbeContractTest.java)
- [ReplicaFenceRaceTest.java](../../backend/src/test/java/com/upc/computer/modules/replication/ReplicaFenceRaceTest.java)
- [quality-history-routing-audit.py](../../tools/training/quality-history-routing-audit.py)
- [warehouse-ledger-routing-audit.py](../../tools/training/warehouse-ledger-routing-audit.py)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

## traceability

**SOAP工单与Neo4j**

**同一张工单，为什么既能看追溯明细，又能看关系图？**

在主管的生产工单页打开追溯记录，再切到授权订单的关系图。沿订单、计划、工单、派工、报工、检验、入库逐段核对编号。

> 明细通过 SOAP 请求独立查询服务。图谱由业务事件触发，取授权订单的 MySQL 快照写进 Neo4j，页面读取时再比对来源。

**代码入口**　[SOAP客户端](../../backend/src/main/java/com/upc/computer/modules/integration) · [SOAP服务](../../backend/services/integration-service/src/main/java/com/upc/training/integration) · [图谱查询](../../backend/src/main/java/com/upc/computer/modules/traceability) · [图谱测试](../../backend/src/test/java/com/upc/computer/modules/traceability) · [GraphSourceVerifier.java](../../backend/src/main/java/com/upc/computer/modules/traceability/GraphSourceVerifier.java) · [graph-sync.yaml](../../backend/deploy/training/graph-sync.yaml)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [WorkOrderView.vue · 153](../../frontend/src/modules/traceability/WorkOrderView.vue#L153) | 工单追溯界面，199 和 212 行看功能开关 |
| [TrainingIntegrationClient.java · 31](../../backend/src/main/java/com/upc/computer/modules/integration/TrainingIntegrationClient.java#L31) | trace 构造 SOAP XML 请求并解析返回 |
| [TraceSoapController.java · 16](../../backend/services/integration-service/src/main/java/com/upc/training/integration/TraceSoapController.java#L16) | GET /soap?wsdl 提供契约，POST /soap 处理请求 |
| [IntegrationQueries.java · 20](../../backend/services/integration-service/src/main/java/com/upc/training/integration/IntegrationQueries.java#L20) | trace 按工单及权限查记录 |
| [graph-sync.py · 72](../../tools/training/graph-sync.py#L72) | 根据来源快照更新订单图谱，109 行起消费事件 |
| [business_store.py · 7](../../backend/assistant/rag/src/mes_knowledge/graph/business_store.py#L7) | 复用已有图谱存储类，按版本发布业务关系 |
| [TrainingGraphReader.java · 26](../../backend/src/main/java/com/upc/computer/modules/traceability/TrainingGraphReader.java#L26) | 读图时核对 SQL 数据指纹和关系来源 |
| [TrainingBusinessGraph.vue · 1](../../frontend/src/modules/traceability/TrainingBusinessGraph.vue#L1) | 前端订单关系图 |

### 两人互问

**RMI、SOAP 和 RabbitMQ 有什么区别？**

RMI 通过 Java 远程接口查库存，SOAP 通过 HTTP 交换 XML 查工单，两者都需要等待查询结果。RabbitMQ 把事件交给其他进程稍后处理。

**为什么不直接用 Neo4j 管库存？**

库存过账和生产事务由 MySQL 管。Neo4j 帮助查看多层关系，限定授权订单。图谱滞后会提示同步中，故障不阻断生产，恢复后可补齐。历史两批样本核对了 61 个节点和 84 条关系。

### 测试与记录

- [integration-query-audit.py](../../tools/training/integration-query-audit.py)
- [graph-sync-audit.py](../../tools/training/graph-sync-audit.py)
- [graph-sync.yaml](../../backend/deploy/training/graph-sync.yaml)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

### 业务细节

业务主程序仍负责生产计划、派工、报工、质检和入库的最终确认。独立服务只提供库存参考和工单追溯，数据库账号只有查询权限。

库存使用 Java RMI：`InventoryQueryRemote.query(InventoryQueryRequest)`。工单追溯使用 SOAP 1.1：`GetWorkOrderTrace`，WSDL 位于服务的 `/soap?wsdl`。两者共用 `backend/services/integration-contracts`，身份由 MES 的有效登录会话生成，并用服务密钥签名，绑定查询类型、参数、时间和请求编号。不能通过前端传角色来扩大权限。

计划向导展示库存参考；工单详情在启用 `VITE_TRAINING_INTEGRATION=true` 的实训页面提供追溯按钮。操作员只能追溯已分配给自己的工单。库存参考仅向管理员、计划员、主管、仓储开放。

RMI 连接上限 1 秒，读取上限 1.5 秒；SOAP 连接上限 1 秒、整体请求 1.8 秒。服务中断返回可重试的不可用提示。计划向导保留本地主库核验，最终确认始终重新检查主库。

目前实测地址：MES `28088`，独立 SOAP `28095`，RMI 注册/业务端口 `2199/2200`。全部使用独立实训库 `mes_training`，原开发库及原助手服务不切换。后续容器部署通过内部服务名连接。

可复核脚本：`tools/training/integration-query-audit.py` 和 `integration-outage-audit.py`。证据保存在外部实训目录 `checks/task5-*`，不包含登录令牌和服务密钥。

## dashboard

**实时大屏与地图**

**怎么证明大屏的数字确实从后端更新，而非前端动画？**

主管打开智能制造运营大屏，在浏览器网络面板同时看 WS 消息与 command-center 请求。用隔离演示库中的业务变化说明同一指标更新前后的值。

> 业务提交 → RabbitMQ 广播到 MES 节点 → WebSocket 向有权用户发变更提示 → 页面重新查询后端 → Vue 和 ECharts 重绘。

**代码入口**　[大屏图表](../../frontend/src/modules/dashboard) · [实时服务](../../backend/src/main/java/com/upc/computer/modules/realtime) · [推送测试](../../backend/src/test/java/com/upc/computer/modules/realtime) · [CommandCenterController.java](../../backend/src/main/java/com/upc/computer/modules/dashboard/CommandCenterController.java) · [CommandChart.vue](../../frontend/src/modules/dashboard/components/CommandChart.vue)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [RealtimeHub.java · 42](../../backend/src/main/java/com/upc/computer/modules/realtime/RealtimeHub.java#L42) | visible 检查角色和账号，broadcast 仅发送提示信息 |
| [productionEvents.js · 11](../../frontend/src/modules/realtime/productionEvents.js#L11) | 连接 /api/training/events，认证、去重和重连 |
| [useProductionRealtime.js · 8](../../frontend/src/modules/realtime/useProductionRealtime.js#L8) | 收到推送后先通知大屏，其他页面仍按 250 毫秒防抖刷新共享数据 |
| [useCommandCenter.js · 9](../../frontend/src/modules/dashboard/useCommandCenter.js#L9) | 大屏从首条消息起合并 80 毫秒内的变化，回查 /mes/dashboard/command-center。请求期间有新消息会补查，47–50 行可见监听和 30 秒兜底轮询 |
| [CommandCenterService.java · 28](../../backend/src/main/java/com/upc/computer/modules/dashboard/CommandCenterService.java#L28) | snapshot 汇总订单、客户、交付和生产概况 |
| [CommandCenterMapper.java · 13](../../backend/src/main/java/com/upc/computer/mapper/CommandCenterMapper.java#L13) | 额外组件 MyBatis 用 @Select 查询实际业务表 |
| [CommandCenterView.vue · 1](../../frontend/src/modules/dashboard/CommandCenterView.vue#L1) | Vue 大屏布局 |
| [ChinaBusinessMap.vue · 14](../../frontend/src/modules/dashboard/components/ChinaBusinessMap.vue#L14) | ECharts 注册中国地图，按地区显示客户、订单和订购量 |

### 两人互问

**断网恢复会丢掉变化吗？**

连接恢复收到 ready 后重新读取快照，页面可见时也每 30 秒补查。请求进行中再收到事件会安排补读。失败时可保留上次成功数据，并提示同步中断。

**地图上的线条能说明车辆当前在哪里吗？**

地图展示客户和订单的地域分布，不能据此声称有车辆 GPS。证明实时性要看业务变更、WS 提示、HTTP 返回值和页面数字能否对应。

### 测试与记录

- [command-center-realtime-audit.py](../../tools/training/command-center-realtime-audit.py)
- [CommandCenterReadOnlyRuntimeTest.java](../../backend/src/test/java/com/upc/computer/modules/dashboard/CommandCenterReadOnlyRuntimeTest.java)
- [PlanningChangeScopeTest.java](../../backend/src/test/java/com/upc/computer/modules/realtime/PlanningChangeScopeTest.java)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。

## observability

**日志监控与性能优化**

**用户说质检页面慢，怎么定位、优化并证明结果没变？**

管理员在运行监控页看请求、数据库和消息状态。拿响应头 X-Trace-Id 找到一次请求，按节点定位日志，再展示质检列表优化前后的同环境对照。

> Log4j2 记录请求 → 监控服务保存指标和告警 → 发现列表反复查库 → 批量查数量并复用同次请求数据 → JMeter 对照复测。

**代码入口**　[指标与日志](../../backend/src/main/java/com/upc/computer/modules/observability) · [监控服务](../../backend/services/operations-monitor) · [监控页面](../../frontend/src/modules/observability) · [监控测试](../../backend/src/test/java/com/upc/computer/modules/observability) · [TraceConfiguration.java](../../backend/src/main/java/com/upc/computer/modules/observability/TraceConfiguration.java) · [core-read-baseline.jmx](../../tools/performance/jmeter/core-read-baseline.jmx)

### 按讲解顺序打开源码

数字是行号。源码较长时，用右栏的方法名、字段或配置项搜索。

| 文件与行号 | 讲解重点 |
| --- | --- |
| [log4j2-spring.xml · 1](../../backend/src/main/resources/log4j2-spring.xml#L1) | 日志输出和滚动归档配置 |
| [RequestTraceFilter.java · 23](../../backend/src/main/java/com/upc/computer/modules/observability/RequestTraceFilter.java#L23) | 入口设置 traceId 和实例标记 |
| [TrainingOperations.java · 28](../../backend/src/main/java/com/upc/computer/modules/observability/TrainingOperations.java#L28) | 管理员运行指标接口 |
| [history.py · 103](../../backend/services/operations-monitor/history.py#L103) | evaluate 根据连续采样打开和关闭告警 |
| [OperationsView.vue · 1](../../frontend/src/modules/observability/OperationsView.vue#L1) | 运行监控、历史趋势与日志入口 |
| [QualityServiceImpl.java · 95](../../backend/src/main/java/com/upc/computer/service/impl/QualityServiceImpl.java#L95) | 把列表里的多个检验单号一次传给批量查询 |
| [MesWorkflowService.java · 403](../../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java#L403) | inspectionSubmitQuantities 批量取得送检数 |
| [core-read-baseline.jmx · 1](../../tools/performance/jmeter/core-read-baseline.jmx#L1) | 只读基线的 JMeter 测试计划 |

### 两人互问

**p95 从 447 ms 降到 40 ms 怎么解释？**

11 月 30 日同一台本机虚拟机、单节点、10 并发的质检列表样本中，约 95% 请求在该耗时内完成。优化前后核对了 21 行 JSON。每轮仅 10 秒，不能据此推算公网容量。

**怎么区分请求、消息和服务节点？**

traceId 串联请求及相关日志，eventId 标识一次业务事件，X-MES-Instance 表示处理请求的节点。历史监控默认连续两次异常才开告警，连续两次健康后解除。

### 测试与记录

- [operations-monitor-audit.py](../../tools/training/operations-monitor-audit.py)
- [cluster-performance.py](../../tools/training/cluster-performance.py)
- [acceptance.md](../../docs/training/acceptance.md)
- [2026-12-07-training-update.md](../../docs/training/2026-12-07-training-update.md)

脚本仅供查看验收方法。涉及业务写入、故障或部署的演练只在隔离副本进行。
