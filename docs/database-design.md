# 首轮数据库设计

设计基线日期：2026 年 10 月 27 日；执行更新于 10 月 28 日。V1 创建五张基础表，V2 新增五张课件/阅读表，V3 新增三张重点/AI 表，V4 增加关联排序，V5 新增 chat_sessions 与 chat_turns；当前共 15 张业务表，另有 Flyway 历史表。本机 MySQL 8.0.26 已执行迁移和集成测试，8.4 尚未实测，见[阅读答疑记录](records/reader-ai-20261028.md)。

实际精简差异：file_assets 通过 material_id 获取归属，status 使用 READY/RETIRED/DELETED；课件以 original_asset_id/pdf_asset_id 引用资产。material_stages 主键为 `(material_id,stage)`；reading_progress 主键为 `(owner_id,material_id)`，owner_id 指向 app_users。slides 的 source_slide_id 为 PPT 内部数字标识，另以 UUID id 对外引用。重点引用页面保留最小来源壳；答疑通过 JSON 来源快照保留历史，不新增页面外键。准确列、索引和约束以 V1–V5 迁移为准；笔记与习题仍须补充删除一致性。

2026年11月3日范围同步：V5阅读文字/图片答疑与历史归入Sprint 1，功能基线v0.4.0、实际业务表15张；笔记与题库归Sprint 2。见[范围调整记录](records/sprint1-scope-adjustment-20261103.md)，不改变原迁移或执行日期。

### V5 阅读答疑的实际结构

- `chat_sessions`：id、course_id、material_id、title、created_at、updated_at，外键引用课程与课件，按课程/课件与更新时间索引。归属通过课程检查，不接受客户端指定 owner。
- `chat_turns`：id、session_id、sequence_no、question、context_snapshot、history_snapshot、status、last_job_id、answer、error_code/error_message、创建/更新时间；同段对话序号唯一。状态为 QUEUED/RUNNING/SUCCEEDED/FAILED/CANCELLED。
- `context_snapshot` 固定来源标识、原页号、课件名、文字修订、最多 12000 UTF-16 字符正文和可选预览资产标识；不保存图片 Base64。`history_snapshot` 固定最近至多 4 轮成功对话的有限文本。
- `answer` 保存 explanation/supplement/limitations/citations。多个不同的连续引文可引用同一页，完全重复引用拒绝；文字证据可逐字核对，图像证据须对照原图。
- async_jobs 新增 READER_CHAT 类型，每任务最多一次 HTTP 尝试。ai_calls.scene 为 READER_CHAT，与 FOCUS_LOCATE 共用北京时间每日额度；失败/未知尝试保留计数，课程删除不退还额度。
- 删除课件立即停止回答，保留问题、已完成回答和来源摘要；清空 context_snapshot 中正文和 history_snapshot 副本。课程清理先删除 chat_turns，再删除 chat_sessions；AI 审计仅保留技术元数据。

## 1 命名和通用约定

- 使用 MySQL 8.4、InnoDB、utf8mb4。业务主键使用后端生成的 UUID，SQL 类型为 `CHAR(36)`，标识列使用相同的字符集与二进制比较规则。
- 所有表有 `created_at`，可修改实体另有 `updated_at`；时间用 UTC `DATETIME(3)`，API 输出带 `Z` 的 ISO 8601 字符串。
- `row_version BIGINT` 用于乐观锁，更新携带 expectedVersion，服务端按当前版本条件更新，成功加一。业务来源修订与行版本分别维护。
- 枚举用受限字符串和迁移约束表示，不用多个互相矛盾的布尔字段；JSON 只保存任务参数、快照等非主要查询结构。
- 归属链为用户 → 课程 → 课件或重点。冗余 owner_id 仅用于任务领取或查询，写入时与课程核对，不接受客户端指定。
- 业务外键默认 RESTRICT。程序负责显式删除顺序和外部文件清理，不用数据库级联代替生命周期逻辑；约束行为依据[MySQL 外键说明](https://dev.mysql.com/doc/refman/8.4/en/create-table-foreign-keys.html)实现。

## 2 关系概览

```mermaid
erDiagram
    app_users ||--o{ courses : owns
    courses ||--o{ materials : contains
    courses ||--o{ file_assets : contains
    courses ||--o{ focus_items : contains
    materials ||--o{ slides : contains
    materials ||--o{ material_stages : tracks
    app_users ||--o{ reading_progress : records
    materials ||--o{ reading_progress : resumes
    focus_items ||--o{ focus_slide_links : links
    slides ||--o{ focus_slide_links : referenced
    courses ||--o{ async_jobs : schedules
    async_jobs ||--o{ job_attempts : attempts
    async_jobs o|--o{ ai_calls : uses
    app_users ||--o{ idempotency_requests : deduplicates
```

图中省略资产到原件、预览和缩略图的多条引用，具体字段如下。任务 target_id 和幂等 resource_id 为多态业务标识，不创建指向多张表的伪外键；通过服务层校验存在性和归属。

## 3 用户和课程

### app_users

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id | CHAR(36)，主键 | 用户标识 |
| username | VARCHAR(32)，非空 | 用户输入的账号显示形式 |
| username_norm | VARCHAR(32)，非空、唯一 | 规范化账号，首期 ASCII 字母数字及下划线，忽略大小写 |
| password_hash | VARCHAR(255)，非空 | 带算法标识的单向哈希，不存密码原文 |
| display_name | VARCHAR(50)，非空 | 初值可为用户名 |
| status | VARCHAR(16)，非空 | ACTIVE 或 DISABLED |
| row_version | BIGINT，非空 | 行版本 |

账号长度设计为 3 至 32。密码计划为 8 至 64 个字符，初始化时按选定编码器再施加字节边界并同步前端提示；本次不承诺可接受所有超长 Unicode 输入。

### courses

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、owner_id | CHAR(36)，主键及用户外键 | 课程与所有者 |
| name | VARCHAR(100)，非空 | 去除首尾空白后 1 至 100 字符；不要求同名唯一 |
| remark | VARCHAR(1000)，可空 | 课程备注 |
| status | VARCHAR(16)，非空 | ACTIVE、DELETING、DELETED |
| lifecycle_version | BIGINT，非空 | 删除时递增，阻止旧任务发布 |
| row_version | BIGINT，非空 | 元数据编辑版本 |
| deleted_at | DATETIME(3)，可空 | 用户确认删除的时间 |

索引：`(owner_id, status, updated_at, id)`。首页按课程元数据 updated_at 倒序、id 倒序稳定排序，普通阅读不持续修改课程排序时间。

## 4 文件、课件与页面

### file_assets

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、course_id | CHAR(36)，主键及课程外键 | 资产与归属课程 |
| kind | VARCHAR(24)，非空 | ORIGINAL、CONVERTED_PDF、PAGE_IMAGE、THUMBNAIL |
| storage_key | VARCHAR(255)，非空、唯一 | 根目录内相对键，由系统生成，不是客户端路径 |
| original_name | VARCHAR(255)，可空 | 原文件显示名，下载时安全编码 |
| media_type | VARCHAR(100)，非空 | 经内容校验后确定的类型 |
| size_bytes | BIGINT，非空 | 字节数，非负 |
| sha256 | CHAR(64)，非空 | 校验和，不作为跨用户去重和可见性依据 |
| status | VARCHAR(24)，非空 | READY、DELETE_PENDING、DELETED |
| deleted_at | DATETIME(3)，可空 | 逻辑删除时间 |

索引：`(course_id, status)`。文件先在任务或上传临时目录完整生成，再登记 READY；不存在“数据库说文件成功、实际还在写”的公开资产。未登记残留由孤立文件清理处理。

### materials

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、course_id | CHAR(36)，主键及课程外键 | 课件与课程 |
| original_asset_id | CHAR(36)，资产外键，可空 | ACTIVE 时必须有原件；清理后置空 |
| display_name | VARCHAR(255)，非空 | 课件显示名，初值为原文件名 |
| status | VARCHAR(16)，非空 | ACTIVE、DELETING、DELETED |
| content_version | INT，非空 | 原件内容版本，首期固定为 1，不支持原地换文件 |
| lifecycle_version | BIGINT，非空 | 删除时递增 |
| slide_count | INT，可空 | 真实 PPT 页数，提取前未知，已知时大于 0 |
| mapping_status | VARCHAR(16)，非空 | PENDING、VERIFIED、FAILED，表示当前对外可用预览的映射；无可用结果时表示首次映射状态 |
| converted_pdf_asset_id | CHAR(36)，资产外键，可空 | 最近成功且可用的转换 PDF |
| row_version、deleted_at | 行版本、时间 | 编辑与删除控制 |

索引：`(course_id, status, created_at, id)`。课件列表进度从阶段表聚合，不能只靠一个 processing 布尔值表示全部能力。新预览尝试失败不抹去旧预览的 VERIFIED 映射，失败原因记录在阶段与执行尝试中；没有旧成功结果时才将映射标记 FAILED。

### slides

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、material_id | CHAR(36)，主键及课件外键 | 稳定页面标识 |
| page_no | INT，非空 | 原始 PPT 页序，从 1 开始 |
| is_hidden | BOOLEAN，非空 | 记录原始隐藏属性，不因此重新编号 |
| title | VARCHAR(255)，可空 | 提取标题，不能保证每页都有 |
| text_content | LONGTEXT，可空 | 本页提取文字，无文字用空串，尚未提取才是 NULL |
| text_revision | INT，可空 | 本页已发布文本修订 |
| preview_asset_id、thumbnail_asset_id | CHAR(36)，资产外键，可空 | 已发布的图片与缩略图 |
| pdf_page_no | INT，可空 | 经核对的 PDF 页号，不能替代 page_no |
| deleted_at | DATETIME(3)，可空 | 原课件删除后标记 |

唯一键：`(material_id, page_no)`。重试按此键更新，不能重新生成 slideId 导致关联失效。首期文字与预览均以整阶段发布，暂存结果不通过此表对用户公开。

### material_stages

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、material_id | CHAR(36)，主键及课件外键 | 阶段记录 |
| stage | VARCHAR(24)，非空 | TEXT、PREVIEW、INDEX、QUESTION_GENERATION |
| status | VARCHAR(24)，非空 | NOT_STARTED、QUEUED、RUNNING、SUCCEEDED、FAILED、CANCELLED、NOT_APPLICABLE |
| requested_revision | INT，非空 | 最新请求修订，创建或重试时递增 |
| published_revision | INT，可空 | 最近完整成功发布的修订，没有成功结果则为空 |
| input_text_revision | INT，可空 | INDEX 或出题所用的文本修订 |
| last_job_id | CHAR(36)，任务外键，可空 | 最近任务 |
| error_code、error_message | VARCHAR(64)、VARCHAR(500)，可空 | 可向用户展示的安全错误 |
| updated_at | DATETIME(3)，非空 | 最近阶段状态变更 |

唯一键：`(material_id, stage)`。首轮出题阶段为 NOT_APPLICABLE，前端显示未提供此能力，不能显示为出题成功。重试失败时保留同一原件的旧成功结果，API 分别返回 status 和 available；索引只有基于当前已发布文字才可用。

### reading_progress

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、user_id、material_id | CHAR(36)，主键及外键 | 阅读位置归属 |
| last_page_no | INT，非空 | 有效的原始页码 |
| updated_at | DATETIME(3)，非空 | 服务端最后接收时间 |

唯一键：`(user_id, material_id)`。查询与写入均验证该用户拥有课程；多端以最后一次服务端成功保存为准。首期不合并多端阅读事件，不据此计算重点掌握。

## 5 重点与页面关联

### focus_items

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、course_id | CHAR(36)，主键及课程外键 | 重点与课程 |
| content | VARCHAR(2000)，非空 | 去除首尾空白后的重点文本 |
| original_input | TEXT，可空 | 多条拆分时的原始输入，按课程权限保护 |
| content_revision | INT，非空 | 仅正文或影响定位的内容变化时递增 |
| mastery_status | VARCHAR(24)，非空 | NOT_STARTED、IN_PROGRESS、UNFAMILIAR、MASTERED |
| match_status | VARCHAR(24)，非空 | NEVER、RUNNING、MATCHED、NO_MATCH、NEEDS_REVIEW、FAILED |
| last_locate_job_id | CHAR(36)，任务外键，可空 | 最近定位任务 |
| row_version | BIGINT，非空 | 所有编辑的并发控制版本 |
| deleted_at | DATETIME(3)，可空 | 删除后业务不可见，保留后续来源摘要能力 |

索引：`(course_id, deleted_at, created_at, id)`。改变掌握状态不增加 content_revision；改正文将 match_status 置为 NEEDS_REVIEW，并使旧任务失去发布资格。MATCHED 表示有候选或有效关联，不表示学生已掌握。

### focus_slide_links

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、focus_id、slide_id | CHAR(36)，主键及外键 | 一个重点与一页的关联 |
| origin | VARCHAR(16)，非空 | AUTO 或 MANUAL |
| decision | VARCHAR(16)，非空 | CANDIDATE、CONFIRMED、REJECTED |
| matched_focus_revision | INT，非空 | 该关联对应的重点正文修订 |
| locate_job_id | CHAR(36)，任务外键，可空 | 自动候选来自哪次任务 |
| evidence_text | VARCHAR(1000)，可空 | 裁剪后的来源片段 |
| reason | VARCHAR(500)，可空 | 匹配依据或人工说明，不是可信度百分比 |
| source_snapshot | JSON，非空 | 课件名、原页码、标题等必要摘要 |
| row_version | BIGINT，非空 | 关联修改版本 |

唯一键：`(focus_id, slide_id)`；索引：`(focus_id, decision)`、`(slide_id)`。必须在同一用户同一课程内关联。新的自动定位只刷新未受人工干预的候选，不覆盖 CONFIRMED、REJECTED 或 MANUAL。正文修订不一致时返回 needsReview，学生可重新确认或排除。

## 6 任务、调用与幂等

### async_jobs

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、owner_id、course_id | CHAR(36)，主键及外键 | 任务归属 |
| type | VARCHAR(32)，非空 | TEXT_EXTRACT、PREVIEW_RENDER、INDEX_BUILD、FOCUS_LOCATE、MATERIAL_PURGE、COURSE_PURGE |
| target_id、dedup_key | CHAR(36)、VARCHAR(191)，非空 | 目标与唯一业务任务键 |
| input_snapshot | JSON，非空 | 来源版本、阶段修订、课程和课件生命周期；不含 Key |
| status | VARCHAR(24)，非空 | QUEUED、RUNNING、SUCCEEDED、FAILED、CANCELLED |
| attempt_count、max_attempts | INT，非空 | 当前尝试数与上限，初值上限 3 |
| run_after | DATETIME(3)，非空 | 最早可领取时间，含退避 |
| lease_token | CHAR(36)，可空 | 当前领取令牌，用于发布防护 |
| lease_until、heartbeat_at | DATETIME(3)，可空 | 租约及心跳 |
| progress_done、progress_total | INT，可空 | 已知单位计数，未知不假报百分比 |
| result_summary | JSON，可空 | 安全结果摘要，不存大段完整课件 |
| error_code、error_message | 安全错误字段，可空 | 本次最终错误 |

唯一键：`dedup_key`；领取索引：`(status, run_after, created_at)`。任务键包含目标、类型、内容版本或阶段修订。重试创建新的请求修订与任务键；同一请求键不重复建任务。发布前核对 requested_revision，旧任务不得覆盖新任务。

### job_attempts

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、job_id | CHAR(36)，主键及任务外键 | 一次实际执行 |
| attempt_no | INT，非空 | 第几次尝试 |
| lease_token | CHAR(36)，非空 | 对应租约 |
| started_at、finished_at | DATETIME(3)，后者可空 | 实际时间 |
| outcome | VARCHAR(24)，非空 | RUNNING、SUCCEEDED、FAILED、LEASE_LOST、CANCELLED |
| error_code、safe_log_summary | 安全错误与摘要，可空 | 诊断数据，不含凭据或完整正文 |

唯一键：`(job_id, attempt_no)`。旧工作者即使晚返回也只能记录自身尝试失败，不能把新工作者的任务状态改回去。

### ai_calls

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、owner_id、course_id | CHAR(36)，主键及外键 | 调用及所属范围 |
| job_id | CHAR(36)，任务外键，可空 | 同步拆分预览时可为空 |
| scene、model、prompt_version | VARCHAR(32)、VARCHAR(100)、VARCHAR(32) | 场景、实际模型和提示词版本 |
| request_fingerprint | CHAR(64)，非空 | 对必要输入计算摘要，不保存密钥 |
| quota_date | DATE，非空 | 按 Asia/Shanghai 归属的每日调用配额日期 |
| status | VARCHAR(24)，非空 | RESERVED、SENDING、SUCCEEDED、FAILED、UNKNOWN |
| input_tokens、output_tokens | BIGINT，可空 | 服务商实际返回的用量，未知是 NULL，不写 0 |
| duration_ms、provider_request_id | BIGINT、VARCHAR(255)，可空 | 耗时和可获得的服务商追踪号 |
| error_code | VARCHAR(64)，可空 | 外部错误映射 |

索引：`(owner_id, quota_date, status)`。配额预占采用短事务锁定该用户行后计数和登记，防止并发绕过限制；首期按本日所有已登记调用尝试计入次数限制，包括失败和 UNKNOWN，避免超时后无限重试。尚无配置额度时不实际发起付费调用。预算金额和计费核算留待具体预算确定。

### idempotency_requests

| 字段 | 类型与约束 | 含义 |
| --- | --- | --- |
| id、owner_id | CHAR(36)，主键及用户外键 | 已登录写请求的幂等记录 |
| operation、resource_id | VARCHAR(64)、CHAR(36)，非空 | 操作与作用范围，创建课程使用当前用户标识作为范围 |
| request_key | VARCHAR(128)，非空 | 客户端生成的 Idempotency-Key |
| request_hash | CHAR(64)，非空 | 规范化请求摘要；上传包含文件校验和 |
| status | VARCHAR(16)，非空 | PROCESSING、COMPLETED |
| response_status、response_body | INT、JSON，可空 | 可安全重放的结果，排除凭据 |
| resource_ids | JSON，可空 | 已创建的业务与任务标识，便于失败恢复 |
| expires_at | DATETIME(3)，非空 | 初值保留至少 24 小时，删除与清理另行覆盖 |

唯一键：`(owner_id, operation, resource_id, request_key)`。相同键不同请求体返回 409；进行中重复请求返回明确处理中状态，不额外触发付费工作。过期 PROCESSING 不能直接当作新请求：先按资源标识对账再完成或清理。

## 7 核心事务

| 操作 | 短事务内的原子变化 | 事务外工作 |
| --- | --- | --- |
| 创建课程与重点 | 归属检查、幂等键、实体和响应结果 | 输入展示 |
| 上传登记 | 原件资产、课件、阶段行、初始任务和幂等结果 | 校验、临时写盘、最终移动及失败补偿 |
| 阶段发布 | 检查租约和生命周期，更新稳定页面、阶段修订及下一任务 | POI、转换、渲染和索引写入 |
| 定位发布 | 校验重点正文修订，只更新允许替换的候选，更新 match_status | 检索和外部 AI 调用 |
| 课程或课件删除 | 生命周期递增、禁止业务访问、取消普通任务、登记清理任务 | 删除文件、清理索引和后续物理清理 |

发布事务按课程 → 课件或重点 → 阶段的顺序获取必要锁，删除采用同一顺序。允许持续重试的请求不能长时间占据数据库事务。Lucene、文件系统和 MySQL 不是跨介质原子事务，依靠版本检查、可重建索引和清理对账处理崩溃窗口。

## 8 删除与恢复

### 删除课件

先把课件标记 DELETING、递增 lifecycle_version，拒绝新访问和普通任务发布。取消关联处理中任务，预览与原件资产标为 DELETE_PENDING。清理索引后删除原件、PDF 和页面图片，清空页面正文及资产引用，保留课件和页面最小来源壳、已有关联摘要，最终标为 DELETED。

课程重点保留，删除课件涉及的候选标识为来源不可用；首期通过联查课件状态计算，不再伪装成有效匹配。阅读位置可以清理。后续笔记、题目和作答按相同来源摘要契约保留。

### 删除课程

用户确认后课程进入 DELETING，所有学习数据立即对业务不可见。清理任务独立获得维护权限，按依赖顺序删除本课程学习记录、正文、文件和索引；不能因“普通任务必须课程 ACTIVE”的规则把清理任务也阻断。

最终仅保留阻止旧任务回写所需的课程技术墓碑及脱敏的最小任务审计，课程名和备注清空或替换为删除标记，不保留题目、笔记等学习内容。幂等响应一并清理，不能重放出已删数据。没有恢复入口；物理清理失败继续维护重试，用户访问仍被拒绝。

## 9 分阶段迁移和后续扩展

v0.4.3 追加 V6（不修改 V1—V5）：`material_summaries` 存当前版本指针及乐观锁；`material_summary_versions` 存 AI/USER 不可变版本、状态、来源页快照/指纹及 Markdown；`material_summary_parts` 存 PART/FINAL 输入、输出、最后任务及进度。版本号在课件内唯一，分段位置在版本内唯一。当前版本指针不设循环外键，由采用/发布事务验证同课件和成功状态。

`chat_turns.summary_snapshot` 保存发送时版本、来源、全文与当时过期标记；对外只返回版本元信息。每步复用 async_jobs/job_attempts，AI 审计按 SUMMARY_PART/SUMMARY_FINAL 分场景，额度与现有功能共用。删除课件先取消/封禁发布，再清除分段→版本→当前指针及对话快照正文；保留已完成回答和必要版本来源说明。删除课程清理所有摘要和对话。V1—V6 当前共 18 张业务表（不含 Flyway 技术表），原 Sprint 1 V1—V5 的 15 张统计仍保留。详见[摘要设计](material-summary.md)。

v0.3.0 已实现用户、课程、课件、资产、页面、阶段、阅读位置、重点、重点页面关联、AI 调用审计、任务尝试和幂等存储。V3 新增重点和审计表及索引输入修订、页面删除时间；V4 增加匹配顺序。重点内容/掌握状态与匹配进度分别存储，ai_calls 对 job_id/scene 唯一并按 owner_id/quota_date 统计额度。连接使用 READ COMMITTED，配合课程优先锁和乐观版本读取最新已提交状态。

删除立即拒绝访问并取消处理，清理原件/预览/索引/阅读位置与页面正文。被重点引用的页面保留最小墓碑；课件来源摘要保留在关联中。课程清理删除重点与关联；AI 用量审计仅保留技术标识和实际用量，不因删除课程返还额度。幂等结果中的重点只存 ID，不能重放出已删正文。笔记及题库尚未实现。迁移只前进，已合并迁移使用新迁移修正，不能假定规划中的全部约束已经执行。

Sprint 1已含V5的chat_sessions、chat_turns与JSON来源快照，其实际结构及删除规则见本文开头。Sprint 2再设计notes与来源关联、questions与不可变版本、练习及作答快照、错题与收藏。它们复用课程和稳定slideId，三种题源共用题库；历史作答保存当时版本，不能只指向可变题干。

### Sprint 2 已实现的题库结构（V12）

`questions` 保存课程、题型、来源标识、重点或上传文件出处、当前版本和删除状态。`question_versions` 以题目 ID 与版本号为主键，保存当时的题干、选项、答案及解析。`question_pages` 记录来源 slideId、课件 ID、课件名与原始页码。清理课件或重点后仍可显示出处，读取时检查原页或重点能否打开。删除题目保留版本，清理整门课程时连同版本和出处一起清除。

### Sprint 2 单选练习（V13）

`practice_sessions` 保存课程、练习 UUID、筛选条件、抽题数量和起止时间。`practice_items` 以课程、练习和题序为主键，唯一关联本次抽到的一道题，通过复合外键固定其不可变版本。每行保存选项 ID、判分状态和提交时间。创建、提交和结束均在课程锁内完成；统计从题目的最终状态计算。课程清理先删除练习及作答，再删除题目版本。

### Sprint 2 简答练习（V14）

`practice_sessions.kind` 区分 SINGLE 和 SHORT，迁移后已有记录默认为 SINGLE。简答作答沿用练习题序和原题版本外键。`practice_items.answer_text` 保存学生输入，提交后冻结。`draft_version` 和 `draft_saved_at` 用于草稿并发校验和保存记录，`submitted_at` 记录提交或跳过时间。

查看答案后状态为 REVEALED，完成自评后为 RATED。`self_rating` 和 `rated_at` 仅在 RATED 状态有值。所有写操作持有课程锁，并在同一事务内检查练习状态、更新题目及判断是否结束。提前结束保留草稿与待评回答，随课程清理一并删除。

### 复习重点出题（PB11）

沿用 `async_jobs`，任务类型为 FOCUS_QUIZ，target_id 指向重点。输入快照记录所选题量以及重点版本和有效课件页内容的摘要指纹。结果记录实际入库数和少题说明。每批创建一条任务尝试，模型调用在 `ai_calls` 中分别记录首次请求和可选的格式修正请求。

题目继续使用 FOCUS 来源、稳定的批次与题序标识、固定版本和原页引用。发布时持课程锁，重新核对重点及页面指纹，检查重复题干，再与任务完成状态一起提交。失效、取消或超时的任务不能发布迟到结果。

### 课件自动出题（PB12）

沿用现有表。自动任务的 `async_jobs.dedup_key` 包含 MATERIAL_QUIZ、课件 ID、原件内容版本和方案版本 v1。手动补充批次有独立标识，通过请求幂等键及上次批次 ID 核对并发请求。阶段行保存当前 job_id 与最近一次有题入库的 published_revision。

`questions.origin=MATERIAL`，题目版本使用统一题库，`question_pages` 存储课件名、原页号及稳定页标识。作答时来源能否打开取决于当时的预览状态。发布题目、完成任务和更新阶段在同一事务提交。调用记录区分 MATERIAL_QUIZ 与 MATERIAL_QUIZ_REPAIR。

### 学生上传习题（PB13）

预览阶段只返回原文与候选题。确认导入复用幂等回执与现有题库表，同一课程下以导入批次 UUID 和批内序号生成稳定的 source_key。所有勾选题在一次事务中写入 questions 和 question_versions，任一题校验失败则整批回滚。题源标记 UPLOAD，file_name 和 file_position 保存原件名和服务端核对的位置，无答案以空串保存。原件及未提交的预览无需单独的持久化表。

### 错题索引（PB17，V15）

question_mistakes 以题目 ID 为主键，题目所属课程确定学生归属。wrong_count 累计单选判错与简答自评“不会”“部分掌握”的次数，last_wrong_at 用于排序，active 控制是否列入错题本。判分或自评成功时在同一事务更新索引，重放已提交的回答不重复计数。手动移出只更新 active。以后再次需要复习时重新启用该题并累计次数。

V15 从已有 practice_items 一次性汇总历史，练习题版本和成绩沿用原记录。practice_sessions.mistake_scope 记录创建范围以供重放核对，旧练习默认为空。题目软删除后保留索引与历史，清理课程并物理删除题目时索引随外键级联清除。

### 题目收藏（PB18，V16）

当前每门课程归属一个学生，每道题归属一门课程，questions.favorite 表示该生是否收藏该题。已有题目默认未收藏。显式设置此字段不修改题目版本、最后编辑时间、作答记录或 question_mistakes。来源、题目软删除和收藏状态分别处理。清理整门课程时，收藏随题目一并清除。

practice_sessions.favorites_only 固定本次抽题范围，既有练习默认 false。收藏状态变化后，已经开始的练习继续使用 practice_items 中的题号与版本。
