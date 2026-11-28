# 首轮接口契约

设计基线日期：2026 年 10 月 27 日；实现进度更新于 10 月 30 日。以下 31 个编号端点在 v0.3.0 已落地，另提供健康、清理及重点能力查询。API24 当前采用规则拆分预览，尚未调用 AI 拆分。实际响应及边界见[重点定位记录](records/focus-location-20261028.md)；v0.4.1 的 API06 搜索扩展见[界面优化记录](records/ui-round1-20261030.md)。

本轮增加 `GET /api/cleanup-jobs`，返回本人尚未完成或失败的清理任务（最多 20 条），以及 `POST /api/jobs/{id}/retries`，携带 Idempotency-Key，以 202 重试本人失败的 COURSE_PURGE/MATERIAL_PURGE。普通处理重试仍走 API15。

实际 DTO 以源码为准：CourseDTO 暂无 counts；上传 jobs 为 `{jobId,type}` 列表；删除与处理重试返回 `{id,status}`；MaterialDTO 的 `stages` 是 TEXT、PREVIEW、INDEX、QUESTION_GENERATION 的对象映射。阶段含 status、available、publishedRevision、requestedRevision、jobId、error；失败信息为安全的 code/message/retryable。canLocate 根据已发布索引、文字修订和索引文件可用性计算；新课件的 QUESTION_GENERATION 会在文字提取后自动排队，旧课件可为 NOT_APPLICABLE。SlideDTO 有 previewAvailable、previewUrl、thumbnailUrl，文字修订独立于预览修订。JobDTO 的 progress/error 可为空，清理重试不重置 attemptCount。

v0.3.0 增加 `GET /api/courses/{id}/focus-capabilities`，返回 aiAvailable、readyMaterials、totalMaterials、maxBatchSize。API28 接受可选 `useAi`（默认 false），返回 `{jobId,status}`，AI 故障不会自动重发，而在重点的 warnings 中明确说明关键词回退。重点 DTO 增加 method、warnings、errorCode、errorMessage；人工关联响应为 `{link,focusVersion}`，关联列表为 `{matchStatus,items,warnings,focusVersion}`。链接项包含 linkId、slideId、materialId/materialName、pageNo、title、origin、decision、needsReview、sourceAvailable、previewAvailable、evidenceText、reason、version；来源快照不可用时不提供可打开状态。

## 1 通用协议

v0.4.4 调整 AI 候选校验：每个返回项均须通过候选标识、连续原文及理由校验，同页多个合法项合并保留第一条；重复项含伪造引文仍整体拒绝。JSON接口不变，成功方法仍为 `AI_RERANK`，审计提示词版本 `focus-v2`，不自动重发。见[真实回归](records/full-regression-20261107.md)。

- 路径统一以 `/api` 开头；普通请求和响应为 UTF-8 JSON，上传为 multipart，文件内容使用对应媒体类型。
- ID 为 UUID 字符串，时间为 UTC ISO 8601；页面号从 1 开始。示例 ID 只是协议样例，不是实际数据。
- 列表使用 page、size，默认 1、20，size 最大 100；响应包含 items、page、size、total。排序字段由服务端白名单限定。
- 数据访问使用会话 Cookie，所有写请求携带 `/auth/csrf` 返回的头名与 token；不允许客户端指定 ownerId。
- 业务创建、批量保存、上传、定位、重试、拆分预览和删除使用 `Idempotency-Key`。登录、退出不依赖业务幂等表；PATCH 和关联 PUT 依赖版本检查，阅读位置 PUT 本身为覆盖式操作。
- 修改元数据携带 expectedVersion；旧版本返回 409 VERSION_CONFLICT，不覆盖更新。删除使用同名查询参数。关联更新分别检查重点和已有链接版本。
- 响应带 requestId 便于诊断；不返回文件系统路径、密钥、密码哈希或内部堆栈。受保护 JSON 和文件均使用 `Cache-Control: no-store`。

### 成功与失败格式

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "id": "32a423c9-2342-4d1a-8514-674188e3a061",
    "name": "软件过程",
    "version": 1
  },
  "requestId": "8e1d643a-f636-4cc5-a435-2273ee35d48b"
}
```

```json
{
  "code": "VALIDATION_FAILED",
  "message": "课程名称不能为空",
  "data": null,
  "details": [{"field": "name", "reason": "不能为空"}],
  "requestId": "d61f07d6-d2f9-4436-8cb9-e99630b7115e"
}
```

创建通常返回 201，后台任务返回 202 且 code 为 ACCEPTED，普通成功为 200，无内容成功为 204 且没有 JSON。安全过滤器的错误也转换为该错误格式，不能给前端返回登录 HTML。

### 幂等重放

同一用户、操作、资源和请求键的规范化请求摘要一致时，返回首次完成结果；相同键不同请求返回 409 IDEMPOTENCY_CONFLICT。原请求仍进行时返回 409 REQUEST_IN_PROGRESS，并提供受控重试提示。已知已创建任务的请求返回原 taskId，不再次调用外部服务。

处理重放前仍检查当前归属和删除状态，不能通过旧响应读回已删数据。删除操作的重复请求可返回原清理任务的安全状态。上传摘要包含文件 SHA256，文件输入仍需接受大小和内容校验。

## 2 接口清单

| 编号 | 方法与路径 | 用途与核心参数 | 成功响应 |
| --- | --- | --- | --- |
| API01 | GET `/api/auth/csrf` | 匿名或登录用户获取 CSRF token | 200，headerName、token |
| API02 | POST `/api/auth/register` | username、password、可选 displayName | 201，用户摘要；不自动登录 |
| API03 | POST `/api/auth/login` | username、password | 200，用户摘要并建立会话 |
| API04 | POST `/api/auth/logout` | 退出当前会话 | 204 |
| API05 | GET `/api/auth/me` | 当前登录身份 | 200，用户摘要；匿名 401 |
| API06 | GET `/api/courses` | page、size、可选 q（0–100 字符） | 200，按名称或备注匹配后的本人有效课程分页列表，total 为匹配总数 |
| API07 | POST `/api/courses` | name、可选 remark；幂等键 | 201，CourseDTO |
| API08 | GET `/api/courses/{courseId}` | 本人课程详情和当前已支持的计数 | 200，CourseDTO 与 counts |
| API09 | PATCH `/api/courses/{courseId}` | name 或 remark、expectedVersion | 200，最新 CourseDTO |
| API10 | DELETE `/api/courses/{courseId}` | expectedVersion 查询参数；幂等键 | 202，清理任务与不可再访问状态 |
| API11 | GET `/api/courses/{courseId}/materials` | page、size | 200，课件摘要与阶段分页 |
| API12 | POST `/api/courses/{courseId}/materials` | multipart 的 file；幂等键 | 202，materialId、初始任务和状态 URL |
| API13 | GET `/api/materials/{materialId}` | 课件元数据、阶段、能力与原件入口 | 200，MaterialDTO |
| API14 | DELETE `/api/materials/{materialId}` | expectedVersion 查询参数；幂等键 | 202，课件清理任务 |
| API15 | POST `/api/materials/{materialId}/processing-retries` | stage、expectedVersion；幂等键 | 202，新的任务或已存在活动任务 |
| API16 | GET `/api/materials/{materialId}/slides` | page、size，按原始 pageNo 升序 | 200，SlideSummaryDTO 分页 |
| API17 | GET `/api/slides/{slideId}` | 本人页面文字及预览入口 | 200，SlideDTO |
| API18 | GET `/api/assets/{assetId}/content` | 受控原件、PDF、图片或缩略图，disposition 可选 | 200，二进制内容 |
| API19 | GET `/api/materials/{materialId}/reading-progress` | 当前用户上次阅读位置 | 200，lastPageNo 可为 null |
| API20 | PUT `/api/materials/{materialId}/reading-progress` | lastPageNo | 200，已保存位置和时间 |
| API21 | GET `/api/courses/{courseId}/focuses` | page、size，可选 masteryStatus、matchStatus | 200，FocusDTO 分页 |
| API22 | POST `/api/courses/{courseId}/focuses` | content、可选 originalInput；幂等键 | 201，FocusDTO |
| API23 | POST `/api/courses/{courseId}/focuses/batch` | items、可选 originalInput；幂等键 | 201，全部已保存重点 |
| API24 | POST `/api/courses/{courseId}/focus-split-previews` | text；幂等键 | 200，拆分建议与 warnings，不写重点表 |
| API25 | GET `/api/focuses/{focusId}` | 重点正文、修订与掌握状态 | 200，FocusDTO |
| API26 | PATCH `/api/focuses/{focusId}` | content 或 masteryStatus、expectedVersion | 200，最新 FocusDTO |
| API27 | DELETE `/api/focuses/{focusId}` | expectedVersion 查询参数；幂等键 | 204，关联取消，后续历史不连带删除 |
| API28 | POST `/api/focuses/{focusId}/locate` | expectedVersion；幂等键 | 202，定位 jobId 和固定的 contentRevision |
| API29 | GET `/api/focuses/{focusId}/matches` | 默认返回未排除结果，可选 includeRejected | 200，matchStatus、items、warnings |
| API30 | PUT `/api/focuses/{focusId}/matches/{slideId}` | decision、expectedFocusVersion、已有链接的 expectedLinkVersion | 200，最新链接与重点版本 |
| API31 | GET `/api/jobs/{jobId}` | 当前用户任务的安全状态 | 200，JobDTO |

API01 至 API04 允许匿名进入安全处理链，但写请求仍需 CSRF；其余要求登录。所有路径中的资源均由服务端验证归属。API31 对已删课程仅允许所有者查询其清理任务的脱敏状态，普通历史任务不再可见。

## 3 数据对象

### CourseDTO 与 counts

CourseDTO 包含 id、name、remark、status、version、createdAt、updatedAt。课程处于 DELETING 或 DELETED 时普通详情和列表不再返回。

首轮 counts 仅返回已实现的 materialCount、focusCount、locatedFocusCount、masteredFocusCount。统计有效来源时排除已删除或需核对的链接；没有数据时计数为 0。尚未开发的练习统计不返回假 0 成绩，而是暂不暴露对应字段。

### MaterialDTO 与阶段

MaterialDTO 包含 id、courseId、displayName、sizeBytes、contentVersion、slideCount、version、mappingStatus、stages、capabilities、originalDownloadUrl 和时间。原文件名只用于展示，URL 由后端构造。

```json
{
  "id": "6e447424-4f1b-4413-9a03-756bd4414d84",
  "courseId": "32a423c9-2342-4d1a-8514-674188e3a061",
  "displayName": "敏捷过程.pptx",
  "contentVersion": 1,
  "slideCount": 145,
  "version": 1,
  "mappingStatus": "PENDING",
  "stages": {
    "TEXT": {"status": "SUCCEEDED", "available": true, "publishedRevision": 1},
    "PREVIEW": {"status": "RUNNING", "available": false, "publishedRevision": null},
    "INDEX": {"status": "SUCCEEDED", "available": true, "publishedRevision": 1},
    "QUESTION_GENERATION": {"status": "WAITING", "available": false, "publishedRevision": null}
  },
  "capabilities": {"canDownload": true, "canReadPreview": false, "canLocate": true}
}
```

该对象仅示例 text/index 已完成而 preview 尚未就绪的状态，不是实际 145 页课件已通过处理。完整阶段对象还含 jobId、requestedRevision、error 和可重试标记。

### SlideDTO

包含 id、materialId、pageNo、isHidden、title、text、textRevision、previewAvailable、previewUrl、thumbnailUrl。预览未发布时 URL 为 null；跳页仍使用原 pageNo，不将 PDF 页序当作原页号。

### FocusDTO 与匹配结果

FocusDTO 包含 id、courseId、content、originalInput、contentRevision、masteryStatus、matchStatus、version、lastLocateJobId 和时间。masteryStatus 与 matchStatus 的枚举以数据库设计为准。

匹配项包含 linkId、slideId、materialId、materialName、pageNo、origin、decision、matchedFocusRevision、needsReview、sourceAvailable、previewAvailable、evidenceText、reason、version。自动候选不伪装成人工确认，sourceAvailable=false 时不能继续访问来源。

### JobDTO

包含 id、type、status、targetId、attemptCount、maxAttempts、progress、resultSummary、error、createdAt 和 finishedAt。progress 只在已知工作单位时返回 done、total，未知时为 null。错误只返回安全 code、message、retryable；不提供内部路径和完整调用参数。

## 4 输入边界

| 输入 | 设计边界 |
| --- | --- |
| 账号 | 3 至 32 个 ASCII 字母、数字或下划线，规范化后唯一 |
| 显示名 | 1 至 50 字符 |
| 密码 | 8 至 64 字符，所选编码器的字节上限在实现时补充并前后端一致 |
| 课程名与备注 | 名称 trim 后 1 至 100 字符；备注最多 1000 字符 |
| 重点 | trim 后 1 至 2000 字符；批量最多 50 条，原始输入最多 10000 字符 |
| 拆分预览 | text 非空且最多 10000 字符；超出返回校验错误，不静默截掉重点 |
| 上传 | 首期 PPTX，单文件上限 20 MiB，即 20971520 字节；整体 multipart 上限留出协议开销 |
| 处理重试 | stage 仅支持 TEXT、PREVIEW、INDEX；源需 ACTIVE，且对应依赖已满足 |
| 关联操作 | decision 仅 CONFIRMED 或 REJECTED；新手动关联需同课程有效页面 |
| 阅读位置 | 必须在已知原始 slideCount 范围内，不提交未验证的页码 |

字符长度按 Unicode 码点口径，密码另做编码器字节校验；若数据库和前端计数实现不同必须在边界测试中校准。上传媒体类型和扩展名不替代内容校验。

## 5 关键请求示例

### 上传接受结果

API12 返回 202，其 data 结构为：

```json
{
  "materialId": "6e447424-4f1b-4413-9a03-756bd4414d84",
  "statusUrl": "/api/materials/6e447424-4f1b-4413-9a03-756bd4414d84",
  "jobs": [
    {"jobId": "db843377-1ddb-4585-acd2-602933dc6755", "type": "TEXT_EXTRACT"},
    {"jobId": "ea24ce4d-7f5d-479c-9794-af7bdeecb10c", "type": "PREVIEW_RENDER"}
  ]
}
```

前端初始每 2 秒查询状态，长时间未变化后退避，最大间隔建议 10 秒；切离页面停止轮询，重新进入从服务端恢复。GET 不创建或恢复任务。

### 保存重点与发起定位

API22 请求：

```json
{"content": "Scrum 的三个角色及其职责"}
```

API28 请求：

```json
{"expectedVersion": 1}
```

服务端固定当前 contentRevision、可检索范围及来源文字和索引修订，返回 jobId。相同正文已有活动定位任务时返回该任务，不排队运行多个同目标请求。定位成功后通过 API29 读取结果；定位返回 NO_MATCH 是业务结果，不作为系统异常。部分资料未就绪通过 warnings 说明，全部未就绪为 PROCESSING_NOT_READY，发布前来源修订变化为 SOURCE_CHANGED。

### 确认或手动关联

API30 请求：

```json
{
  "decision": "CONFIRMED",
  "expectedFocusVersion": 2,
  "expectedLinkVersion": 1
}
```

新手动链接的 expectedLinkVersion 为 null，由服务端设置 origin=MANUAL；已有链接保留实际来源。操作在一个事务中更新链接和重点版本，重新确认时记录当前正文修订。已删除来源不能确认，返回 SOURCE_UNAVAILABLE；排除已有候选不影响其他关联。

## 6 状态与错误

| HTTP | 业务码示例 | 前端行为 |
| --- | --- | --- |
| 400 | VALIDATION_FAILED、INVALID_PAGE | 显示字段或范围错误，保留输入 |
| 401 | UNAUTHENTICATED | 清理身份状态，引导登录，不自动重放付费请求 |
| 403 | CSRF_INVALID | 刷新 token，说明状态；只有确认请求未执行时才安全重试 |
| 404 | RESOURCE_NOT_FOUND | 不泄露资源是否属于他人，提示不可用 |
| 409 | VERSION_CONFLICT、IDEMPOTENCY_CONFLICT、REQUEST_IN_PROGRESS | 保留编辑，提示刷新或等待，不覆盖服务器版本 |
| 409 | PROCESSING_NOT_READY、SOURCE_UNAVAILABLE、SOURCE_CHANGED | 展示依赖或来源变化，不强行进入错误页面 |
| 413 | FILE_TOO_LARGE | 显示当前大小上限 |
| 415 | UNSUPPORTED_FILE_TYPE | 说明支持格式与转换建议 |
| 422 | INVALID_DOCUMENT、NO_EXTRACTABLE_TEXT | 说明文件内容问题；扫描件不伪称可识别 |
| 429 | AI_QUOTA_EXCEEDED、RATE_LIMITED | 显示受控重试提示，不循环调用 |
| 503 | AI_NOT_CONFIGURED、AI_UNAVAILABLE、STORAGE_UNAVAILABLE | 保留非相关功能，提示服务状态 |
| 504 | AI_TIMEOUT | 保留输入，状态不确定时先对账，避免重复收费 |

后台异常通常表现为 API31 返回 200 且任务 status=FAILED，error 内提供业务码；不是所有任务失败都让查询接口返回 500。失败阶段和已可用能力分别展示。

## 7 权限与删除竞态

列表按当前用户课程查询；对象接口重新检查所属课程。直接访问资产同时核验课程、引用该资产的课件状态及资产 READY 状态，不仅验证“知道 assetId”。

删除必须先有明确的前端确认，再提交带 expectedVersion 的请求。服务端逻辑删除事务完成即可返回 202，普通读取随后返回 404；物理清理进度只通过本人清理任务查询。旧后台任务即使外部调用已返回，也不得重新公开数据。

## 8 首轮联调顺序

API01 至 API10 → API12、API13 与 API31 → API16 至 API20 → API21 至 API30 → 删除、重试和跨用户异常回归。AI 预览 API24 是可选增强；未配置 AI 时手工保存重点、批量录入和基础检索仍可用。

笔记、习题与作答接口在对应故事精化时补充，不把当前列表误称为全部产品 API。

## 9 v0.4.0 阅读答疑实际接口

以下端点均要求会话登录，写操作要求 CSRF；创建、发送和重试另需 `Idempotency-Key`，缓存只存结果标识，重放重新检查归属和当前状态。

| 方法与路径 | 输入 | 返回 |
| --- | --- | --- |
| GET `/materials/{id}/chat-capabilities` | 无 | aiAvailable、imageAvailable、remainingToday、maxQuestionLength=2000、maxTurns=100 |
| GET `/courses/{id}/chat-sessions?materialId=` | 可选当前课件过滤 | 最近 50 段会话，含 id、courseId、materialId、title、updatedAt、materialAvailable |
| POST `/materials/{id}/chat-sessions` | 无正文 | 201，会话；创建本身不调用 AI |
| GET `/chat-sessions/{id}` | 无 | session 与按顺序排列的 turns，最多 100 轮 |
| POST `/chat-sessions/{id}/turns` | question、slideId、useImage、continuePrevious | 202，持久轮次；问题1–2000 Unicode码点，来源必须属于该会话课件 |
| POST `/chat-turns/{id}/retry` | 无正文，新的幂等键 | 202，同一轮次的新任务；仅最后一轮 FAILED/CANCELLED 可明确重试，来源修订必须仍有效 |
| POST `/chat-turns/{id}/cancel` | 无正文 | 200，最新轮次；重复取消安全，终态不反转 |

Turn：id、sessionId、sequence、question、status、jobId、answer、sources、errorCode、errorMessage。客户端轮询会话，无需调用通用 jobs 查询接口。answer 包含 explanation、supplement、limitations 和 citations；citations 为 `{slideId,kind:TEXT|IMAGE,quote}`，最多3个不同引用。同页可有多段不同引文，完全重复或不连续原文拒绝；IMAGE 只能指向实际发送的当前页图片，quote 为空。

sources 仅返回来源摘要 `{slideId,materialId,materialName,pageNo,imageAttached,truncated,available,changed}`，不返回持久化提示词快照、内部文件路径或 API Key。服务端提供的来源才能形成跳转。接口没有把模型自由生成的 URL 作为文件访问地址。

同课程最多一个 QUEUED/RUNNING 答疑；其他课程数据隔离。取消轮询上游连接、阻止发布迟到结果，不承诺服务商停止计费。每次任务最多一次调用，未知/失败不会自动重发；重试保留轮次、创建新任务并可能再次计费。关闭浏览器不等于取消，重新打开可继续观察任务。当前使用整段结果，未实现流式 token 接口。

新增错误码：AI_DISABLED、VISION_DISABLED、AI_QUOTA_EXCEEDED、CHAT_BUSY、CHAT_FULL、CHAT_NOT_RETRYABLE、CHAT_RETRY_ORDER、CHAT_CANCELLED、PAGE_HAS_NO_TEXT、IMAGE_NOT_READY、IMAGE_UNAVAILABLE、SOURCE_CHANGED、SOURCE_UNAVAILABLE、AI_HTTP_ERROR、AI_INVALID_RESPONSE、AI_RESULT_UNKNOWN、WORKER_INTERRUPTED。失败信息保留在轮次，轮询 GET 正常返回200；错误码不暴露上游完整响应。

## 课件核心摘要扩展（v0.4.3）

八个摘要接口和预算见[摘要契约](material-summary.md#接口)，均使用 `/api` 前缀，写操作检查 CSRF，生成/重试/编辑/采用要求 Idempotency-Key。编辑输入 `{baseVersionId,expectedVersion,markdown}`，采用输入 `{versionId,expectedVersion}`；冲突409且前端保留草稿。State 返回课件信息、并发版本、当前版本、最近50版、预计调用次数、剩余额度和阻止原因；Version 包含 id、number、origin、status、markdown、stale、totalPages、emptyPages、completedSteps、totalSteps、errorCode/errorMessage。下载仅接受成功版本，返回 UTF-8 `text/markdown` 附件。

POST turns 增加可选 `summaryVersionId`；缺省不发送摘要，跨课件/跨账号/未成功版本拒绝。Turn 增加可空 `summary:{versionId,number,origin,stale,unavailable}`，正文快照不透传。来源已变化时允许明确选择旧摘要为背景并标记；全文与页面/历史合计超过60000个UTF-16单元返回 CONTEXT_TOO_LARGE，不静默截断摘要。通用 GET jobs 可查询本人有效课件的摘要步骤任务。

摘要错误含 SUMMARY_TEXT_NOT_READY、SUMMARY_NO_TEXT、SUMMARY_TOO_LARGE、SUMMARY_NOT_READY、SUMMARY_NOT_RETRYABLE、SUMMARY_BUSY、SUMMARY_CANCELLED、SUMMARY_INCOMPLETE、SOURCE_CHANGED、VERSION_CONFLICT 及共享 AI 错误；具体码以源码与测试为准。关闭页面不取消后台任务；主动停止不承诺上游停止计费。

## 2026-11-09 日请求次数策略

启用AI后，账号每日请求次数默认不限，定位、阅读答疑及摘要一致。`AI_DAILY_REQUEST_LIMIT<=0`为不限，正整数为显式共享日限额；AI_ENABLED=false或无Key仍不可用。chat-capabilities及摘要State的`remainingToday`改为可空整数：null表示不限、0表示无可用次数或AI关闭，正整数表示显式限额的剩余次数；始终结合aiAvailable判断能力。前端null时不因次数禁用生成/发送/重试，显示“请求次数不限”。不使用虚构的大整数作为无限次数，调用审计和同任务幂等约束保留。

## Sprint 2 课件 Markdown 笔记

| 接口 | 请求与结果 |
| --- | --- |
| `GET /api/courses/{courseId}/notes` | 使用 `page`、`size` 分页，默认 1、20。可用 `q` 在该课程的课件名和 Markdown 正文中搜索，最长 200 个字符，按字面匹配、忽略大小写。结果含 `version` 和正文首次命中的原文片段 `snippet`，仅名称命中或未搜索时片段为 null。按更新时间和课件 ID 倒序。 |
| `GET /api/courses/{courseId}/notes/{materialId}` | 返回笔记正文、版本和课件状态。未保存过的有效课件返回空正文和版本 0。 |
| `PUT /api/courses/{courseId}/notes/{materialId}` | 提交 `{markdown,expectedVersion}`，需要 CSRF。相同内容可重试，正文不同且版本过期返回 409 `VERSION_CONFLICT`。 |
| `GET /api/courses/{courseId}/notes/{materialId}/download` | 下载已保存的 UTF-8 Markdown 文件。 |
| `DELETE /api/courses/{courseId}/notes/{materialId}?expectedVersion=N` | 需要 CSRF。删除整份文档及其旧版逐页笔记，成功或已删除返回 204。笔记有更新时返回 409。课件及复习重点保留。 |

文档包含 `materialId`、`materialName`、`markdown`、`version`、`pageCount`、`sourceStatus` 和 `updatedAt`。来源状态为 `AVAILABLE`、`DELETED` 或 `UNAVAILABLE`。页码引用使用 Markdown 链接 `[第 21 页](#page-21)`，在知笺预览内跳转到该笔记所属的课件。课件删除后，已保存文档可预览、下载和删除，编辑返回 409 `SOURCE_UNAVAILABLE`。课程删除时清理文档和历史逐页笔记。无权访问课程返回 404。

删除笔记后，列表和搜索立即排除该文档，下载返回 404。若课件仍有效，编辑器读取到空正文、递增的版本和空的 `updatedAt`，可据此重新记笔记。旧编辑窗口提交之前的非空草稿会收到 409 `NOTE_DELETED`。

## Sprint 2 课程题库管理

| 接口 | 行为 |
| --- | --- |
| `GET /api/courses/{course}/questions` | 支持 `origin`、`material`、`focus` 组合筛选和 `page`、`size` 分页。来源为 MATERIAL、FOCUS、UPLOAD。列表返回题干、题型、来源、当前版本和可用筛选项。 |
| `GET /api/courses/{course}/questions/{id}` | 题目管理详情含选项、答案、解析、来源快照和原页可访问状态。上传题显示原文件名与位置。 |
| `PUT /api/courses/{course}/questions/{id}` | 提交 `{expectedVersion,body:{stem,options,answer,explanation}}`。选项为 `{id,text}`，单选答案引用选项 ID。上传题可保留空答案。改动创建新版本，相同内容重试返回当前版本，不同内容版本过期返回 409。 |
| `DELETE /api/courses/{course}/questions/{id}?expectedVersion=N` | 从当前题库移除并保留历史版本。重复删除返回 204，删除前题目有更新则返回 409。 |

写操作使用现有 CSRF 保护，课程授权与课件列表一致。后续出题和确认导入通过后端 `QuestionBank.publish` 写入。同一课程、来源和生产方单题标识重复投递时沿用原题 ID。题库列表的 `singleCount` 表示当前筛选范围中可供单选练习使用的题数。

## Sprint 2 单选练习

以下路径以 `/api/courses/{course}/single-practices` 为前缀，沿用课程归属校验和写请求 CSRF 保护。

| 方法与路径 | 行为 |
| --- | --- |
| `PUT /{id}` | 客户端生成 UUID，提交 `{origin,material,focus,count}`。从筛选范围随机抽取最多 count 道单选题并固定版本。每次 1 至 100 道，无题返回 422。同一 ID 和参数可安全重试。 |
| `GET /{id}` | 返回题序、版本、题干、顺序固定的乱序选项和统计。未作答或跳过的题目没有 feedback。 |
| `PUT /{id}/items/{position}` | 序号从 1 起，提交 `{optionId}` 或 `{skip:true}`。服务端按固定版本判分。相同选择重试返回已有结果，已处理题改选返回 409。 |
| `PUT /{id}/finish` | 提前结束并保留未作答状态。全部题目处理完毕时自动结束。 |
| `GET ?page=1` | 每页返回 10 条练习记录，包含时间、总题数、已处理数和结束状态。可凭练习 ID 继续作答或查看结果。 |

有标准答案的已提交题计入 graded，正确率为 correct / graded 四舍五入至整数百分比。零分母返回 null。无标准答案的提交记录为 UNGRADED，跳过为 SKIPPED，提前结束时未作答的题保留 PENDING。

## Sprint 2 简答练习

简答练习使用 `/api/courses/{course}/short-practices`。创建、读取、提前结束和按页读取历史与单选练习使用相同的方法。练习 UUID 固定题目版本，接口校验课程归属及题型。跨题型读取返回 404。

| 操作 | 请求体 | 成功结果 |
| --- | --- | --- |
| `PUT /{id}/items/{position}/draft` | `{text,expectedVersion}` | 返回新的 `draftVersion`。初值为 0，可保存空草稿或多行文本，上限 16000 个 UTF-16 单元。 |
| `PUT /{id}/items/{position}/submit` | 同上，回答须包含非空白字符 | 冻结回答并进入 REVEALED。返回固定版本的参考答案、解析和来源页，等待学生自评。 |
| `PUT /{id}/items/{position}/rating` | `{rating}` | UNFAMILIAR、PARTIAL、MASTERED 对应不会、部分掌握、已掌握。保存后进入 RATED。 |
| `PUT /{id}/items/{position}/skip` | `{text,expectedVersion}` | 保留填写内容并标记 SKIPPED，参考答案保持隐藏。 |

未提交时，`written` 包含草稿、版本和有无参考答案的标志。已提交的无答案上传题返回空的 `feedback.reference`，仍接受自评。重复写入同一结果可以重试，陈旧草稿写入不同内容或变更已经保存的评价会返回 409。自动结束要求每道简答题都已自评或跳过。主动结束后，剩余题保持原状态并转为只读。

`GET /api/courses/{course}/practices?page=1` 合并两种练习的历史，每条返回 `kind`。未提交和待自评的题不计入历史的已处理数。简答题的 `score.graded` 为 0，`score.percent` 为 null。结果页按各题的自评等级显示题数。

## Sprint 2 从复习重点出题（PB11）

重点详情使用 `/api/courses/{course}/focuses/{focus}/question-generation`，沿用课程归属、登录和 CSRF 校验。

| 方法 | 请求与结果 |
| --- | --- |
| GET | 返回 `aiAvailable`、该重点题库现有的 `questionCount` 以及最近一批 `latest`。批次含 `jobId/state/requested/added/message`。首次访问时 latest 为 null。查询只读取状态。 |
| POST | 带 `Idempotency-Key`，提交 `{contentRevision,single,shortCount}`，两种题型合计 1 至 5 道。成功返回 HTTP 202 和 jobId。相同请求重放返回同一批，另一个窗口并行发起新批次返回 409。 |
| GET /api/jobs/{jobId} | 可以查询本人可访问重点的任务状态。练习入口沿用课程题库的 focus 筛选。 |

没有有效文字页返回 422，重点版本过期返回 409。默认请求 3 道单选与 2 道简答，也可只出一种题。DeepSeek 只接收该重点及关联页面的文字，优先已确认页，每批最多取 12 页、每页最多 5000 字符；传入近期已有题干用于减少重复。每题需提供一个真实页面标识及该页的连续引文。返回内容为完整 JSON 时，逐题检查选项、答案、解析和来源，合格题在同一事务进入课程题库。返回空数组或有效题不足时，显示实际新增数。无效结构、整批校验失败或输出截断最多再请求一次；网络异常和额度错误由学生决定是否重试。

## Sprint 2 课件自动出题（PB12）

新上传的 PPTX 发布文字后自动开始首批出题。读取课程课件或单份课件时，`stages.QUESTION_GENERATION` 给出状态、最近的 jobId、错误及可空的 resultMessage。题目数量以入库结果为准。预览与出题分别报告可用状态。

`POST /api/courses/{course}/materials/{material}/question-generation` 用于旧课件首次生成、失败重试和成功后补充生成。请求携带 CSRF、Idempotency-Key 和 `{"previousJobId":"上一次的 jobId"}`，旧课件首次生成时传 null。HTTP 202 返回 jobId。相同请求重放返回原批次；观察到的批次已改变时返回 409；模型未启用时手动请求返回 503。查询该课件自动题使用课程题库接口的 material 和 origin=MATERIAL 筛选。

## Sprint 2 上传习题（PB13）

课程题库接收含可提取文字的 PDF 和 DOCX。两次请求均使用当前登录会话及 CSRF，文件上限 20 MiB。提取和预览在本地 Java 后端完成。

| 请求 | 输入及结果 |
| --- | --- |
| POST /api/courses/{course}/question-imports/preview | multipart 的 file。返回文件名、SHA-256、按原序排列的 fragments 和文件提示。每段含原文、PDF 页或 DOCX 段落／表格行位置、可编辑题体、默认勾选状态及识别提示。 |
| POST /api/courses/{course}/question-imports/{batch}/confirm | multipart 的原文件 file 及 application/json 部件 confirmation。后者包含 digest 和有序 items，每项包含从 0 起算的 fragment、kind、body。batch 为一次预览在浏览器生成的 UUID。返回实际入库数 count。 |

确认时重新提取原件并校验文件指纹，来源位置由服务端恢复。一批题与确认回执一起提交。相同批次与内容重放返回原回执，批次内容发生变化返回 409。文件、预览与未提交修改只在本次操作中使用，关闭预览可放弃。纯扫描文件返回 422，混合 PDF 提示无可提取文字的页。简答和单选均可保留空答案。

## Sprint 2 错题复习（PB17）

| 请求 | 结果 |
| --- | --- |
| GET /api/courses/{course}/mistakes?page=1 | 每页 20 题，按最近一次需要复习的时间倒序。total 包括仍可查看历史的已删题。singleCount、shortCount 只统计可重练的题目。 |
| GET /api/courses/{course}/mistakes/{question}/attempts?page=1 | 每页 10 条已提交记录，返回练习 ID、题序、作答时版本、时间、结果和可空的自评。根据练习 ID 与题序进入原练习，查看当时的答案与反馈。 |
| PUT /api/courses/{course}/mistakes/{question}/dismissal | 传入列表上的 expectedCount。成功或重放返回 204；另一窗口已产生新的错题记录时返回 409。 |

创建单选或简答练习时可传 mistakeScope。省略时沿用题库原有范围，ALL 表示从当前课程的有效错题抽取，题目 UUID 表示只重练该题。已移出、已删除或题型不匹配时不能新建对应练习。同一练习 ID 的重放仍返回原来固定的版本和题序。

## Sprint 2 题目收藏（PB18）

题库列表、题目详情的 item 和练习中的题目带有 favorite 与 deleted 两个布尔字段。收藏状态属于课程所有者；历史练习使用当时的题目版本，同时展示当前的收藏状态。

| 请求 | 行为 |
| --- | --- |
| PUT /api/courses/{course}/questions/{id}/favorite | 带 CSRF，提交 `{"favorite":true}` 或 `{"favorite":false}`，返回保存后的状态。重复设置相同状态可安全重试。已删除的题允许取消收藏，再次加入返回 409。 |
| GET /api/courses/{course}/questions?favoritesOnly=true | 可与来源、课件、复习重点及分页组合。total 包含已收藏后被删除的题，singleCount 和 shortCount 仅统计可练题目。 |
| PUT /api/courses/{course}/{single-practices 或 short-practices}/{id} | 创建请求可带 `favoritesOnly:true`，从当前收藏中抽取仍可练习的题目。重放已创建的练习沿用原题序和版本；同一练习 ID 改变收藏范围返回 409。 |

来源可用性沿用题目详情的 focusAvailable 和 pages[].available。题源删除后，题目仍在题库即可继续练习。

## Sprint 2 课程复习进展（PB19）

`GET /api/courses/{courseId}/progress` 读取本人有效课程的当前统计，其他账号及不可用课程返回 404。响应含两个对象，所有计数在空课程中均为 0。

| 对象 | 字段 | 口径 |
| --- | --- | --- |
| focus | total，confirmed，candidateOnly | 有效重点总数、有已确认原页的重点数、仅有候选页的重点数。每项重点只归入一个定位类别。仅计仍在本课程、可用且重点和页面文字版本一致的关联。 |
| focus | mastered | 学生手动标为已掌握的有效重点数。 |
| practice | correct，graded，ungraded | 历次单选作答的答对数、已判分数、无答案作答数。正确率按 correct / graded 四舍五入至整数百分比，零分母显示“暂无正确率”。 |
| practice | shortRated，shortSubmitted | 已完成自评、已提交正文（含待自评）的简答次数。 |

跨练习重做同题会新增一次作答。同一次提交重试只计一次。历史作答依据已保存的结果统计，跳过和未提交的题目不参与上述计数。
