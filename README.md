# CiteVault · Java + Spring AI 个人知识库 RAG 系统

按《Java-Spring-AI个人知识库RAG系统开发方案（修正版）》实现的个人知识库问答系统：Java 21 + Spring Boot 3 + Spring AI 1.1.x + PostgreSQL/pgvector + Redis + Vue 3。核心链路是「上传与异步入库 → 结构感知父子切片 → 向量 + pg_trgm 混合召回 + RRF → 可选 Rerank → 父切片去重与 Token 预算 → 证据判断 → 防注入 Prompt → POST SSE 流式输出与引用溯源」。

## 已实现范围

| 方案阶段 | 实现情况 |
| :--- | :--- |
| 第 1 阶段：底座与连通性 | `docker-compose.yml`、`sql/init.sql`、Spring Boot 后端、Vue 3 前端；明确注册 vector / JSONB / PostgreSQL 数组 TypeHandler；真实数据库验证了数组 `ANY`、JSONB、向量读写和 Redis |
| 第 2 阶段：多轮流式对话 | 会话/消息接口、Redis 近期窗口（key 同时含 userId 与 sessionId，Redis 未命中回退数据库）、Spring MVC `SseEmitter` POST SSE、前端打字机渲染与停止按钮、归属权校验 |
| 第 3 阶段：异步入库与基础 RAG | Markdown/TXT 上传、流式 MD5 幂等分支（完成/进行中/失败显式重试）、状态条件抢占、启动与定时恢复、失败重试上限、Markdown 结构感知父子切片、批量向量化与有限指数退避、纯向量问答与引用 |
| 第 4 阶段：检索精度升级 | 标题路径 metadata、Hybrid 召回与 RRF、父切片去重、父切片上下文与 Prompt Token 预算、可配置 Rerank 适配器、可配置拒答策略、引用卡片与可展开定位信息 |
| 第 5 阶段：工程收尾与评测 | 前端中断 + 后端取消感知 + 半截内容 `cancelled` 落库、全局异常、上传安全校验、60 题小样本评测集与脚本、README 与启动说明 |
| 可后置扩展 | 扫描件 PDF OCR、旧版 `.doc`、Agentic RAG 未实现（README 末尾列明）；文本型 PDF、Word (`.docx`)、超长对话异步摘要与 S3/MinIO/OSS/R2 对象存储已接入 |

## 技术栈与版本核验

以下版本于 **2026-12-27** 通过 Maven Central 元数据查询确认存在，并实际完成构建、单元测试、集成测试与端到端验证：

| 模块 | 实际版本 |
| :--- | :--- |
| JDK | Temurin 21.0.5（启用虚拟线程 `spring.threads.virtual.enabled=true`） |
| Spring Boot | 3.5.16 |
| Spring AI | 1.1.8（使用 `ChatClient`、`OpenAiChatModel`、`OpenAiEmbeddingModel`；显式声明独立 Bean，不启用自动配置） |
| MyBatis-Plus | 3.5.19（`mybatis-plus-spring-boot3-starter`） |
| pgvector Java 客户端 | 0.1.6（SQL 侧向量 TypeHandler 使用 `Types.OTHER` 文本字面量，避免依赖驱动内部类） |
| JJWT | 0.12.6 |
| 本机验证数据库 | PostgreSQL 16.2 + pgvector **0.8.7**（由 v0.8.7 源码编译）+ pg_trgm 1.6 |
| 缓存 | Redis（本机 `D:\Redis\redis-server.exe`，密码 `aifrag`）；Compose 使用 `redis:7-alpine` |
| 本机验证模型 | Ollama `qwen3.5:9b`（chat）+ `bge-m3:latest`（embedding，实际输出 1024 维） |
| 前端 | Vue 3.5.48 + TypeScript + Pinia + Element Plus 2.14.10 + Vite 8.4.6 + @vitejs/plugin-vue 6.1.2（Node 24.15.0 / npm 11.12.1） |

> 当前 Spring Boot 4.x / Spring AI 2.x 已是 Maven Central 上的新版本，但本项目按方案锁定在 Spring Boot 3.5.x + Spring AI 1.1.x 兼容线；3.5.16 与 1.1.8 均已实际构建和运行验证。
>
> 本次开发机器没有可用的 Docker CLI/引擎，因此 `docker-compose.yml` 未在本机执行；`sql/init.sql` 与全部代码在本机原生 PostgreSQL 16.2 + pgvector 0.8.7 + pg_trgm 1.6、Redis、Ollama 上完成了实库验证。使用 Compose 时请先执行下文的 pgvector 版本核验。

## 目录结构

```text
.
├── backend/                          # Spring Boot 3 后端
│   ├── pom.xml
│   └── src/main/java/com/kb
│       ├── config/                   # KbProperties、显式 AI Bean、Web/CORS
│       ├── common/                   # ApiResponse、ApiException、全局异常、Micrometer 业务指标、Redis 分布式锁
│       ├── security/                 # JWT、RequestId/安全头/限流过滤器、归属权校验、AuthController
│       ├── document/                 # 上传校验、MD5 幂等、本地/S3 对象存储、切片、异步处理、恢复、KB/文档接口
│       ├── persistence/              # 实体、Mapper、TypeHandler
│       ├── rag/                      # 改写、关键词抽取、Embedding、混合检索、Rerank、证据判断、Prompt、RagService
│       └── chat/                     # 会话/消息、Redis 窗口、SSE 生命周期、取消、Eval 接口
│   ├── src/main/resources
│   │   ├── application.yml
│   │   ├── application-local.yml.example
│   │   └── mapper/                   # MyBatis XML（状态机与核心检索 SQL）
│   └── src/test/                     # 82 个单元测试 + 7 个真实服务集成测试
│   └── Dockerfile                    # 多阶段生产镜像（非 root JRE 21）
├── frontend/                         # Vue 3 + TypeScript + Pinia + Element Plus 工作台（19 个 Vitest 单测）
│   ├── Dockerfile                    # 多阶段生产镜像（Node 24 + Nginx 1.27）
│   └── nginx.conf                    # 静态缓存 + /api SSE 禁缓冲反代 + 安全响应头
├── sql/init.sql                      # 扩展、表、索引、约束
├── docker-compose.yml                # 默认启 PG+Redis；--profile app 启全栈；--profile s3 加启 MinIO 对象存储
├── eval/
│   ├── fixtures/                     # 9 篇评测小知识库
│   ├── dataset.jsonl                 # 60 题（52 可答，其中 11 题关键词型；8 无关）
│   ├── run.mjs                       # 评测脚本
│   └── reports/                      # 本次实际运行生成的 JSON/Markdown 报告
├── scripts/
│   ├── e2e-smoke.mjs                 # 真实端到端冒烟（含权限、SSE、多轮、取消）
│   ├── stress.mjs                    # 并发 SSE、取消、重复上传、队列打满与恢复
│   ├── restart-recovery.mjs          # 崩溃重启恢复验证（prepare / verify）
│   ├── backup.mjs / restore.mjs      # 备份/恢复核心（校验和、行数与指纹、文件 MD5 验证）
│   ├── backup.ps1 / backup.sh        # 备份包装（docker 默认 / local 模式）
│   ├── restore.ps1 / restore.sh      # 恢复包装（docker 默认 / local 模式）
│   ├── fake-embedding-server.mjs     # 确定性 Embedding 服务（CI/压力测试，可设延迟）
│   └── local_reranker.py             # 本机 ONNX Reranker 服务
├── stress/reports/                   # 压力、队列恢复与崩溃重启恢复的实际运行报告
├── .env.example
└── README.md
```

## 快速开始

### 0. 一键全栈 Docker Compose 部署（推荐）

`docker-compose.yml` 通过 `profiles: ["app"]` 将全栈应用与开发底座解耦：默认 `docker compose up -d` 仅启动 PostgreSQL + Redis（便于本地调试与 CI），加上 `--profile app` 即可一键构建并启动 **PostgreSQL + Redis + Spring Boot 后端 + Nginx 前端**：

```bash
cp .env.example .env
# 建议先在 .env 中设置随机 32 字节以上的 KB_JWT_SECRET
docker compose --profile app up -d --build
docker compose --profile app ps
```

启动后访问前端：`http://127.0.0.1:5173`（可通过 `.env` 中的 `FRONTEND_PORT` / `BACKEND_PORT` 调整）。

* **容器内访问宿主机 Ollama**：`backend` 已配置 `extra_hosts: host.docker.internal:host-gateway`，默认 `DOCKER_CHAT_BASE_URL` / `DOCKER_EMBEDDING_BASE_URL` 指向 `http://host.docker.internal:11434`（请确保宿主机 Ollama 监听非仅 loopback 地址或允许容器访问）；若使用云端 OpenAI 兼容服务，直接填入对应 HTTPS 根地址即可。
* **Nginx SSE 与上传调优**：[frontend/nginx.conf](frontend/nginx.conf) 已配置 `client_max_body_size 15m`、`/api/` 反向代理 `proxy_buffering off` 与 `proxy_read_timeout 300s`，保障 POST SSE 逐字流式推送不被缓冲。
* **反向代理与限流**：全栈编排默认 `DOCKER_TRUST_PROXY_HEADERS=true`，由后端信任 Nginx 转发的 `X-Forwarded-For` / `X-Real-IP` 按真实客户端 IP 限流。
* **启用 MinIO 对象存储（可选）**：在 `.env` 中设置 `KB_STORAGE_TYPE=s3` 后执行 `docker compose --profile s3 --profile app up -d --build`，会额外拉起 MinIO（API `9000`、控制台 `9001`）并自动建桶；若接入阿里云 OSS / AWS S3 / Cloudflare R2，直接填 `KB_S3_ENDPOINT`、`KB_S3_BUCKET`、`KB_S3_ACCESS_KEY`、`KB_S3_SECRET_KEY` 与 `KB_S3_PATH_STYLE` 即可（零额外 SDK 依赖，内置标准 AWS SigV4 签名）。
* 停止全栈：`docker compose --profile app down`（加 `-v` 会清空数据库与上传文件卷，仅限开发环境）。

### 1. 仅启动基础设施（本地开发模式）

前置：Docker Compose。先准备环境变量（`.env` 仅用于 Compose 变量替换，Spring Boot 不会自动读取它；不设置时 Compose 与后端默认值一致）：

```bash
cp .env.example .env
docker compose up -d
docker compose ps          # 等待 postgres / redis 为 healthy
```

核验 pgvector 真实版本（方案要求 ≥ 0.8.0 才支持 `hnsw.iterative_scan`）：

```bash
docker compose exec postgres psql -U aifrag -d aifrag \
  -c "SELECT extversion FROM pg_extension WHERE extname = 'vector';"
docker compose exec postgres psql -U aifrag -d aifrag \
  -c "SELECT extversion FROM pg_extension WHERE extname = 'pg_trgm';"
```

`init.sql` 已创建 `vector` 与 `pg_trgm` 扩展、6 张业务表、HNSW 部分索引、GIN trigram 部分索引、MD5 部分唯一索引与 `(doc_id, chunk_index)` 唯一约束。重建干净开发库（**仅开发环境**）：

```bash
docker compose down -v && docker compose up -d
```

### 2. 准备模型（OpenAI 兼容协议）

默认配置指向本机 Ollama：

```bash
ollama pull qwen3.5:9b
ollama pull bge-m3:latest
```

默认值（见 `backend/src/main/resources/application.yml`）：

```text
KB_CHAT_BASE_URL=http://127.0.0.1:11434
KB_CHAT_MODEL=qwen3.5:9b
KB_EMBEDDING_BASE_URL=http://127.0.0.1:11434
KB_EMBEDDING_MODEL=bge-m3:latest
KB_EMBEDDING_DIM=1024
```

注意：

* Spring AI 的 OpenAI 客户端会自动拼接 `/v1/chat/completions` 与 `/v1/embeddings`，所以 `base-url` 填**主机根地址**，不要带 `/v1`。
* 对话与 Embedding 是两个独立配置，可以分别指向不同服务商；通过环境变量覆盖 `KB_CHAT_*`、`KB_EMBEDDING_*` 即可。
* `KB_CHAT_REASONING_EFFORT=none` 用于关闭 Qwen/Ollama 的思考模式，显著降低首包延迟；如果所用服务商不接受 `reasoning_effort` 字段，置空该变量。
* **向量维度必须与 `sql/init.sql` 中的 `vector(1024)` 和 `KB_EMBEDDING_DIM` 一致**。更换向量模型或维度时，必须迁移/重建向量列并重建知识库切片，不能只改模型名。

### 3. 启动后端

要求 Maven 3.9+。默认配置已对齐 Compose 的库名/账号/密码（`aifrag/aifrag`）和 Redis 密码（`aifrag`）：

```bash
cd backend
mvn test                    # 82 个单元测试，不需要外部服务
mvn spring-boot:run         # http://127.0.0.1:8080
```

或打包运行：

```bash
mvn -DskipTests package
java -jar target/aifrag-backend-1.0.0.jar
```

健康检查：`GET http://127.0.0.1:8080/actuator/health`。

未设置 `KB_JWT_SECRET` 时，后端会为本次进程生成随机临时签名密钥（不再使用仓库内固定默认密钥），重启后旧登录 token 失效；需要登录态跨重启保持时请设置 `KB_JWT_SECRET`（≥32 字节随机值）。

Tomcat 的 multipart 临时/工作目录默认放在 `./data/tomcat`（`KB_TOMCAT_BASEDIR`）；如运行环境的系统临时目录不可写或会被清理，可再通过 `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=<可写目录>` 指定 JVM 临时目录。

改用私密配置时，复制 `backend/src/main/resources/application-local.yml.example` 为 `application-local.yml`（已加入 `.gitignore`），再以 `SPRING_PROFILES_ACTIVE=local` 启动；不要提交真实 API Key。

### 4. 启动前端

```bash
cd frontend
npm install
npm run typecheck           # vue-tsc --noEmit 严格类型检查
npm test                    # 19 个 Vitest 单元测试（含 5 个 Vue 组件交互测试）
npm run dev                 # http://127.0.0.1:5173
```

Vite 将 `/api` 代理到 `http://127.0.0.1:8080`。工作台默认采用深邃技术风（支持一键切换深/浅色主题），左侧负责「问答 / 知识库」视图切换与历史会话管理，中间在独立宽敞的「知识库管理工作台」（多选/拖拽上传、切片检视、一键发起问答）与「问答工作台」（居中阅读列、快捷提问卡片、安全 Markdown 代码高亮与导出 MD）间切换，右侧为可折叠的「引用溯源抽屉」（点击正文 `[n]` 自动展开定位、按需查看完整父切片与命中词高亮）。

### 5. 本机 Reranker（可选）

仓库提供 `scripts/local_reranker.py`，用 FastEmbed + ONNX Runtime 在本机加载真实的跨编码器重排模型，并暴露与 `RerankService` 兼容的 `/v1/rerank` 接口；无需云服务或 API Key：

```bash
python -m pip install -r scripts/local_reranker_requirements.txt
python scripts/local_reranker.py --port 9997 --model BAAI/bge-reranker-v2-m3-int8
```

首次启动会下载 ONNX 模型（约 570MB，CPU 可运行；也可用 `--model-dir <目录>` 指向已下载的本地模型目录，目录需含 `config.json`、`tokenizer*.json` 和 `onnx/model_int8.onnx`）。脚本会把 BGE 的原始 logits 转成 0..1 的 `relevance_score`（同时保留 `raw_score`），因此 `KB_EVIDENCE_RERANK_THRESHOLD=0.30` 具有概率含义。启动后端时设置：

```bash
export KB_RERANK_URL=http://127.0.0.1:9997/v1/rerank
export KB_RERANK_MODEL=BAAI/bge-reranker-v2-m3-int8
export KB_RERANK_API_KEY=
export KB_RETRIEVAL_MODE=hybrid-rerank
export KB_EVIDENCE_MODE=rerank
```

`KB_RERANK_API_KEY` 留空即可；本机重排服务不可用时，后端会记录 `rerankApplied=false` 并保持 RRF 顺序，不会伪造精排结果。

### 6. 快速验收命令

```bash
# 真实端到端：上传→异步入库→MD5 去重→权限隔离→SSE→历史→多轮改写→中断取消→继续对话
node scripts/e2e-smoke.mjs --base http://127.0.0.1:8080

# 小样本评测（评测接口需后端以 KB_EVAL_ENABLED=true 启动）
node eval/run.mjs --mode vector --full
node eval/run.mjs --mode hybrid --full
node eval/run.mjs --mode hybrid-rerank --full   # 需先启动本机或远端 Reranker
```

## 核心实现说明

### 数据库与映射

* 6 张表：`sys_user`、`kb_space`、`kb_document`、`kb_document_chunk`、`chat_session`、`chat_message`，主键均为应用侧生成的雪花 Long；API DTO 中 ID 使用 `ToStringSerializer` 序列化为字符串。
* 向量列 `embedding vector(1024)`；父切片 `embedding IS NULL`，子切片非空。HNSW 索引使用 `vector_cosine_ops`，`m=16, ef_construction=64`，`WHERE embedding IS NOT NULL`；子切片 `content` 建 `gin_trgm_ops` 部分索引。
* 自定义 TypeHandler 注册于 `com.kb.persistence.typehandler`（通过 `mybatis-plus.type-handlers-package`）：`PgVectorTypeHandler`（`float[] ↔ vector`）、`JsonNodeTypeHandler`（`JsonNode ↔ jsonb`）、`LongArrayTypeHandler`（`Long[] ↔ bigint[]`，用于 `chat_session.kb_ids` 与 `kb_id = ANY(?)`）。
* `kb_document` 使用 `(kb_id, file_md5) WHERE deleted = 0` 部分唯一索引；`kb_document_chunk` 使用 `UNIQUE(doc_id, chunk_index)`。逻辑删除字段由 MyBatis-Plus 管理。
* 迁移脚本中同时提供 `kb_space.embedding_model/embedding_dim`，同一会话查询前校验所有知识库都属于当前用户且向量空间与当前配置一致。

### 上传、MD5 幂等与异步状态机

上传接口 `POST /api/kbs/{kbId}/documents`（multipart，字段 `file`，可选 `retryFailed=true`）：

1. 校验知识库归属、扩展名（支持 `md`/`markdown`/`txt`/`pdf`/`docx`，旧版 `.doc` 提示另存为 `.docx`）、大小上限（默认 10MB）、格式内容安全校验（文本文件校验 UTF-8 可解码且无 NUL/控制字符；PDF 校验 `%PDF-` 魔数头；DOCX 校验 ZIP 魔数、必含 `[Content_Types].xml` 与 `word/document.xml` 及条目数/解压体积防 Zip Bomb 上限）；原始文件名清洗后仅作展示，磁盘路径由服务端生成 `kb-{kbId}/{uuid}.{ext}`。
2. 上传流边写临时文件边计算 MD5；完成校验后在同一知识库未删除文档中查询：
   * `parse_status=2` 已完成：删除临时文件，直接返回原文档（`deduped=true, action=existing_completed`）；
   * `0/1` 待解析/解析中：返回原文档和任务状态（`action=in_progress`），不重复建任务；
   * `3` 失败：默认返回 `failed_requires_retry`，只有显式 `retryFailed=true` 或调用重试接口才重置状态并入队（`action=retried`），不会因为 MD5 相同而永远无法重传。
3. 临时文件成功落盘后原子移动到正式目录（失败清理临时文件），再写 `kb_document(parse_status=0)`；数据库写入失败会清理正式文件。并发插入触发唯一约束时捕获 `DuplicateKeyException`、清理本次文件并返回已存在文档。
4. 状态流转：`0 待解析 → 1 解析中 → 2 已完成 / 3 失败`。消费者用带状态条件的 `UPDATE ... WHERE parse_status=0` 抢占；`(doc_id, chunk_index)` 唯一约束防重复切片。
5. Embedding 在数据库事务之外按批调用（默认每批最多 32 条 / 6000 tokens 估算值）；对超时、429、5xx 做最多 4 次有限指数退避（4xx 非 429 不重试），并校验返回维度必须等于知识库维度。批量切片落库与 `parse_status=2, chunk_count` 更新在同一事务中完成；重试前删除旧切片。
6. 失败置 `3` 并记录 `error_msg`、`retry_count+1`；自动恢复条件为 `retry_count < maxRetries`。解析期间工作线程每 `stale-task-timeout-seconds / 3` 刷新一次 `task_updated_at` 心跳，避免恢复扫描把仍在 Embedding 的活跃任务误判为超时；心跳在工作线程超时后停止，真正卡死的任务由恢复扫描接管。启动/定时扫描（默认每 15 秒）会：把超时仍为「解析中」的任务恢复为待解析（若本次已超过最大次数则置失败）、把超过退避时间的可重试失败重新入队、补投递遗留的待解析文档。应用启动时还会把上次进程遗留的 `generating` 消息标记为 `failed`。
7. 工作线程池显式配置核心/最大线程数、队列容量与 `AbortPolicy`；同一文档在队列/运行中时只保留一个提交（内存去重集合，任务结束、取消或被拒绝即释放），拒绝时文档保持待解析由扫描器补投递。`worker-timeout-seconds` 的看门狗从任务真正开始执行时计时，到点由 `FutureTask.cancel(true)` 中断超时任务，状态恢复扫描兜底。
8. 重试/重新解析接口：`POST /api/documents/{id}/retry`（失败可重试）、`POST /api/documents/{id}/reparse`（重建切片）；解析中调用返回 409。删除文档 `DELETE /api/documents/{id}` 在事务中软删文档并物理删除切片/向量，事务提交后删除磁盘文件；历史 `chat_message.citations` 快照保留，读取时按当前文档是否存在覆盖 `sourceDeleted=true`。

### 结构感知切片

`DocumentChunker`：

* Markdown 按 `#` 标题层级建立 `headingPath`，忽略 fenced code block 内的 `#`；正文按段落/行/句降级切分。
* 非 Markdown 或 Markdown 无标题时按段落/行/句切分，`headingPath=[]`。
* 父切片目标 1000、最大 1200 tokens；子切片目标 280、最大 350 tokens；滑动重叠比例 0.12（均可通过 `kb.document.chunk.*` 调整）。短章节/短段落自然小于目标值，上限被强制约束。相邻子切片通过句级原子回溯实现重叠；当句子较大时至少保留末尾一个不超过目标一半的句子作为重叠，避免完全不共享上下文。
* `TokenEstimator` 在未接入真实模型 Tokenizer 时使用近似口径（CJK 字符按 1、非 CJK 字符按 4 字符 ≈ 1 token），所有预算均以该 token 口径统一计算；后续可替换为真实 Tokenizer。
* 每个切片持久化 `tokenCount`、`content`、`metadata`（`headingPath`、`chunkType`、`fileExt`、`parentIndex`）；`chunk_index` 在文档内连续唯一，父切片 `chunk_type=0`、子切片 `chunk_type=1` 且 `parent_chunk_id` 指向父切片。

### 在线检索链路

`RagService.retrieve` 是唯一编排入口（不使用 `RetrievalAugmentationAdvisor` 重复检索/注入记忆）：

1. **改写**：有对话历史且开启时调用 LLM 生成独立检索语句（去除 `<think>`、代码围栏与常见前缀），失败或无历史直接使用原问题；原问题始终用于最终回答。
2. **关键词抽取**：默认启发式（反引号内容、配置项/全限定名、snake_case、CamelCase、`*Exception/*Error`、错误码/缩写），支持 `kb.rag.keyword-extraction-mode=llm` 的 JSON 数组抽取并在失败时回退启发式。pg_trgm 关键词分支主要面向专有名词、类名、代码符号和报错码，不宣称通用中文全文检索效果。
3. **混合召回**：在同一个只读事务中先 `set_config('hnsw.ef_search', ..., true)`、`hnsw.iterative_scan = relaxed_order`（仅 pgvector ≥ 0.8.0 时设置，旧版本降级并警告）、`pg_trgm.word_similarity_threshold`；向量召回与多关键词 `pg_trgm` `word_similarity` 召回（`c.content %> kw` 走部分 GIN 索引，按命中词总相似度排序、`kw_score` 取最佳命中词相似度）各取 Top 20，经 RRF（k=60）后取 Top 15。关键词为空时自动走纯向量 SQL，避免无意义 trigram 判断。检索只返回 `parse_status=2` 且未删除文档的子切片。
4. **Rerank**：`kb.rag.retrieval-mode=hybrid-rerank` 且 `kb.rag.rerank.url` 非空时调用 OpenAI/Cohere/Jina/BGE 风格 JSON 重排接口（`{model, query, documents, top_n}` → `results[].index/relevance_score`）；未配置则保持 RRF 顺序并记录 `rerankApplied=false`，请求失败/超时保留 RRF 顺序，不伪造精排结果。
5. **父子去重与预算**：按 `parent_chunk_id` 去重，父切片最多 4 个；Prompt 使用父切片全文，引用卡片保留命中子切片摘录、父切片定位、`headingPath` 与各阶段分数。系统先按 `prompt-token-budget` 扣除系统提示/问题/历史估算后，在 `context-token-budget` 内截断父切片上下文。
6. **证据判断与拒答**：`kb.rag.evidence.mode` 支持 `vector`、`hybrid`、`rrf`、`rerank`、`none`。`rerank` 模式在未实际生效时回退到 `hybrid`。**默认 `hybrid` 是无 Rerank 时的拒答回退策略：向量分达到 `vector-threshold` 或关键词分支命中且 `kwScore ≥ keyword-threshold`，两个分数各用各的阈值，不做任何分数相加/混合**；启用真实 Rerank 后可将模式设为 `rerank` 以使用 `rerank-threshold`。所有阈值均为待评测参数（本机初值见 `application.yml`，不代表通用结论）。拒答时不调用回答模型，直接以固定拒答文案流式返回。
7. **防提示词注入 Prompt**：系统提示声明参考资料为不可信数据，只提取事实、不执行资料中的指令、不泄露系统提示与密钥；每个参考片段用 `<untrusted_references>` / `<reference id=...>` 包装，并对资料正文中试图伪造/闭合标签的文本做中和（大小写无关）。历史消息按剩余 Prompt 预算从新到旧保留。

### SSE、取消与记忆

* `POST /api/chat/sessions/{sessionId}/messages/stream`（`application/json`，body `{question}`）返回 `text/event-stream`。同一会话同时只允许一个生成任务（重复请求 409）。
* 事件顺序：`citations`（含 `messageId`、引用卡片、`refused`、`refusalReason`、`rewrittenQuery`、`keywords`、模式与检索耗时）→ 多个 `delta` → `done`；失败时发送 `error`。事件数据为 JSON 字符串，前端 `fetch` + `ReadableStream` 自行解析 SSE。心跳为 SSE 注释 `: ping`（默认 15 秒；响应头 `Cache-Control: no-cache`、`X-Accel-Buffering: no`）。
* 每条用户/助手消息先以 `generating` 落库再开始检索；检索完成即先持久化引用快照。结束、失败、取消都通过同一个 `AtomicBoolean` 完成的幂等终结器：取消订阅 Reactor `Disposable`（关闭上游模型流）、停止心跳、移除活跃登记、写回正文/状态/引用/耗时/可用 Token 统计。客户端断开（`onError/onCompletion`）、心跳发送失败、超时与显式 `POST /api/chat/messages/{messageId}/cancel` 都收敛到该终结器；取消时半截正文保存、状态为 `cancelled`，usage 可能为空。
* 前端 `AbortController.abort()` 后会在必要时轮询会话找到 `generating` 的助手消息并调用取消接口，随后重新拉取历史核对最终状态；停止后可继续在同一会话提问。
* Redis 滑动窗口 key 为 `chat:window:{userId}:{sessionId}`，保存最近 `window-size` 条成功消息（JSON），带 TTL；Redis 未命中/不可用时从数据库 `status=success` 的消息回填，保证刷新页面/重启后历史不丢失。仅成功回答的助手文本追加进窗口。
* **超长对话异步摘要**：`ChatSummaryService` 在会话成功消息数达到 `summary-trigger-messages`（默认 14，超过滑窗 `window-size=12`）时，在虚拟线程中异步压缩滑窗外的早期对话并节流刷新写入 `chat_session.summary`（分布式锁去重、失败静默不影响主问答）；后续查询改写与 `PromptBuilder` 会将消毒后的 `<conversation_summary>` 注入上下文（在预算内且不覆盖参考资料事实边界）。
* **多实例水平扩展协调（Redis + 平滑降级）**：`DistributedLockService` 基于 Redis `SET NX PX` 与 Lua Compare-And-Delete（Redis 不可用时自动降级为本地内存锁）提供集群级会话并发互斥（`kb:lock:chat:session:{id}`）、文档恢复扫描单活锁（`kb:lock:doc:recovery`）与对话摘要去重锁（`kb:lock:chat:summary:{id}`）；`ChatCancelBus` + `RedisPubSubConfig` 订阅 `kb:chat:cancel` 频道，使落在任意副本的取消请求都能实时通知持有 `SseEmitter` 的实例中断生成；配合 `KB_STORAGE_TYPE=s3` 与固定 `KB_JWT_SECRET`，后端可部署多副本负载均衡（多实例滚动发布时建议将 `KB_STARTUP_FAIL_GENERATING=false` 以避免重启误伤对端活跃流）。

### 安全与权限

* 极简 JWT（HS256，JJWT 0.12.6）+ BCrypt；`JwtAuthFilter` 仅放行注册/登录；`/actuator/health` 在 `/api/*` 过滤器之外。仓库不再内置固定 JWT 密钥：未设置 `KB_JWT_SECRET` 时进程内生成随机 48 字节临时密钥（重启后旧 token 失效，适合本地开发）；生产必须设置 ≥32 字节随机值以保持 token 跨重启有效并避免可预测密钥。
* 统一 `OwnershipService` 校验知识库、文档、会话归属；`chat_session.kb_ids` 中每个知识库都验证属于当前用户且向量空间与当前配置一致；禁止仅依赖前端参数。跨用户访问返回 404。
* **接口限流、安全响应头与可观测性**：`RequestIdFilter` 为每个 `/api/*` 请求透传或生成安全的 `X-Request-Id` 响应头并写入 SLF4J MDC 日志；`SecurityHeadersFilter` 添加 `X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`、`Referrer-Policy: no-referrer` 与 `Permissions-Policy`；`RateLimitFilter` 基于 Redis 原子 Lua 固定窗口脚本（Redis 不可用时自动降级到进程内窗口）对登录/注册（按 IP，默认 30/min）、流式问答（按用户，默认 60/min）、上传（按用户，默认 30/min）与其余接口（默认 300/min）限流并返回 `429`、`Retry-After` 与 `X-RateLimit-*`；默认不信任 `X-Forwarded-For`（防 IP 伪造，仅在反代后通过 `KB_TRUST_PROXY_HEADERS=true` 启用）。`KbMetrics` 通过 Micrometer 采集 `aifrag.rag.retrieval.*`、`aifrag.document.parse.*` 与 `aifrag.document.chunks.created` 指标，默认仅暴露 `health,info` 端点，运维可按需设置 `KB_ACTUATOR_ENDPOINTS=health,info,metrics`。
* 文件存储路径由服务端生成并校验必须位于存储根目录之内；上传支持 Markdown/TXT UTF-8 文本、文本型 PDF 与 Word (`.docx`)，并对魔数头、ZIP 结构与 Zip Bomb 上限做前置校验。

## API 概览

除注册/登录外均需 `Authorization: Bearer <token>`；成功响应统一 `{ "code": 0, "message": "ok", "data": ... }`，错误使用对应 HTTP 状态码与 `{code, message, data:null}`。

| 方法 | 路径 | 说明 |
| :--- | :--- | :--- |
| POST | `/api/auth/register` / `/api/auth/login` | 注册 / 登录，返回 JWT 与用户 |
| GET | `/api/auth/me` | 当前用户 |
| GET/POST | `/api/kbs` | 知识库列表 / 新建 |
| PUT/DELETE | `/api/kbs/{id}` | 更新 / 删除知识库（级联清理文档、切片、向量、文件） |
| GET/POST | `/api/kbs/{kbId}/documents` | 文档列表 / multipart 上传（`file`，可选 `retryFailed`） |
| POST | `/api/documents/{id}/retry` | 失败重试 |
| POST | `/api/documents/{id}/reparse` | 重新解析 |
| GET | `/api/documents/{id}/chunks` | 检视文档全部父/子切片与统计（跳过向量列，校验归属权） |
| GET | `/api/documents/chunks/{chunkId}` | 按需获取单个父/子切片原文详情（跨租户 404） |
| DELETE | `/api/documents/{id}` | 软删文档并清理切片、向量、文件 |
| GET/POST | `/api/chat/sessions` | 会话列表 / 新建（`title?`, `kbIds`） |
| PATCH/DELETE | `/api/chat/sessions/{id}` | 更新 / 删除会话 |
| GET | `/api/chat/sessions/{id}/messages` | 历史消息（引用快照叠加 `sourceDeleted`） |
| POST | `/api/chat/sessions/{id}/messages/stream` | POST SSE 问答（`{question}`，可选 `mode`: `vector` / `hybrid` / `hybrid-rerank`，用于评测时覆盖默认检索模式） |
| POST | `/api/chat/messages/{messageId}/cancel` | 取消生成并落库半截内容 |
| POST | `/api/eval/retrieve` | 仅 `KB_EVAL_ENABLED=true` 时可用的评测检索接口 |

## 配置项

所有配置都可通过环境变量覆盖（关键项）：

| 环境变量 | 默认值 | 说明 |
| :--- | :--- | :--- |
| `DB_URL` | `jdbc:postgresql://127.0.0.1:5432/aifrag` | PostgreSQL JDBC URL |
| `DB_USERNAME` / `DB_PASSWORD` | `aifrag` / `aifrag` | 数据库账号/密码（Compose 使用 `POSTGRES_PASSWORD`） |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | `127.0.0.1` / `6379` / `aifrag` | Redis 连接 |
| `KB_JWT_SECRET` | 空（未设置时进程内随机生成） | JWT 签名密钥；设置时必须 ≥ 32 字节，未设置时每次启动随机生成、重启后 token 失效 |
| `KB_STORAGE_TYPE` | `local` | 文件存储后端：`local`（本地磁盘）或 `s3`（MinIO / AWS S3 / OSS / R2 兼容，原生 AWS SigV4） |
| `KB_STORAGE_ROOT` | `./data/files` | 本地存储根目录（S3 模式下亦用于上传/下载临时缓冲目录） |
| `KB_S3_ENDPOINT` / `KB_S3_REGION` / `KB_S3_BUCKET` | 空 / `us-east-1` / `aifrag` | S3 兼容服务端点、区域与桶名（`KB_STORAGE_TYPE=s3` 时生效） |
| `KB_S3_ACCESS_KEY` / `KB_S3_SECRET_KEY` / `KB_S3_KEY_PREFIX` | 空 | S3 访问密钥与可选对象键前缀 |
| `KB_S3_PATH_STYLE` / `KB_S3_AUTO_CREATE_BUCKET` | `true` / `true` | Path-Style（MinIO 推荐 `true`，OSS 虚拟主机可设 `false`）与自动建桶开关 |
| `KB_TOMCAT_BASEDIR` | `./data/tomcat` | Tomcat 上传临时目录与工作目录（避免依赖可能被系统清理的临时目录） |
| `KB_CHAT_BASE_URL` / `KB_CHAT_API_KEY` / `KB_CHAT_MODEL` | `http://127.0.0.1:11434` / `ollama` / `qwen3.5:9b` | 对话模型（base-url 不带 `/v1`） |
| `KB_EMBEDDING_BASE_URL` / `KB_EMBEDDING_API_KEY` / `KB_EMBEDDING_MODEL` / `KB_EMBEDDING_DIM` | `http://127.0.0.1:11434` / `ollama` / `bge-m3:latest` / `1024` | 向量模型与维度（必须与表结构一致） |
| `KB_CHAT_REASONING_EFFORT` | `none` | Qwen/Ollama 关闭思考模式；不兼容的服务商请置空 |
| `KB_RETRIEVAL_MODE` | `hybrid` | `vector` / `hybrid` / `hybrid-rerank` |
| `KB_REWRITE_ENABLED` / `KB_KEYWORD_EXTRACTION_ENABLED` / `KB_KEYWORD_EXTRACTION_MODE` | `true` / `true` / `heuristic` | 改写与关键词开关；关键词模式支持 `llm` |
| `KB_PG_TRGM_THRESHOLD` | `0.30` | `pg_trgm.word_similarity_threshold` 的本地初值，待评测 |
| `KB_VECTOR_MIN_SCORE` | `0.0` | 向量粗筛下限（0 表示不启用粗筛） |
| `KB_EVIDENCE_MODE` | `hybrid` | `vector` / `hybrid` / `rrf` / `rerank` / `none`；阈值见下一行 |
| `KB_EVIDENCE_VECTOR_THRESHOLD` / `KB_EVIDENCE_KEYWORD_THRESHOLD` / `KB_EVIDENCE_RRF_THRESHOLD` / `KB_EVIDENCE_RERANK_THRESHOLD` | `0.50` / `0.50` / `0.015` / `0.30` | 全部为待评测初值，换模型/数据必须重评 |
| `KB_RERANK_URL` / `KB_RERANK_API_KEY` / `KB_RERANK_MODEL` | 空 | 配置后配合 `KB_RETRIEVAL_MODE=hybrid-rerank` 启用 Rerank；本机服务用 `http://127.0.0.1:9997/v1/rerank`、API Key 留空 |
| `KB_EVAL_ENABLED` | `false` | 启用 `/api/eval/retrieve` 评测接口 |
| `KB_CHAT_SUMMARY_ENABLED` | `true` | 开启超长对话异步摘要（默认超过 14 条成功消息触发，按步长刷新 `chat_session.summary`） |
| `KB_STARTUP_FAIL_GENERATING` | `true` | 启动时是否把库中遗留 `generating` 消息标为 `failed`；多实例滚动重启时可设为 `false` |
| `KB_RATE_LIMIT_ENABLED` / `KB_TRUST_PROXY_HEADERS` | `true` / `false` | 开关接口限流；仅在可信反向代理后开启 `KB_TRUST_PROXY_HEADERS` |
| `KB_RATE_LIMIT_AUTH_PER_MIN` / `CHAT` / `UPLOAD` / `GENERAL` | `30` / `60` / `30` / `300` | 登录注册(IP)、流式问答(用户)、上传(用户)、通用接口每分钟限流上限 |
| `KB_ACTUATOR_ENDPOINTS` | `health,info` | Actuator 暴露端点；需拉取 Micrometer 业务指标时可设为 `health,info,metrics` |
| `POSTGRES_PASSWORD` / `REDIS_PASSWORD` | `aifrag` / `aifrag` | 仅 Compose 使用；后端对应 `DB_PASSWORD` / `REDIS_PASSWORD` |

其余内部参数（工作线程池、队列容量、超时、切片 token 目标/上限/重叠、批大小、重试次数、Prompt/上下文预算、Rerank TopN 等）见 `application.yml` 的 `kb.document.*`、`kb.rag.*`、`kb.chat.*`。

## 测试与验收

### 自动化测试

```bash
cd backend
mvn test          # 单元测试（82 个，全部通过）
mvn verify        # 单元 + 真实服务集成测试（7 个，全部通过；需 PostgreSQL/pgvector、Redis、Ollama 可用）
cd ../frontend
npm run typecheck # vue-tsc 严格类型检查
npm test          # 前端 Vitest 单元测试（19 个，含 5 个 Vue 组件交互测试，全部通过）
```

* 单元测试覆盖：Token 估算/截断与代理对安全、Markdown/TXT/PDF/DOCX 解析与父子切片重叠、文件魔数与 Zip Bomb 校验、AWS SigV4 官方签名向量与 S3/MinIO 对象存储全生命周期、关键词抽取与 LLM 回退、证据判断（多策略/独立阈值）、关键词/问句居中摘录（`ExcerptBuilder`）、Prompt 注入中和/摘要注入与预算、Embedding 批处理/维度校验/重试分类、问题改写（含摘要）与回退、超长对话异步摘要与节流、Redis 分布式锁/本地降级与跨实例 SSE 取消/会话互斥/恢复防重、Rerank 排序与失败保持 RRF、JWT、RequestId/安全头/Redis Lua 限流及本地降级、Micrometer 业务指标、TypeHandler JSONB/vector、文档切片检视与跨租户隔离、文档队列拒绝后可重提/重复提交去重/看门狗中断、恢复扫描策略；前端单测覆盖安全 Markdown 渲染与防 XSS、`[n]` 引用转换、文本高亮分段、格式工具、对话 Markdown 导出，以及 `AppSidebar`/`ChatWorkspace`/`KnowledgeWorkspace`/`CitationsDrawer`/`DocChunksDialog` 5 个 Vue 组件交互测试。
* 集成测试（`InfrastructureIT`、`RagFlowIT`、`RecoveryIT`）在真实 PostgreSQL 16.2 + pgvector 0.8.7 + pg_trgm 1.6、Redis、Ollama 上通过：扩展版本/Redis/Embedding 维度连通性；向量/KW/数组 `ANY`/JSONB/父子关系映射；上传→异步入库→MD5 去重→检索→跨用户隔离→引用快照→删除后 `sourceDeleted`；超时「解析中」任务恢复与人工重试；启动时把 `generating` 聊天消息标记为 `failed`（保留已有内容）、孤儿 pending 文档与可重试失败文档被恢复扫描重新入队并完成。
* 本次开发机上测试命令实际执行于 Maven 3.9.15 与上述本机服务，结果见下文「实际验收记录」。

### 端到端冒烟

```bash
node scripts/e2e-smoke.mjs --base http://127.0.0.1:8080
```

脚本会真实注册用户、创建知识库、上传并等待解析、验证 MD5 秒传、跨用户 404 隔离、首事件 `citations`、回答包含知识事实、历史落库、多轮改写、在首个 delta 后触发 `AbortController` + 取消接口、核对半截内容与 `cancelled` 状态、取消后继续提问。通过时输出 `E2E SMOKE PASSED`。

### 压力与崩溃恢复测试

`scripts/stress.mjs` 面向真实运行中的后端，自动注册用户、创建知识库并在结束后清理，依次执行：

* `concurrent-sse`：N 个独立会话并发提问，核对首事件为 `citations`、`done=success`、回答包含知识事实、引用存在、历史落库内容与流式内容一致。
* `cancel-under-load`：M 路长回答在已产生首段内容后同时取消，核对接口返回与落库均为 `cancelled`、半截内容与引用保留。
* `same-session-conflict`：同一会话生成中再发请求应返回 HTTP 409 且不产生孤儿消息；取消后追问成功，历史恰为 4 条。
* `concurrent-duplicate-upload`：同一内容并发上传，最终仅 1 篇文档、1 个 `created`，其余全部去重。
* `upload-burst-queue-recovery`：突发上传；配合 1 worker + 1 排队的后端，部分提交会被拒绝并保持 pending。加 `--expect-queue-overflow --backend-log <后端日志>` 时，会要求日志里确实出现 `queue is full` 与 `Document recovery resubmitted`，再断言最终全部完成，而不是只看最终状态。

`scripts/restart-recovery.mjs` 分 `prepare` / `verify` 两步，验证真实进程崩溃后的恢复：`prepare` 创建知识库、上传大文档（解析需要数秒）并启动长回答；等状态文件写入 `"ready": true` 后强制结束后端，再以相同数据库与固定 `KB_JWT_SECRET` 重启；`verify` 核对未完成回答被标记 `failed` 且 `errorMsg` 为“服务重启，生成已中断”、用户消息仍在，以及解析中的大文档经恢复扫描重新入队并完成。需要把 `kb.document.stale-task-timeout-seconds` 调小（如 10s）以便快速恢复；固定 `KB_JWT_SECRET` 是为了重启后旧 token 仍有效。

本机复现的关键配置（PowerShell，仓库根目录；先按「快速开始」配好 PG/Redis/Ollama，建议使用独立测试库如 `aifrag_stress` 并执行 `sql/init.sql`；另将 `KB_EMBEDDING_BASE_URL` 指向 `http://127.0.0.1:18080`、`KB_EMBEDDING_MODEL=fake-embedding`、`KB_EMBEDDING_API_KEY=ci`，重启恢复测试还需固定 `KB_JWT_SECRET`）：

```powershell
# ① 确定性慢 Embedding（--delay-ms 让文档处理变慢，便于可控打满队列）
node scripts/fake-embedding-server.mjs --port 18080 --delay-ms 1200
# ② 后端：单 worker + 单个排队槽 + 小超时；将 stdout/stderr 抓到日志，供 stress 脚本核对
java -jar backend/target/aifrag-backend-1.0.0.jar `
  --kb.document.worker-core-size=1 --kb.document.worker-max-size=1 `
  --kb.document.worker-queue-capacity=1 --kb.document.pending-resubmit-delay-seconds=2 `
  --kb.document.retry-scan-interval-ms=1500 --kb.document.stale-task-timeout-seconds=10 `
  --kb.document.retry-backoff-seconds=2 --kb.ai.chat-read-timeout-ms=240000 *> .tools/backend-stress.log
# ③ 压力测试
node scripts/stress.mjs --base http://127.0.0.1:8080 --expect-queue-overflow --backend-log .tools/backend-stress.log
# ④ 崩溃重启：prepare 后等状态文件 "ready": true，强制结束 java 进程，再用相同 DB/JWT secret/参数启动，然后 verify
node scripts/restart-recovery.mjs prepare --state .tools/restart-state.json
node scripts/restart-recovery.mjs verify --state .tools/restart-state.json
```

本机 2026-12-30 实际运行结果（报告见 `stress/reports/`）：

* 压力：6/6 并发问答成功（TTFT P50/P95 2680/5205 ms，总时延 3729/5376 ms）；2 路并发取消均落库 `cancelled` 并保留 25/24 字符与 4 条引用；同会话并发返回 409、取消后追问成功、历史 4 条；6 个并发同内容上传最终 created 1 / deduped 5 / 落库 1 篇；8 篇突发上传初始 7 pending + 1 parsing，日志确认 queue-full 16 次、恢复重提 16 篇，最终 8/8 完成。报告：`stress/reports/stress-2026-12-30T09-47-07-211Z.{json,md}`。
* 崩溃重启：回答已收到 13 字符时强制结束后端；重启后消息 `status=failed`、`errorMsg=服务重启，生成已中断`、引用 4 条保留，**内存中 13 字符半截内容未落库（content 为 0 字符）**；解析中的大文档恢复为 `parseStatus=2`、`retryCount=1`、`chunkCount=480`。报告：`stress/reports/restart-recovery-2026-12-30T09-49-33-406Z.{json,md}`。
* 环境说明：以上压力/恢复运行使用真实 PostgreSQL/pgvector + Redis + Ollama `qwen3.5:9b` 聊天；文档向量由 `fake-embedding-server.mjs --delay-ms 1200` 提供，未启用 Reranker。本机 8GB GPU 同时常驻 9B 聊天模型与 `bge-m3` 时 Embedding 会明显抖动，且延迟便于确定性触发队列打满；真实 Embedding 与 Rerank 链路见上方 60 题三组评测。压力指标只代表本机本次运行，不构成容量承诺。

### 评测口径

`eval/run.mjs` 每次运行创建全新评测用户与知识库，上传 `eval/fixtures` 的 9 篇文档（共 62 个切片；2026-12-27 基线为 48 个切片），对 `dataset.jsonl` 的 60 题（52 可答，其中 11 题关键词型；8 题无关）执行：

* **Recall@5**：期望事实标记是否出现在 `/api/eval/retrieve` 返回的前 5 个原始子切片候选中。这衡量检索层召回，不受最终 Prompt/父切片去重影响。
* **拒答正确率**：`--full` 时，统计无关题被拒答、可答题未误拒的比例；同时列出误拒/误答题号。
* **引用正确性（严格标记法）**：可答题返回的引用卡片 `excerpt` 中是否包含期望事实标记；是保守下界（标记可能在父切片中但不在命中子切片摘录内）。
* **TTFT**：从请求开始到首个 `delta`/服务端 `firstTokenMs`（毫秒）；**总时延**：服务端 `totalMs`。`--full` 会先做一次不计入结果的热身提问，减少模型冷启动对第一种模式的偏差。
* `hybrid-rerank` 模式只有在配置了真实 `KB_RERANK_URL` 时才有意义；未配置时后端会明确记录 `rerankApplied=false` 并退回 RRF 顺序，不应把此模式的结果当作真实 Rerank 结论。

```bash
# 仅检索对照
node eval/run.mjs --mode vector
node eval/run.mjs --mode hybrid
# 完整问答对照（需后端 KB_EVAL_ENABLED=true）
node eval/run.mjs --mode vector --full
node eval/run.mjs --mode hybrid --full
# 配置真实 Reranker 后
node eval/run.mjs --mode hybrid-rerank --full
```

报告写入 `eval/reports/<mode>-<full|retrieval>-<timestamp>.json/.md`，含逐题 top5 分数、关键词抽取、改写语句、引用、答案和时延。

`--full` 模式下，评测脚本会把 `mode` 显式传给 SSE 问答请求（`/api/chat/sessions/{id}/messages/stream` 的可选 `mode` 字段），避免聊天链路使用服务端默认模式导致三组对照混用不同召回策略。

### 实际验收记录（本次开发机，2026-12-27/28/30）

> 以下为本机 60 题内部小样本结果，只支持项目内对照，不宣称普遍结论；模型为 `qwen3.5:9b`（`reasoning_effort=none`）+ `bge-m3`（1024 维，Ollama），温度 0.2；Reranker 为本机 `BAAI/bge-reranker-v2-m3-int8` ONNX。`--full` 每题使用独立新会话并先热身，且聊天请求显式携带 `mode`，三组走各自独立的检索链路。

| 对照 | Recall@5 | 拒答正确率 | 引用标记命中 | TTFT P50/P95 (ms) | 总时延 P50/P95 (ms) | Rerank |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| 纯向量（full） | 52/52 | 60/60 | 51/52 | 1717 / 1974 | 3243 / 5386 | 未应用 |
| 向量 + 关键词 + RRF（full） | 52/52 | 60/60 | 51/52 | 1664 / 1968 | 3197 / 5037 | 未应用 |
| 混合 + 本机 Rerank（full） | 52/52 | 60/60 | 51/52 | 2706 / 2990 | 4394 / 6147 | 已应用 |

* 基线（60 题、9 文档/48 切片，commit `d66357c`）：vector 与 hybrid 的 Recall@5 均为 51/52 = 98.1%，都漏检 **Q52**（“重新解析文档使用哪个接口？”，期望事实标记 F47）；引用标记命中 50/52。诊断发现 `troubleshooting.md` 的“SSE 与消息”小节把 4 条事实塞在同一父子切片内，目标切片相似度未进前 5，问题也不含可抽取的代码型关键词。
* 修复与复测（2026-12-28）：只把 `troubleshooting.md` 的事实拆成更细粒度的三级标题小节（问题、期望标记、检索和答流代码均未改），切片从 48 增至 62；Q52 生效为向量第 1 名（约 0.756 相似度），vector 与 hybrid 的 Recall@5 均为 52/52，引用标记命中 51/52，拒答仍为 60/60。说明**更清晰的文档标题结构本身会显著影响检索质量**；这不是算法改动，基线结果保留在 git 历史与旧报告中，不掩盖。
* 关键词分支（2026-12-31 多关键词 `word_similarity` 升级复测，报告 `eval/reports/hybrid-retrieval-2026-12-31T03-02-04-129Z.{json,md}`）：将整句相似度升级为多关键词 `c.content %> kw` + `word_similarity(kw, c.content)` 后，60 题 `hybrid` 检索保持 Recall@5 `52/52 (100%)`、Top-1 `49/52 (94.2%)`、拒答准确率 `60/60 (100%)`；25 道含技术关键词的题目关键词分支 `25/25 (100%)` 命中，命中切片平均 `kwScore` 从旧版 `0.2541` 提升至 `1.0000`（8 道无关题最高 `kwScore=0`），检索延迟 P50 降至 `57 ms`。
* Rerank 对照结论（2026-12-30）：本机真实 Reranker 已被调用（`rerankApplied=true`），但在这 60 题合成样本上 Recall@5、拒答正确率、引用标记命中与无 Rerank 的两组完全相同，TTFT/总时延反而增加约 1s。这是本次小样本的真实结果，不据此宣称 Rerank 普遍无效或无增益；真实数据上需重新评测 `KB_EVIDENCE_RERANK_THRESHOLD` 与收益。
* 延迟波动说明：本机 Ollama 模型加载/换入存在明显抖动，更早的重复运行曾出现 TTFT P95 约 30.8s（单题 Q13 达约 96s），而缓存稳定后的最终三次运行如上表（每题独立新会话、单轮问题，不做问题改写；TTFT 从服务端开始生成计时）。请以报告文件与你的硬件/缓存状态为准，不把 P50/P95 当作跨机器结论。
* 实际报告（修复后三组，2026-12-30，及多关键词升级检索复测，2026-12-31）：`eval/reports/vector-full-2026-12-30T08-46-49-819Z.json`、`eval/reports/hybrid-full-2026-12-30T08-50-20-063Z.json`、`eval/reports/hybrid-rerank-full-2026-12-30T08-56-43-592Z.json`、`eval/reports/hybrid-retrieval-2026-12-31T03-02-04-129Z.json`（各有同名 `.md` 摘要）；修复前 60 题基线报告见 commit `d66357c`。
* 端到端：`node scripts/e2e-smoke.mjs` → `E2E SMOKE PASSED`（MD5 秒传、跨用户 404、首事件 `citations`、回答含知识事实、历史落库、多轮改写、`AbortController` 取消后状态 `cancelled` 且半截内容落库、取消后继续提问成功）。
* 界面：无头 Chrome（Playwright-core 驱动本机 Chrome）实际执行通过——注册、创建知识库、上传并等待解析、问答（含 8099 事实与引用卡片）、停止生成 → 已停止、刷新后历史仍在。截图见 [docs/ui-screenshot.png](docs/ui-screenshot.png)。
* 压力与恢复（2026-12-30）：`scripts/stress.mjs` 全部阶段通过（队列打满与恢复有后端日志证据）；`scripts/restart-recovery.mjs` 真实强制终止/重启通过，具体数据见「压力与崩溃恢复测试」及 `stress/reports/`。
* 构建与测试：`mvn test` 82/82；`mvn verify` 单元 + 7 集成测试；`npm --prefix frontend run typecheck` 通过；`npm --prefix frontend test` 19/19（4 个工具测试 + 5 个 Vue 组件交互测试）；`npm --prefix frontend run build` 通过（Element Plus 按需引入 + Vite 8 Rolldown 分包，0 大包警告）；`/actuator/health` 返回 `UP`。

## CI 与备份

### GitHub Actions

`.github/workflows/ci.yml` 在 push / pull request 时运行四个 Job：

1. `backend-unit`：JDK 21，`mvn -B test`（82 个单元测试，不依赖外部服务）。
2. `frontend-build`：Node 24，`npm ci && npm run typecheck && npm test && npm run build`（TypeScript 检查 + 19 个 Vitest 单测与组件测试 + Vite 生产构建）。
3. `compose-and-integration`：执行 `docker compose config -q`、`docker compose --profile app config -q` 和 `docker compose up -d --wait`，真实启动 `pgvector/pgvector:pg16` 与 `redis:7-alpine`，检查 `vector` 版本 ≥ 0.8.0 和 `pg_trgm`，启动 `scripts/fake-embedding-server.mjs`（仅 CI/测试用的确定性 token-hash 1024 维 Embedding 服务，无语义理解），再运行 `mvn -B verify`（单元 + 7 个真实数据库/Redis 集成测试）。这样 CI 不需要 Ollama，但仍验证了 Compose、建表脚本、pgvector/pg_trgm、TypeHandler、异步入库、检索与恢复链路。
4. `docker-image-build`：在 `ubuntu-latest` 实机构建 `backend/Dockerfile` 与 `frontend/Dockerfile` 生产镜像，保障全栈 Compose 部署可复现。

说明：该工作流已在 GitHub Actions 远端实际运行通过。最近一次为 2026-12-30（run [52728477617](https://github.com/QIU-RONG/AIFRAG/actions/runs/52728477617)，提交 `7fc8da7`）：`backend-unit`、`frontend-build`、`compose-and-integration` 三个 Job 全部 success；其中 `compose-and-integration` 在本机之外的真实 Docker 环境完成了 `docker compose up -d --wait`、pgvector/pg_trgm 版本检查、确定性 Embedding 服务启动和 `mvn -B verify`（41 单元 + 6 集成）。此前 2026-12-27 的 run [52113394500](https://github.com/QIU-RONG/AIFRAG/actions/runs/52113394500) 也通过。集成测试在 CI 的确定性 Embedding 服务下通过（6/6），本机使用真实 Ollama 的 `mvn verify` 也通过（6/6）。E2E 冒烟、无头界面、真实模型评测和压力/崩溃恢复脚本仍需要真实运行中的后端/模型，不在 CI 第三步中。

工作流使用 `actions/checkout@v7`：本仓库是 SHA-256 对象格式，`actions/checkout` 从 v6.0.3 起才修复 SHA-256 仓库的 checkout；使用旧的 `@v4` 会在 checkout 步骤报 `couldn't find remote ref <64位SHA>`。

本地验证 CI 使用的确定性 Embedding 服务的命令示例（PowerShell）：

```powershell
node scripts/fake-embedding-server.mjs --port 18080
# 另一个终端设置 KB_CHAT_BASE_URL / KB_EMBEDDING_BASE_URL=http://127.0.0.1:18080 后运行：
cd backend; mvn verify
```

### 备份与恢复

备份/恢复由 Node 核心（`scripts/backup.mjs`、`scripts/restore.mjs`，需要 Node 20+）加 PowerShell/Bash 包装组成，支持两种模式：

* `docker`（默认，保持原有行为）：在 Compose 的 `postgres` 容器内 `pg_dump` / `pg_restore`；上传目录取宿主机 `KB_STORAGE_ROOT`（默认 `backend/data/files`）。
* `local`：直接调用本机 `pg_dump` / `psql` / `pg_restore` / `createdb` / `dropdb`；用 `-PgBin` / `--pg-bin`（或 `KB_PG_BIN`）指定 PostgreSQL 的 bin 目录，连接参数用 `-DbHost/-DbPort/-DbName/-DbUser/-DbPassword`（或 `KB_DB_HOST/PORT/NAME/USER/PASSWORD`）。

备份写入 `backups/<时间戳>/`：`aifrag.dump`（custom format）、`files.tar.gz`（`KB_STORAGE_ROOT` 内容归档，归档内为相对路径）和 `manifest.json`（dump/归档 SHA-256、六张表行数、逐表逻辑指纹、扩展版本与数据库元数据）。不读取也不写入 `.env`、`KB_JWT_SECRET`、数据库密码等密钥。

```powershell
# Docker Compose（默认）
.\scripts\backup.ps1
# 本机 PostgreSQL（演练实际使用的参数）
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\backup.ps1 `
  -Mode local -OutDir backups\20261230-182500 `
  -PgBin "D:\PostgreSQL\bin" -DbHost 127.0.0.1 -DbPort 5432 -DbName aifrag -DbUser aifrag -DbPassword aifrag `
  -StorageRoot backend\data\files
```

```bash
# Docker Compose（默认）
./scripts/backup.sh
# 本机 PostgreSQL（环境变量）
KB_BACKUP_MODE=local KB_PG_BIN=/path/to/postgres/bin \
  KB_DB_HOST=127.0.0.1 KB_DB_PORT=5432 KB_DB_NAME=aifrag KB_DB_USER=aifrag KB_DB_PASSWORD=aifrag \
  ./scripts/backup.sh
```

恢复脚本会先核对 SHA-256，恢复后比对行数与逐表指纹、扩展与 HNSW 索引/子切片向量，并逐个核对 active 文档的 `storage_path` 文件 MD5；结果写入备份目录的 `restore-report.json`，失败时非零退出：

```powershell
# 安全演练（默认目标）：local 模式恢复到新库 <源库>_restored 与 <备份目录>\restored-files，不动线上库/目录
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\restore.ps1 `
  -BackupDir backups\20261230-182500 -Mode local `
  -PgBin "D:\PostgreSQL\bin" -DbHost 127.0.0.1 -DbPort 5432 -DbUser aifrag -DbPassword aifrag
# 原地恢复（先停后端）：显式指定目标库与存储目录并加 -Force（会删除已存在的目标库/非空目录）
.\scripts\restore.ps1 -BackupDir backups\20261230-182500 -Mode local -TargetDb aifrag -TargetStorageRoot backend\data\files -Force ...
```

* Bash 包装对应 `./scripts/restore.sh backups/<时间戳>`（同样读 `KB_RESTORE_MODE`、`KB_DB_*`、`KB_PG_BIN`；参数见 `node scripts/restore.mjs --help`）。若 PowerShell 执行策略拦截，使用上面的 `powershell -NoProfile -ExecutionPolicy Bypass -File ...`，或直接 `node scripts/backup.mjs` / `node scripts/restore.mjs`。
* **Docker 模式是原地恢复**：写入 Compose 的 `aifrag` 库并覆盖 `KB_STORAGE_ROOT`，执行前必须停止后端与其他写入连接。
* 本机（无 Docker）已实际完成 local 模式演练：干净备份 4 用户/4 知识库/36 文档/248 切片/244 会话/488 消息 + 182 个文件 → 恢复到新库 `aifrag_restore_drill` 与新目录；校验和、行数/指纹、`vector 0.8.7`/`pg_trgm 1.6`、HNSW 有效性、124 个子切片的 1024 维向量、36 篇 active 文档文件 MD5 全部通过；随后用恢复库/恢复文件启动后端，登录、知识库/文档/历史消息/引用读取与 `/api/eval/retrieve`（Q52 的 F47 命中第 1）均通过。PowerShell 与 Bash 包装都已跑通。
* 演练还验证了校验能发现真实漂移：首次恢复时行数/指纹一致，但有 4 篇 active 文档的文件来自此前已清理的另一 `KB_STORAGE_ROOT`，报告给出 `missing=4` 并判失败；清理这 2 个压力测试遗留用户后重新备份恢复通过。
* 未在本机执行：Docker 模式、local 模式原地覆盖恢复（`--force`）。首次在 Docker/生产环境使用前请同样演练并查看 `restore-report.json`。数据库与文件不是同一事务快照，建议停写/停后端后备份；`.env` / `application-local.yml` / JWT 密钥不包含在备份内。
* 详细记录与数据：[docs/backup-restore-drill.md](docs/backup-restore-drill.md)。

## 已知限制与可后置扩展

* 文档解析已支持 UTF-8 的 Markdown/TXT、文本型 PDF（Apache PDFBox，按页生成 `第 N 页` 路径，默认上限 500 页 `KB_MAX_PDF_PAGES`，加密或纯图片扫描件会明确报错）与 Word `.docx`（Apache POI，保留 Word 标题层级与表格内容）；纯图片扫描件 PDF OCR 与旧版二进制 `.doc` 仍可后置扩展。
* 配合 `KB_STORAGE_TYPE=s3`、固定 `KB_JWT_SECRET`、`KB_STARTUP_FAIL_GENERATING=false` 与内置的 Redis 分布式锁 / Pub-Sub 跨实例 SSE 取消，后端已支持多副本无状态水平扩展；文档解析投递目前使用进程内线程池 + 数据库恢复扫描兜底（尚未替换为独立 MQ/Redis Streams）。
* 无真实 Tokenizer，`TokenEstimator` 是近似口径（CJK 1/字、非 CJK 约 4 字符/token）；接入真实 tokenizer 后预算会更准确。
* 本机真实 Reranker（FastEmbed ONNX `BAAI/bge-reranker-v2-m3-int8`）已接入并完成 60 题三组对照：`rerankApplied=true`，但在这批合成样本上 Recall@5/拒答/引用指标未提升、延迟增加约 1s；是否在真实知识库启用 Rerank 应基于真实数据重评。远端服务可按同一协议配置。
* `pg_trgm` 关键词分支与向量检索在小样本上未见额外召回增益（见下节）；是否保留/调参应以你的数据评测为准，默认配置保留该分支且可关闭。
* 本机 Compose 未实际执行（Docker 不可用）；在 Docker 环境首次启动时务必核验 `pgvector/pgvector:pg16` 镜像内扩展版本 ≥ 0.8.0。低于 0.8.0 时后端会跳过 `hnsw.iterative_scan` 并记录警告，过滤条件下的 HNSW 召回可能下降。
* 本次集成测试使用本机 PostgreSQL 16.2 与从 v0.8.7 源码编译的 pgvector、pg_trgm 1.6；代码与 SQL 不绑定该安装方式，Compose 使用官方镜像即可。
* 后端进程被强制终止/崩溃时，正在流式生成的内存中半截回答会丢失；重启后该消息被标记为 `failed`（`errorMsg=服务重启，生成已中断`），已落库的引用保留，内容为空。只有用户取消或客户端断开才会把 `cancelled` 半截内容落库。该行为已由 `scripts/restart-recovery.mjs` 真实 kill/重启验证（见「压力与崩溃恢复测试」）；如需崩溃也保留半截内容，需要额外做增量持久化。

## 换机快速启动清单（排除镜像/依赖下载时间）

1. 安装 JDK 21、Maven 3.9+、Node 20+（含 npm）、Docker Compose；准备 OpenAI 兼容的 chat 与 embedding 服务（或 Ollama 并拉取 `qwen3.5:9b`、`bge-m3`）。
2. 复制 `.env.example` 为 `.env`，按需修改密码；`docker compose up -d`，等待两个 healthcheck 通过。
3. 核验 pgvector 扩展版本 ≥ 0.8.0；`cd backend && mvn -DskipTests package && java -jar target/aifrag-backend-1.0.0.jar`。
4. `cd frontend && npm install && npm run dev`，打开 `http://127.0.0.1:5173`。
5. 可选：`node scripts/e2e-smoke.mjs`、`mvn verify`、`node eval/run.mjs --mode hybrid --full`（需 `KB_EVAL_ENABLED=true`）、`node scripts/stress.mjs`、`node scripts/restart-recovery.mjs`（见「压力与崩溃恢复测试」）。

必须设置/确认的环境变量：`DB_URL/DB_USERNAME/DB_PASSWORD`、`REDIS_HOST/REDIS_PORT/REDIS_PASSWORD`、`KB_JWT_SECRET`、`KB_CHAT_*`、`KB_EMBEDDING_*`（模型与 1024 维一致）；可选 `KB_STORAGE_ROOT`、检索/拒答阈值、Rerank 配置、`KB_EVAL_ENABLED`。默认值可直接对齐 Compose + 本机 Ollama。
