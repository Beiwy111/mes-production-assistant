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

### 只升级已有环境的业务节点

在项目根目录执行。先备份并验证实训库，确认库存和流水已经导入。库存联查首次迁移会按现有库存建立期初基线，重复执行会保留原基线。升级期间暂停库存写入。

```powershell
$trainingStage = (Get-Content tmp/all-training-stage.txt).Trim()
./tools/training/Build-TrainingStack.ps1 -Stage $trainingStage -Release 20261219-wh1
python tools/training/migrate-stack.py --stage $trainingStage --business-only
```

构建和迁移均成功后，在该目录的私有 `stack.env` 中设置 `TRAINING_CORE_RELEASE=20261219-wh1`，版本号与构建参数一致。依次运行以下两条命令，确认 A 节点健康、库存异常联查可以打开后再更新 B。两个助手容器沿用原镜像，业务节点启动时跳过示例商品初始化。

```powershell
$dc = @('compose','--env-file',"$trainingStage/stack.env",'-p','mes-training-20261130','-f','backend/deploy/training/compose.yaml','--profile','apps')
docker @dc up -d --no-deps --no-build --pull never --wait --wait-timeout 220 mes-a
docker @dc up -d --no-deps --no-build --pull never --wait --wait-timeout 220 mes-b
```

### 启动完整环境

在项目根目录执行，若已设置 `TRAINING_CORE_RELEASE`，构建时保持相同的 `-Release` 参数。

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

<a id="cloud"></a>
## 本机答辩联调

使用已经配置好主从、消息队列、图谱授权订单、前端和登录账号的独立实训环境。已有部署可以在项目根目录直接检查。需要 Docker Desktop、Python 的 requests 和本机的 `tools/performance/jmeter/accounts.local.csv`，凭据保存在项目外或本机忽略文件中。

```powershell
python tools/training/start-defense.py --check
```

本机已启用答辩配置时，以下命令恢复服务并复用实训目录里的版本和密钥。没有路径记录时，手动把 `$trainingStage` 设为已有实训目录。

```powershell
$trainingStage = (Get-Content tmp/all-training-stage.txt -First 1).Trim()
.\tools\training\Start-TrainingStack.ps1 -Stage $trainingStage -Defense
```

首次给已有实训环境安装此版本时，先按上文备份 MySQL 和专用图谱卷，确认授权订单、原文件卷和独立 Neo4j 已经准备好。使用新的镜像标签，保留助手使用的 20261130 镜像。

```powershell
$release = Get-Date -Format 'yyyyMMdd-HHmmss'
.\tools\training\Build-TrainingStack.ps1 -Stage $trainingStage -Defense -Release $release
.\tools\training\Start-TrainingStack.ps1 -Stage $trainingStage -Defense -Release $release
```

首次启动在外部实训目录生成 `defense-private.env`。保留该文件后，常规启动也复用答辩配置。启动程序叠加 `graph-sync.yaml`、`operations-monitor.yaml` 和 `defense.yaml`，只更新专用图数据库、两个 MES 节点及相关服务。助手仍独立运行。文件服务接管原 uploads 和 shared-images 卷。库存服务使用只读账号。两个内部服务只在 Docker 网络上监听，无需在浏览器打开 8096 或 8097。

看到 `MES training ready` 后打开 [实训入口](http://127.0.0.1:28090)。检查脚本会登录管理员，预读两台节点和代理入口的授权图谱，核实 SQL 来源、自动模式、双节点采样时效及告警列表。等待期间若同步异常，先查看 `docker logs --tail 10 mes-training-20261130-graph-sync-1`。无需重新初始化数据库。

| 登录角色 | 演示操作 | 现场核对 |
| --- | --- | --- |
| 生产主管 | 生产工单 → 关系追溯 → 重新核对 | SQL 来源已核对、业务提交后自动同步。相同来源复用原版本，窗口每 5 秒核对一次 |
| 管理员 | 系统管理工作台 → 运行监控 | 切换采样节点、历史时段和告警状态。正常时活动告警可以为空 |
| 管理员 | 系统管理 → 分布式运行监控 → 读写分离 | 输入数量后新增，调整数量后修改，再查询、删除并查询一次。点「回放过程」可重复展示上一次写操作 |
| 仓储人员 | 库存异常联查 → 翻页 → 核对 | 可查库存和流水明细，演示无需提交盘点 |
| 技术演示 | 查看检查脚本的 file-service 和 inventory-query 状态 | 配合 `DistributedServicesTest` 演示跨客户端存取，避免向业务卷写演示文件 |

### 主从同步演示

新建实训环境时 `prepare-stack.py` 会按顺序加载 `sql/training/007_replication_demo.sql` 和 `008_replication_crud.sql`。升级已有环境时先备份并确认复制正常。只在实训主库运行未执行过的脚本。已有演示表且还没有 quantity、edit_key 两列时，仅运行 008 一次。MySQL 自动复制表结构到从库。无需重新初始化数据库。

管理员在「主从同步演示」中将数量设为 18 并点「新增」，改成 42 后点「修改」，点「查询」从只读副本读取 42。确认删除后，再点查询应返回 0 行。所有操作仅涉及 `mes_training.mes_replication_demo`。页面只在内存中保留最近一次新增的编辑凭证，切换页面或刷新后旧记录仅供查看。修改和删除同时检查凭证和原数量。历史行的数量为空时显示横线。

执行结果显示后端实际使用的预编译 SQL、按顺序绑定的参数（隐藏编辑凭证）、同一连接上读取的库号、执行开始时间和 JDBC 耗时。写操作后分别读取两库核对完整记录。删除还要求主从事务已追平。往返耗时包含网络、写入与核对等待，不能当作纯复制延迟。表格时间来自主库写入的同一字段。回放仅高亮展示已核对的变化，不代表直接读取 Binlog。重新核对与回放都不写入。下方「重新检测」单独验证原有三类业务的读库路由。

## 云部署准备与回退

[cloud.yaml](cloud.yaml) 叠加在基础 Compose 上。两个 MES 节点只挂日志卷，客户附件和会话图片通过内网 HTTP 交给 file-service。未加载此配置时，原应用沿用本地存储和本地查询，既有服务无需切换。云配置只发布 443，内部还需使用可信私网，跨主机时应通过加密隧道或带 TLS 的内部网关连接。

| 进程 | 边界 | 异常处理 |
| --- | --- | --- |
| inventory-query，8096 | 使用主库只读账号，处理对账选项、列表和明细。盘点写入仍由 MES 校验版本并提交 | 服务不可达时回到本地查询，15 秒后再探测 |
| file-service，8097 | 独占 uploads 和 shared-images 两个卷。客户附件以随机文件名保存，临时图片按账号及会话校验，过期后不可读 | 停机时拒绝上传，避免在两个节点产生不同副本。恢复时重新挂载原卷 |
| edge，443 | TLS 终止后转交 Nginx 负载均衡，保留 WebSocket 和流式响应 | 错误域名返回 421，实训验收路径返回 404 |

这两个新增进程与 MES 共用核心镜像，通过不同的 Java 入口启动。可以单独重启，升级时仍要关注共享的数据结构。当前文件服务是单写节点，需要备份和恢复演练。

### 制作版本

1. 在构建机使用独立构建目录，执行 `./tools/training/Build-TrainingStack.ps1 -Stage $trainingStage -Release <版本号>`。版本号建议使用 Git 提交短哈希，保留上一版本。向目标主机交付相同标签的 mes-training-core、mes-training-notification、mes-training-integration 三个镜像和匹配的 frontend 目录。禁止打包工作区、私有配置、初始化 SQL 或运行日志。
2. 云主机准备独立目录，例如 `/srv/mes/release`。放入 frontend、从 nginx/round-robin.conf 复制的 nginx-active.conf、tls/fullchain.pem、tls/privkey.pem、data/init 目录和 cloud.env。限制私钥与环境文件权限为 600。证书须包含精确域名，使用完整证书链。公网 DNS、可信证书链和续期需在目标环境验证。
3. 使用本目录 .env.example 对照变量名称。cloud.env 使用无引号的单行赋值，每个变量只出现一次。指定 TRAINING_PROJECT=mes-cloud-prod、TRAINING_CONFIG_DIR=/srv/mes/release、TRAINING_DATA_DIR=/srv/mes/release/data、MES_RELEASE、MES_DOMAIN、RABBITMQ_USER 和 TRAINING_ACCEPTANCE_ENABLED=false。MYSQL_PRIMARY_ROOT_PASSWORD、MYSQL_REPLICA_ROOT_PASSWORD、MYSQL_APP_PASSWORD、MYSQL_READ_PASSWORD、NOTIFICATION_DB_PASSWORD、MES_SERVICE_SECRET、MES_JWT_SECRET、RABBITMQ_PASSWORD、INVENTORY_TOKEN、MES_FILES_TOKEN 各用独立的 32 字节随机数，编码为 64 位十六进制。新环境可逐个用 `python -c "import secrets; print(secrets.token_hex(32))"` 生成。已有环境必须匹配已配置的凭证。
4. 先在隔离库恢复获准的数据副本，核对 mes_training、mes_notifications、只读及写入账号、sql/training 增量表、仓储对账视图和主从复制。新卷的初始化材料只放在私有 data/init，已有卷不得重新导入。核查老版本附件真实路径，尤其是此前未使用 root-path 的容器，先备份再把 customer 目录复制到 uploads 卷，验证文件数和校验和后切换。助手使用独立的 assistant-runtime.env 和 assistant-gateway.env，部署前核对模型、Dify、业务库绑定和访问地址。不要套用本机助手的凭证。

### 预检与启用

目标主机需要支持 !override 和 !reset 的 Docker Compose、Python 3.10+、cryptography 42+ 以及已加载的固定版本 Nginx 镜像。以下命令在仓库根目录运行。预检只验证发布配置、证书与私钥匹配、镜像存在和 Nginx 语法，不连接业务库、不执行迁移。未准备助手配置时先去掉 assistant profile，仅验证业务页面。

```bash
stage=/srv/mes/release
python tools/training/cloud-preflight.py --stage "$stage" --require-images || exit 1
dc() {
  docker compose --env-file "$stage/cloud.env" -f backend/deploy/training/compose.yaml \
    -f backend/deploy/training/cloud.yaml --profile apps --profile assistant "$@"
}
# 在已完成数据库恢复、主从检查和助手配置后执行
dc up -d --pull never --wait --wait-timeout 300
dc ps
```

仅允许外部访问 HTTPS。验证首页、/api/training/health、两节点登录和对账、跨节点上传读取、实时大屏及助手只读问答。切换前暂停写入，对数据库做一致性备份，保留两个文件卷、助手卷、配置与旧版前端的加密快照。先在隔离项目还原核对工单、库存、历史附件和会话，再安排切换。

回退时保留项目名、卷和凭证。若数据结构兼容，恢复旧版 MES_RELEASE 和匹配的 frontend，重新预检后运行同一启动命令。若结构不兼容，保留新数据，在其他项目恢复快照并核对期间新增记录，经确认再切换入口。停机使用 `dc stop`，不要删除卷。此流程仍需在目标云平台演练。

### 2026-12-18 本地验收范围

- 用独立 MySQL 副本和两个 MES 进程复测。正常批 12 件、返修批 10 件均已入库并拒绝重复确认。大屏 18 个检查点与副本一致，收到 48 条业务事件。
- 对账选项、列表和明细与只读服务直查结果一致。停止该进程后仍可查询，28 条对账记录与停机前一致。内部未认证请求被拒绝，服务没有盘点写入路由。
- 客户附件在节点 A 上传，节点 B 读取字节一致。会话图片能跨节点追问，切换会话后无法读取。文件进程停止时上传返回业务码 503，重启后旧文件可读。
- 使用单独的 Compose 项目、临时域名和证书，HTTPS 只映射到本机回环地址。验证前端、登录、两个上游节点、对账、文件读写、WebSocket 升级、错误域名和验收接口拦截。
- 多 Agent 使用原有独立助手环境验证普通问答、库存查询和待确认提醒，未点击执行。云部署演练未接管原助手、未在公网放行，也未模拟多台物理服务器或云端容灾。

<a id="replication-demo"></a>
## 读写分离演示

实训环境需要 `mes.training.datasource.enabled=true`、`mes.training.metrics.enabled=true` 和已配置的 MySQL 主从复制。Build-TrainingStack.ps1 已启用前端读写分离入口。管理员从工作台点击“读写分离”，或登录后访问 `/system/replication`。此页单独使用实时指标与历史查询，无需启动监控历史服务。

已有本机实训服务运行在 28090 时，可在独立 PowerShell 窗口运行以下命令预览新页面。保留原有后端和助手，只将预览页面的请求转给实训 Nginx。先在 frontend 安装项目依赖，下面的命令从项目根目录开始。

```powershell
Set-Location frontend
$env:MES_SKIP_LOCAL_SERVICES='1'
$env:VITE_TRAINING_REPLICATION='true'
$env:VITE_API_PROXY_TARGET='http://127.0.0.1:28090/api'
$env:VITE_ASSISTANT_PROXY_TARGET='http://127.0.0.1:28090/api'
npm.cmd run dev -- --host 127.0.0.1 --port 28190 --strictPort
```

打开 [本机预览](http://127.0.0.1:28190/system/replication)。已部署新前端的实训环境可直接使用 [实训入口](http://127.0.0.1:28090/system/replication)。同一历史接口分别自动选库、指定主库读取，生产、质检和库存共六次 GET。页面只展示请求编号前缀、实例、路由、实际库号和本次返回条数。普通查询落在主库时检查最近的写操作与 GTID 状态。指定主库查询不会执行写入。

另开终端，从仓库根目录运行 `python tools/training/show-training.py`。脚本使用 requests，通过 28090 登录实训管理员并进行查询。默认读取本机忽略文件 tools/performance/jmeter/accounts.local.csv 中的 admin 行。没有该文件可在终端交互输入密码。登录会创建常规会话，请勿投屏口令或复制私有配置。需要核对 MySQL 实际线程时，安装 PyMySQL 并传入 `--stage` 指向自己的实训私有目录。详细命令见 [讲稿第七节](../../docs/mes-defense.txt)。队友未配置实训环境时可先查看下面的实测截图。

![本地实训数据库分流实测](../../docs/replication-demo.png)
