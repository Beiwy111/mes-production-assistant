# MES 目录导航

按功能打开 [后端模块](../backend/src/main/java/com/upc/computer/modules/) 或 [前端模块](../frontend/src/modules/)。[课件对照与源码导航](../backend/docs/feature-guide.md) 可直达关键方法。演示大屏时按 [带数据启动说明](DEPLOY-WITH-DEMO-DATA.md) 使用独立演示库。

## 业务和部署

| 要找的内容 | 入口 |
| --- | --- |
| 五段核心业务 | [后端模块](../backend/src/main/java/com/upc/computer/modules/) · [前端模块](../frontend/src/modules/) · [跨角色业务](../backend/src/main/java/com/upc/computer/service/MesWorkflowService.java) · [业务验收](training/2026-12-07-training-update.md) |
| 五项修复与测试 | [排产、报工、事件、主从和质检修复](training/2026-12-18-five-fixes-completion.md) |
| 实训架构与性能 | [总验收](training/acceptance.md) · [运行配置](../backend/deploy/training/README.md) · [验收工具](../tools/training/README.md) |
| 实时大屏 | [指挥中心](manufacturing-command-center.md) · [前端图表](../frontend/src/modules/dashboard/) |
| 采购 | [业务流程](../backend/docs/purchase-module-iteration.md) · [单据解析](../backend/docs/purchase-ai-document-iteration.md) |
| 数据库与演示数据 | [SQL 索引](../sql/README.md) · [脱敏快照](../sql/demo/README.md) |
| 人脸和缺陷检测 | [人脸服务](../face/README.md) · [接入说明](../backend/docs/face-auth/README.md) · 本地 YOLO 入口 `Mobile-Phone-Defect/start-yolo.bat` |
| 代码生成、压测和维护 | [工具索引](../tools/README.md) |

## 多 Agent 助手

- 使用项目根目录的 [Start-Assistant.cmd](../Start-Assistant.cmd) 启动。部署以 [助手启动说明](../backend/assistant/deploy/README.md) 为准。
- [助手资料](agent/) 集中存放接口、工具和图谱说明。演示可直接看 [知识库与 PDF 入库](agent/KNOWLEDGE-GRAPH-DEMO.md)、[Neo4j 展示](agent/neo4j-workbench-demo.md) 和 [NVL 接入](agent/neo4j-nvl-integration.md)。
- [知识库原始资料](ai-planning-2026-11-07/) 是知识发布程序的输入。演示样例在 [examples](examples/)，助手运行数据位于本机 `backend/assistant/rag/data/`。
- `frontend/build/workflowCatalog.js` 包含源码。不要按构建产物删除。

## 历史归档

2026 年 12 月 18 日的本机归档在项目同级目录 `../computer-cleanup-backup/2026-12-18-docs-174614/`。查找文件时在 `archive-index.csv` 搜索旧路径，原文件保存在 `historical/` 下的对应位置。调整前的目录索引和第三方出处等文档保存在 `before/`。归档含历史截图和核验记录，仅留本机。

11 月 29 日的旧代码、历史材料和恢复快照仍在 `../computer-cleanup-backup/2026-11-29-151108/`。
