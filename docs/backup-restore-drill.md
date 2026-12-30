# 备份/恢复演练记录（2026-12-30，本机）

## 环境与范围

- Windows + Node v24.15.0；PostgreSQL 16.2（本机 pgserver 二进制，`127.0.0.1:55432`）+ pgvector 0.8.7 + pg_trgm 1.6。
- 源库 `aifrag`，上传目录 `D:\AIFRAG\backend\data\files`；备份时后端已停止。
- 本机没有 Docker，本次只执行了 **local 模式**。Docker Compose 模式（原地恢复）代码路径未在本机执行，见文末「未覆盖」。
- 脚本：核心 `scripts/backup.mjs`、`scripts/restore.mjs`；包装 `scripts/backup.ps1`、`scripts/restore.ps1`、`scripts/backup.sh`、`scripts/restore.sh`。Bash 包装也在 Git Bash 下用同一数据做了备份+恢复（因 GNU tar 盘符问题顺带修复：Windows 下固定使用 `C:\Windows\System32\tar.exe`）。
- 备份目录与临时库均在 `.gitignore` 的 `backups/` 或本机临时库中，不进入 git；本文件记录证据。

## 1. 备份（干净数据）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\backup.ps1 `
  -Mode local -OutDir backups\drill-20261230-clean `
  -PgBin "D:\AIFRAG\.tools\venv\lib\site-packages\pgserver\pginstall\bin" `
  -DbHost 127.0.0.1 -DbPort 55432 -DbName aifrag -DbUser postgres `
  -StorageRoot "D:\AIFRAG\backend\data\files"
```

产物（`backups\drill-20261230-clean\`）：

| 文件 | 大小 | SHA-256（前 16 位） | 说明 |
| :--- | ---: | :--- | :--- |
| `aifrag.dump` | 765,527 B | `93e288038b9fc34a` | PostgreSQL custom format |
| `files.tar.gz` | 13,749 B | `5234002deec02f54` | 182 个文件，127,505 B |
| `manifest.json` | — | — | 校验和、行数、逐表指纹、扩展/数据库元数据 |

备份时行数：`sys_user=4`、`kb_space=4`、`kb_document=36`、`kb_document_chunk=248`、`chat_session=244`、`chat_message=488`（含软删行）。

## 2. 第一次恢复：校验发现源数据漂移

第一次备份（`backups\drill-20261230-drift\`，6 用户/6 知识库/40 文档/264 切片）按默认安全目标恢复到新库 `aifrag_restored` + 备份目录下 `restored-files`：

- `aifrag.dump` / `files.tar.gz` SHA-256、6 张表行数、逐表逻辑指纹、扩展版本、HNSW 索引、子切片向量：**全部通过**。
- 文件校验：`activeDocs=40, checked=36, missing=4, md5Mismatch=0` → **判定失败**。

缺失的 4 个文件都来自 2 个此前压力测试遗留用户（`stress_my9x95ef`、`stress_my9xz0b1`）的知识库：

```text
kb-2138202851275403265/7c0af40f1a14470da6d604d8c6fa2025.md
kb-2138202851275403265/143cb69ba9374f29ba3a88158e8beb2a.md
kb-2138207908444205058/728c7ac9a0b34bf0ba555faf0c108af2.md
kb-2138207908444205058/85079c9e56b64afa839d41ebe468f4dc.md
```

原因：这两个测试用户由早先压力测试写入 `aifrag` 库，但当时使用过另一个 `KB_STORAGE_ROOT`（`backend/data/stress-files`），该目录后来被清理；主库里仍留着这 2 个用户的 4 篇 active 文档。也就是说**源数据本身不一致，不是备份/恢复脚本错误**；校验按设计把「数据库有记录但文件缺失」报了出来。该失败报告保留在 `backups\drill-20261230-drift\restore-report.json`（本机，未入库）。

处理：从 `aifrag` 库清理这 2 个测试用户及其知识库、文档、切片、会话、消息（均为压力测试产物），然后重新备份，得到第 1 节的干净备份。

## 3. 干净备份的恢复与校验

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\restore.ps1 `
  -BackupDir backups\drill-20261230-clean -Mode local -TargetDb aifrag_restore_drill `
  -PgBin "D:\AIFRAG\.tools\venv\lib\site-packages\pgserver\pginstall\bin" `
  -DbHost 127.0.0.1 -DbPort 55432 -DbUser postgres
```

默认目标：新库 `aifrag_restore_drill`（等价于 `<源库>_restored`，本次显式指定）+ 备份目录下 `restored-files`；未触碰线上库与线上上传目录。

恢复结果（`backups\drill-20261230-clean\restore-report.json`）：

- checksums：`aifrag.dump`、`files.tar.gz` 均匹配 `manifest.json`。
- 6 张表：行数全部一致，逐表逻辑指纹全部一致。
- 扩展：`vector=0.8.7`、`pg_trgm=1.6`，与源一致。
- 不变量：`childChunks=124`、`nullChildEmbeddings=0`、`hnswIndexCount=1`、`hnswValid=true`、`sampleVectorDims=1024`。
- 文件：归档 182 个文件 = manifest 182；36 篇 active 文档全部检查，`missing=0`、`md5Mismatch=0`。
- 结论：`RESTORE VERIFICATION PASSED`。

## 4. 恢复后可用性验证

1. 把后端指向恢复副本启动：`DB_URL=jdbc:postgresql://127.0.0.1:55432/aifrag_restore_drill`、`KB_STORAGE_ROOT=...\backups\drill-20261230-clean\restored-files`、`KB_EVAL_ENABLED=true`，`/actuator/health` 为 UP，启动日志无 recovery 补偿动作（恢复库中 pending/parsing/failed 文档均为 0，generating 消息为 0）。
2. SQL 向量检索自检：取任一子切片 embedding 做余弦最近邻，自身距离为 `0.000000`；`vector_dims(embedding)=1024`。
3. API（用恢复库中的评测用户登录）：知识库 1 个、文档 9 篇（各 `parseStatus=2`，切片数正常）；为验证恢复的历史与引用，在**恢复副本**中把 2 个原本软删的会话恢复为可见后，`GET /api/chat/sessions/{id}/messages` 返回 4 条 `success` 消息、4 条引用。
4. `POST /api/eval/retrieve`（`mode=hybrid`，问题“重新解析文档使用哪个接口？”）：HTTP 200，未拒答，`citations=4`，期望标记 **F47 在 top5 中排第 1**，耗时约 323 ms（`bge-m3` 已预热）。

说明：第 3、4 步会修改恢复副本（软删会话标记、检索本身只读），仅影响临时库 `aifrag_restore_drill`，不影响备份文件与已生成的 `restore-report.json`。

## 5. 结论与未覆盖

- **已实际验证**：local 模式备份 → 恢复 → 校验 → 启动后端读取与检索；PowerShell 与 Bash 包装均通过。校验能从「行数/指纹一致但文件缺失」中识别出数据漂移并判失败。负向校验：把 `aifrag.dump` 篡改 1 个字节后，`restore.mjs` 在恢复前以 SHA-256 mismatch 拒绝执行。
- **未在本机验证**：Docker Compose 模式（无 Docker）、local 模式原地覆盖恢复（需 `--force`）。首次在 Docker/生产环境使用前请按同样步骤演练一次，并检查 `restore-report.json`。
- **一致性边界**：数据库 dump 与文件 tar 不是同一事务快照；本次在后端停止时备份。若运行中备份，可能出现数据库与文件轻微不一致（脚本只能发现 active 文档文件缺失/内容 MD5 不符，发现不了文件多出）。生产建议停写窗口备份。
- `.env`、`KB_JWT_SECRET`、数据库密码不在备份内，需单独保管。
- 演练后保留：`backups\drill-20261230-clean\`（备份+恢复报告+恢复文件）、`backups\drill-20261230-drift\`（首次漂移报告）；临时库 `aifrag_restore_drill` 与本机其他测试库可按需保留/删除。
