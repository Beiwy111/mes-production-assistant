# 五项问题修复与验收记录

日期：2026-12-18。修复基线：`d2985043ab90b7aa19afe5f31470368b1e58b41a`。

## 修复内容

| 问题 | 本次修复 | 主要验证 |
|---|---|---|
| 紧急插单后普通入口重复分配订单需求 | 新增共享订单行数量校验，覆盖插单、普通/批量/组合排产、旧工作流创建和改量，以及助手调用的共享计划明细服务。已完成计划继续计入，取消状态按既有规则释放；来源缺失或冲突要求核对 | 实际保存入口的 H2 回归、助手 CRUD 回归、取消/恢复/变更来源、并发事务；另用独立 MySQL 验证旧快照和竞争写入 |
| 报工成功丢响应后刷新生成新请求 | 待确认内容与请求编号保持原样；不因剩余量变小自动改写。支持全量完成后的原回执重试。用户明确修正内容时仍沿用同一编号，并可恢复原始内容 | 真实 ElementPlus 组件覆盖 6/10、9/10、10/10；错误响应、空响应、账号切换、修正及恢复原内容均有回归 |
| 改派/重排漏发大屏刷新事件 | 补充管理员、主管、计划员的授权事件范围；原操作员只接收刷新提示，新操作员仍是原通知收件人 | 模拟真实 WebSocket 会话，覆盖新旧操作员及无关角色/账号的正反例 |
| 从库并发测试与新探针契约不一致 | 测试按 GTID_SUBSET 的 1=追平、0=落后模拟，保留每请求独立结果检查，增加探针错误/源未知测试 | 8 线程、120 万次并发比较，以及健康、落后、不可达、未知状态回归；未反改正确生产语义 |
| 旧批量 100、抽检 5 的送检额度错误 | 配额使用相同检验 ID/编号的 typed 或可靠 OPENED 批量证据，不回退抽检数；冲突或缺失明确阻断。保留返修排除和关闭释放规则 | H2 实际再次送检调用验证不能再送检 95；包含旧表条件、失败/复检、冲突凭据及新批量回归 |

## 额外发现与修正

独立审查发现助手的通用计划明细 CRUD 仍能绕过页面排产校验。本次在 `ProductionServiceImpl` 的事务写入边界补齐同一规则，保留助手目录、普通对话、查询和方案确认契约。合法来源可唯一确定时，补齐计划明细的订单行关联；历史来源不明时要求核对，不改写旧记录。

独立 MySQL 测试发现 JOIN 加锁可能先锁明细、再锁订单，和另一个入口顺序相反。本次改为先核对身份、按数字订单主键统一锁父行，再锁明细并校验当前身份；版本确认和组合排产采用同一顺序。修复后的真实 MySQL 用例验证：竞争事务等待、旧可重复读快照不能重复分配、最终需求与分配均为 10，以及替换数量和取消后的当前读行为。

## 测试结果

- 后端完整质量测试：1050 项，1035 通过、15 条件跳过，0 失败/错误。相比基线增加 57 项回归。
- 其中助手后端：598 项，586 通过、12 条件跳过，0 失败/错误。
- 前端：470 个唯一用例已覆盖通过。隔离工作区运行 469 通过、1 个本机审计资料用例跳过；该未改动用例随后在保留原资料的目录单独通过，0 跳过。新增报工专项共 22 项通过。
- 前端开启集成、实时、POI、图谱、图谱自动同步、监控六个开关的生产构建通过。
- Python：既有图谱 30 项、监控 3 项、数据工具 3 项、环境防误用 5 项、构建契约 2 项通过。
- 独立审查最初的一项阻断发现已修复，范围复审批准；没有遗留阻断项。

条件跳过项依赖真实模型、Live 数据库/缓存或平台能力，不计为通过。默认原配置的启动测试没有运行，避免自动连接原环境。未开展 RabbitMQ/Neo4j 停机演练、完整真实多角色浏览器写入流程或真实模型对话，因此本记录不把这些列为本次已完成的在线验收。

## 现有数据与助手保护

- 没有执行原库 SQL 迁移，没有修改现有数据库、Redis 或助手绑定。
- 现有 6 个私有配置/构建文件检查前后哈希一致；原 `backend/target` 未作为构建输出使用。
- 后端构建、前端产物、测试数据库与复现材料全部位于项目外。
- 私有 MySQL 使用全新目录、端口 33319、独立 server_id 73319 和合成数据；测试后已正常关闭，端口关闭，数据目录留存。
- 没有重启现有服务，没有调用外部模型或执行真实助手业务确认。
- 本次只进行本地代码集成，不向 GitHub 共享分支推送。

## 文件定位

主要后端修复：

- `backend/src/main/java/com/upc/computer/modules/planning/OrderLineAllocationGuard.java`
- `MesPlannerSchedulingService`、`PlanRescheduleService`、`ProductionPortfolioPlanner`、`CoreReviewVersions`
- `MesWorkflowService`、`QualityTraceEvidence`、`impl/ProductionServiceImpl`
- `DispatchExceptionService`、`modules/realtime/RealtimeHub`

主要前端修复：

- `frontend/src/modules/production/components/OperatorProcessWorkbench.vue`
- `frontend/src/modules/production/utils/workReportRetry.js`

新增回归：订单行分配、旧工作流改量、助手计划明细、统一锁顺序、旧批量额度、事件权限、从库探针契约和实际报工组件。

完整外部证据目录：

`D:\soft\idea\computer-fixes-backup\five-fixes-20261218-161712`

主要日志：`focused-baseline-red.log`、`workflow-allocation-red.log`、`backend-final-tests.log`、`frontend-tests.log`、`frontend-local-graph-fixture.log`、`frontend-build.log`、`python-graph-pytest.log`、`mysql-allocation-red.log`、`mysql-allocation-green.log`、`mysql-shutdown.json`、`planning/assistant-boundary/green-final.log`、`report-retry/target-green.log`。

修复已通过本地 fast-forward 同步回当前项目，代码提交：`4b4430988c6977fc8db39999c89c69dc540703ba`。共享远程分支没有推送。
