# 实训部署与文件位置

主业务继续在 `backend/src`，页面继续在 `frontend/src`，SQL 继续在 `sql`。本目录只保存部署配置；新增独立服务在 `backend/services`，验收脚本在 `tools/training`。

本轮实际部署目标是本机 Docker Desktop 的 Linux 虚拟机，项目名 `mes-training-20261130`。访问 `http://127.0.0.1:28090`，使用实训副本中的账号。原 8088、5173 和原多 Agent 服务不切换。公网云主机尚未部署。

| 位置/组件 | 用途 |
|---|---|
| MES A/B，28088/28089 | Spring Boot 内置 Tomcat，两份相同业务程序 |
| Nginx，28090 | 页面与统一入口，提供三种负载均衡配置 |
| MySQL，23306/23307 | 独立主从副本；确认、库存、授权使用主库 |
| Redis，26380 | 两节点共享登录；业务待办另有带版本的数据库持久化 |
| RabbitMQ，25672/25673 | 已提交业务的异步通知与角色页面更新 |
| Memcached，21211 | BOM/工艺/静态库位参考缓存，失联回数据库 |
| notification-service，28094 | 独立消息消费者与收件箱存储 |
| integration-service，28095 | SOAP 追溯与内部 RMI 库存参考 |
| assistant-runtime/gateway，28082/28083 | 独立实训助手、只读实训数据和新 Dify 应用 |
| Neo4j，27474/27687（graph profile） | 独立、默认只读的核心业务关系快照 |

私有配置、初始化副本和验收证据在项目外。当前位置由忽略文件 `tmp/all-training-stage.txt` 指向。不要把 `stack.env`、助手 env、`stack-private.json`、SQL 备份加入 Git 或 Docker 构建上下文。

已有环境的重新构建与启动，在项目根目录执行：

```powershell
$trainingStage = (Get-Content tmp/all-training-stage.txt).Trim()
./tools/training/Build-TrainingStack.ps1 -Stage $trainingStage
./tools/training/Start-TrainingStack.ps1 -Stage $trainingStage
# 本轮已配置图谱，使用：
./tools/training/Start-TrainingStack.ps1 -Stage $trainingStage -WithGraph
```

构建脚本先安装共享契约、验证独立服务和主工程、验证前端，再从独立输出目录生成镜像。原 `backend/target` 与原助手工作目录不会被构建覆盖。真实组件的验收脚本还需独立执行，结果见 `docs/training/acceptance.md`。

脚本强制重新创建 JAR，防止依赖改变但源码未变时沿用旧的重打包文件；镜像构建前检查三个运行包内的共享契约类逐字节一致。这个检查曾在真实环境发现旧 ASCII 身份校验残留，不能用“单元测试已通过”代替运行包核对。

首次建立环境时，按顺序使用 `prepare-stack.py` 创建私有配置和原数据的只读备份；启动独立 MySQL/MQ/Redis/缓存；运行 `migrate-stack.py` 的增量建表；用 `replicate-stack.py` 初始化空从库；创建独立助手应用并配置模型；最后构建并启动应用。原数据库不执行这些迁移。已有同名项目时初始化工具拒绝重新生成另一套口令，应继续使用已记录的外部目录。MySQL 初始化目录只供空数据卷的第一次启动使用。

助手初始化使用 `clone-assistant-apps.py` 与 `configure-assistant-model.py`。前者复制明确列出的应用，核对原记录未变，后者从已配置环境取得模型连接并写入外部私有文件。可选知识/人脸组当前关闭；任何实训助手绑定都不回退到原业务数据库。

回退到单节点时，仅停止本项目的 `mes-b`，Nginx 会继续使用 A。停止整套实训环境可运行同一 Compose 配置的 `stop`；保留数据卷和外部目录。恢复后运行启动脚本。主库始终是业务事实来源；从库、缓存和图谱均可从事实重建。

切换 Nginx 算法时，把 `nginx/round-robin.conf`、`least-connections.conf` 或 `ip-hash.conf` 写入外部 `nginx-active.conf`，先在容器内 `nginx -t`，再 `nginx -s reload`。默认恢复为轮询。来源 IP 验收使用实际不同 /24 网络，不能用伪造请求头代替。

## 新环境初始化顺序

以下仅用于**不存在同名项目/卷的新环境**。当前环境已经初始化，不能重复导入初始化 SQL。`prepare-stack.py` 会拒绝覆盖已有配置或同名卷；从库初始化会拒绝覆盖已有业务数据。

```powershell
$trainingStage = 'D:\soft\idea\computer-training-backup\新的外部目录'
python tools/training/prepare-stack.py --stage $trainingStage
docker compose --env-file "$trainingStage/stack.env" -f backend/deploy/training/compose.yaml up -d --wait mysql-primary mysql-replica rabbitmq memcached redis
python tools/training/migrate-stack.py --stage $trainingStage
python tools/training/replicate-stack.py --stage $trainingStage
python tools/training/clone-assistant-apps.py --stage $trainingStage
python tools/training/configure-assistant-model.py --stage $trainingStage
./tools/training/Build-TrainingStack.ps1 -Stage $trainingStage
./tools/training/Start-TrainingStack.ps1 -Stage $trainingStage
```

助手复制需要已有本机 Dify 服务和明确的角色绑定，模型工具需要环境中已配置的模型连接。不会在没有模型凭据时生成一个伪装成功的助手。新环境先关闭可选图谱，完成真实业务样本后再明确配置订单主键。初始化备份含完整源表定义，**只允许用于空实训卷，不能向已有数据库执行**。

## 图谱更新和重建

复用 `GraphExportService`、`backend/assistant/rag` 的 `BusinessGraphStore`/验证器/不可变代次和现有 `Neo4jGraphCanvas`。主管工单页“关系追溯”是入口。只有配置中的样本订单可查；导出仅管理员，浏览仅管理员/主管/计划员。

本轮样本订单主键为 185，初始派工快照与完成入库后的快照各保留一个代次。新样本需先运行 `prepare-graph.py --stage $trainingStage --order-id <明确订单主键>`，更新构建和实训节点配置；不能默认导出全部客户订单。

下面是**维护发布/重建**，会短暂重建本项目的 Neo4j 容器以切换只读状态，保留其数据卷。期间图谱接口显示维护提示，生产业务继续使用 SQL。

```powershell
$trainingStage = (Get-Content tmp/all-training-stage.txt).Trim()
$sampleOrder = 185
docker compose --env-file "$trainingStage/stack.env" -f backend/deploy/training/compose.yaml -f backend/deploy/training/graph-maintenance.yaml --profile graph up -d --no-deps --wait neo4j
# 使用现有 RAG 虚拟环境，发布仍走原来的图谱校验与代次机制。
./backend/assistant/rag/.venv/Scripts/python.exe tools/training/publish-business-graph.py --stage $trainingStage --accounts tools/performance/jmeter/accounts.local.csv --order-id $sampleOrder --label rebuild
docker compose --env-file "$trainingStage/stack.env" -f backend/deploy/training/compose.yaml --profile graph up -d --no-deps --wait neo4j
```

使用 `-WithGraph` 的维护模式时，发布完成或失败都应执行最后一条恢复只读的命令。每次读图用当前 SQL 比对代次指纹、节点和关系的来源编号及属性。业务数据已变化时返回业务码 409，维护或停机时返回 503。旧代次保留供追查。

### 业务提交后自动更新

在独立实训库已有 `001_event_outbox.sql`、`quality_inspection_round` 和 `quality_exception_trace.sql` 所建表的前提下，使用本版本后端构件。前端构建时设置 `VITE_TRAINING_GRAPH=true` 和 `VITE_TRAINING_GRAPH_AUTO_SYNC=true`。在项目根目录用 PowerShell 为本机选定的样本启用同步。以下 172、173 是本轮副本中正常批、返修批的订单主键。

```powershell
py -3 tools/training/prepare-graph.py --stage $trainingStage --order-id 172 --order-id 173
.\tools\training\Start-TrainingStack.ps1 -Stage $trainingStage -WithGraphSync
```

同步器从既有 RabbitMQ 业务交换机的独立持久队列 `mes.training.graph.orders` 消费已提交事件。后端在主库按计划、派工、报工或检验单的来源定位授权订单。每次只重新核对受影响订单，沿用订单级快照，使同订单的工单关系保持一致。实训实例允许同步器写图，MES 的追溯接口只提供固定查询。同步器的导出密钥、消息凭据及图谱凭据都保存在服务端。

发布复用原来的 MySQL 导出、校验器、不可变图谱代次和来源核对。新版本及当前版本指针在同一个 Neo4j 事务里生效；相同业务指纹复用当前版本。并发写入时比对先前读取的版本指针，发生竞争会重新取主库事实。返修派工、复测检验和前后轮次的关联取自 `quality_repair_link`。

图谱停机时，已提交的业务继续使用 MySQL。同步异常进入 5 秒延时重投队列；无法解析的信封进入 `.invalid` 队列。启动时及每隔 60 秒对授权订单的业务指纹对账，补齐没有对应消息的变更，可通过 `GRAPH_RECONCILE_SECONDS` 调整间隔。主管、计划员、管理员从“生产工单 → 关系追溯”查看来源和最新发布时间。打开窗口后每 5 秒核对一次；数据过期或服务离线时显示相应状态。

查看同步日志和退回维护模式可使用下列命令。先停止本项目的同步器，再按原方式启动图谱和 MES 节点。两种模式的导出范围不同，切回后应按上节命令为原样本重新发布一次维护快照。保留原数据卷、既有版本和队列。

```powershell
$graphCompose = @('compose','--env-file',"$trainingStage/stack.env",'-f','backend/deploy/training/compose.yaml','-f','backend/deploy/training/graph-sync.yaml','--profile','graph','--profile','apps')
docker @graphCompose logs --tail 50 graph-sync
docker @graphCompose stop graph-sync
.\tools\training\Start-TrainingStack.ps1 -Stage $trainingStage -WithGraph
```

schema-v1 导出/发布/读取的节点和关系各限 5,000，超过范围明确拒绝，不能发布一个读取时会被静默截断的样本。每个 SQL 投影还有限行与查询超时，接近上限时按不完整来源处理。图谱读取正文有大小与时间限制。

`business-graph-audit.py` 是有业务写入和停机演练的完整验收，使用专门两段式夹具；日常重建只运行上面的维护发布命令，不要重复运行整条验收来刷新图谱。

## 管理员持续监控

管理员在“系统管理工作台 → 运行监控”查看实时状态、历史曲线、活动与已恢复告警，以及对应日志。网页构建时启用 `VITE_TRAINING_OPERATIONS=true`。原有管理员接口 `GET /training/operations` 和后台采样使用同一个指标采集器。采样进程使用独立的只读采样凭据，网页使用原 MES 管理员会话。

在已准备好实训节点构件的 Windows PowerShell 中，可连同业务图谱启用监控。

```powershell
.\tools\training\Start-TrainingStack.ps1 -Stage $trainingStage -WithGraphSync -WithMonitoring
```

启动脚本在实训目录生成 `operations-private.env`。容器中的采样服务将 SQLite 历史写入 `operations-history` 卷，读取各节点日志卷和图谱消费者的结构化日志。监控采样不向 MES 主从库写记录。原生 Windows 部署也可运行 `py -3 backend/services/operations-monitor/main.py --config <本机私有配置文件>`，本轮独立副本的启动脚本和路径见验收记录。

- 默认每 10 秒采样。连续两次异常打开告警，连续两次健康自动解除。可调整 `OPS_INTERVAL_SECONDS`、`OPS_OPEN_AFTER` 和 `OPS_CLOSE_AFTER`；原生配置对应 `interval`、`openAfter` 和 `closeAfter`。没有可靠读数时保留已有告警。每个集群运行一个采样服务，跨 MES 节点以同一故障种类合并，状态变化追加到同一条时间线。
- MySQL 状态直接复用业务路由的 GTID 检查。落后或不可连接分别显示；已有流水查询的实际 MySQL 实例、是否显式要求主库及请求编号写入日志。点击时间线里的业务日志可核对哪一次请求回了主库。
- 图谱状态综合固定只读 Neo4j 查询、已授权订单的主库来源指纹及 RabbitMQ 的待消费、延迟重试、异常队列。队列读数是等待投递数，正在消费的消息单独由 RabbitMQ 核对。恢复需图谱可读、授权订单指纹追平且这三条队列都为空。持续积压、连接恢复但来源仍落后均继续使用原告警。
- 历史和索引日志保留 7 天，已恢复告警及其时间线保留 30 天，活动告警保留到恢复。较长时段的趋势图按时间桶显示峰值或最差状态。管理员接口为 `/training/operations/history`、`/alerts`、`/alerts/{id}` 和 `/logs`（后面三项同样以 `/training/operations` 开头）。日志支持按节点、`traceId` 或 `eventId` 精确筛选，按事件查询也会返回同一请求的 MES 日志。索引记录请求路径、耗时、业务码、读库号及图谱投递结果，丢弃请求正文、查询串和认证头。

处置时先查看告警首次发生时间、最近一次变化及相关日志。复制落后时核对 `SHOW REPLICA STATUS` 中的两个线程和实际 GTID；从库不可达时核对副本进程与端口。图谱不可读时核对本实训 Neo4j，待处理消息持续增长时核对 `graph-sync` 消费者、重试日志及源订单指纹。恢复后从时间线查看自动解除记录。要停用监控，可停止本项目的 `operations-monitor` 并用原选项启动 MES，保留历史卷。
