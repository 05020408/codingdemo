package cn.review.question;

import cn.review.chat.ReaderAiClient;
import cn.review.common.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FocusQuizService {
  public record Request(long contentRevision, int single, int shortCount) {}

  public record Receipt(String jobId) {}

  public record Status(String jobId, String state, int requested, int added, String message) {}

  public record Overview(boolean aiAvailable, int questionCount, Status latest) {}

  record Context(String focus, long revision, List<FocusQuizContent.Page> pages) {}

  record Snapshot(String fingerprint, int single, int shortCount) {}

  record Job(String id, String owner, String course, String focus, Snapshot snapshot) {}

  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final QuestionBank bank;
  private final ReaderAiClient ai;
  private final FocusQuizContent content;
  private final IdempotencyService idem;
  private final ObjectMapper json;

  FocusQuizService(
      JdbcTemplate db,
      TransactionTemplate tx,
      QuestionBank bank,
      ReaderAiClient ai,
      FocusQuizContent content,
      IdempotencyService idem,
      ObjectMapper json) {
    this.db = db;
    this.tx = tx;
    this.bank = bank;
    this.ai = ai;
    this.content = content;
    this.idem = idem;
    this.json = json;
  }

  private record Focus(String content, long revision) {}

  private Focus focus(String owner, String course, String id, boolean lock) {
    bank.course(owner, course, lock);
    return db
        .query(
            "SELECT content,content_revision FROM focus_items WHERE course_id=? AND id=? AND"
                + " deleted_at IS NULL",
            (rs, n) -> new Focus(rs.getString(1), rs.getLong(2)),
            course,
            id)
        .stream()
        .findFirst()
        .orElseThrow(ApiException::missing);
  }

  private Context context(String owner, String course, String id, boolean lock) {
    var f = focus(owner, course, id, lock);
    var pages =
        db
            .query(
                """
SELECT s.id,s.page_no,s.text_revision,LEFT(s.text_content,5000)
FROM focus_slide_links l JOIN slides s ON s.id=l.slide_id JOIN materials m ON m.id=s.material_id
WHERE l.focus_id=? AND m.course_id=? AND l.decision<>'REJECTED'
AND l.matched_focus_revision=? AND l.matched_text_revision=s.text_revision
AND s.deleted_at IS NULL AND m.status='ACTIVE' AND m.mapping_status='VERIFIED' AND m.pdf_asset_id IS NOT NULL
AND CHAR_LENGTH(TRIM(s.text_content))>0
ORDER BY (l.decision='CONFIRMED') DESC,l.sort_order,l.created_at,l.id LIMIT 12
""",
                (rs, n) ->
                    new FocusQuizContent.Page(
                        rs.getString(1), rs.getInt(2), rs.getLong(3), rs.getString(4)),
                id,
                course,
                f.revision())
            .stream()
            .filter(p -> !p.text().isBlank())
            .toList();
    return new Context(f.content(), f.revision(), pages);
  }

  private String fingerprint(Context context) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(context)));
    } catch (Exception error) {
      throw new IllegalStateException(error);
    }
  }

  private String encode(Object input) {
    try {
      return json.writeValueAsString(input);
    } catch (Exception error) {
      throw new IllegalStateException(error);
    }
  }

  private Snapshot snapshot(String value) {
    try {
      return json.readValue(value, Snapshot.class);
    } catch (Exception error) {
      throw new IllegalStateException(error);
    }
  }

  @Transactional(readOnly = true)
  public Overview overview(String owner, String course, String id) {
    focus(owner, course, id, false);
    var latest =
        db.query(
            """
SELECT id,status,progress_total,progress_done,COALESCE(error_message,JSON_UNQUOTE(result_summary->'$.message'),'')
FROM async_jobs WHERE course_id=? AND type='FOCUS_QUIZ' AND target_id=? ORDER BY created_at DESC,id DESC LIMIT 1
""",
            (rs, n) ->
                new Status(
                    rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getString(5)),
            course,
            id);
    int count =
        db.queryForObject(
            "SELECT COUNT(*) FROM questions WHERE course_id=? AND focus_id=? AND origin='FOCUS' AND"
                + " NOT deleted",
            Integer.class,
            course,
            id);
    return new Overview(ai.available(), count, latest.isEmpty() ? null : latest.get(0));
  }

  @Transactional
  public Receipt start(String owner, String course, String id, Request input, String key) {
    focus(owner, course, id, true);
    if (input == null
        || input.single() < 0
        || input.single() > 5
        || input.shortCount() < 0
        || input.shortCount() > 5
        || input.single() + input.shortCount() < 1
        || input.single() + input.shortCount() > 5)
      throw new ApiException(400, "VALIDATION_FAILED", "请选择 1 至 5 道题");
    return idem.execute(
        owner,
        "GENERATE_FOCUS_QUIZ",
        id,
        key,
        input,
        202,
        Receipt.class,
        () -> {
          var ctx = context(owner, course, id, false);
          if (ctx.revision() != input.contentRevision()) throw ApiException.conflict();
          var active =
              db.queryForList(
                  "SELECT id FROM async_jobs WHERE type='FOCUS_QUIZ' AND course_id=? AND"
                      + " target_id=? AND status IN ('QUEUED','RUNNING')",
                  String.class,
                  course,
                  id);
          if (!active.isEmpty())
            throw new ApiException(409, "GENERATION_ACTIVE", "这个重点正在出题，请查看当前进度");
          if (ctx.pages().isEmpty())
            throw new ApiException(422, "NO_SOURCE_TEXT", "请先定位或关联有可读文字的课件页");
          if (!ai.available()) throw new ApiException(503, "AI_DISABLED", "DeepSeek 尚未启用");
          if (!ai.canRequest(owner, 1))
            throw new ApiException(429, "AI_QUOTA_EXCEEDED", "今日 AI 次数已用完");
          String job = UUID.randomUUID().toString();
          db.update(
              """
INSERT INTO async_jobs(id,owner_id,course_id,type,target_id,dedup_key,input_snapshot,max_attempts,progress_done,progress_total,run_after)
VALUES(?,?,?,'FOCUS_QUIZ',?,?,?,1,0,?,CURRENT_TIMESTAMP(3))
""",
              job,
              owner,
              course,
              id,
              "FOCUS_QUIZ:" + job,
              encode(new Snapshot(fingerprint(ctx), input.single(), input.shortCount())),
              input.single() + input.shortCount());
          return new Receipt(job);
        });
  }

  private Job claim() {
    return tx.execute(
        s -> {
          var rows =
              db.query(
                  """
SELECT id,owner_id,course_id,target_id,input_snapshot FROM async_jobs
WHERE type='FOCUS_QUIZ' AND status='QUEUED' ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
""",
                  (rs, n) ->
                      new Job(
                          rs.getString(1),
                          rs.getString(2),
                          rs.getString(3),
                          rs.getString(4),
                          snapshot(rs.getString(5))));
          if (rows.isEmpty()) return null;
          var j = rows.get(0);
          // At most two 60-second provider calls. Expired jobs require an explicit new batch.
          db.update(
              "UPDATE async_jobs SET"
                  + " status='RUNNING',attempt_count=1,lease_token=id,lease_until=TIMESTAMPADD(MINUTE,4,CURRENT_TIMESTAMP(3))"
                  + " WHERE id=?",
              j.id());
          db.update(
              "INSERT INTO job_attempts(id,job_id,attempt_no,lease_token,started_at,outcome)"
                  + " VALUES(?,?,1,?,CURRENT_TIMESTAMP(3),'RUNNING')",
              UUID.randomUUID().toString(),
              j.id(),
              j.id());
          return j;
        });
  }

  private Context current(Job j, boolean lock) {
    var ctx = context(j.owner(), j.course(), j.focus(), lock);
    if (!fingerprint(ctx).equals(j.snapshot().fingerprint()))
      throw new ApiException(409, "SOURCE_CHANGED", "重点或关联页已变化，请核对来源后重新生成");
    return ctx;
  }

  private boolean active(Job j) {
    return db.queryForObject(
            "SELECT COUNT(*) FROM async_jobs WHERE id=? AND status='RUNNING' AND"
                + " lease_until>CURRENT_TIMESTAMP(3)",
            Integer.class,
            j.id())
        == 1;
  }

  private List<String> stems(Job j) {
    return db.queryForList(
        """
SELECT v.stem FROM questions q JOIN question_versions v ON v.question_id=q.id AND v.version=q.version
WHERE q.course_id=? AND q.focus_id=? AND NOT q.deleted ORDER BY q.updated_at DESC,q.id
""",
        String.class,
        j.course(),
        j.focus());
  }

  private FocusQuizContent.Batch generate(Job j, Context ctx) {
    var payload =
        Map.of(
            "focus",
            ctx.focus(),
            "pages",
            ctx.pages(),
            "single",
            j.snapshot().single(),
            "short",
            j.snapshot().shortCount(),
            "existingStems",
            stems(j).stream()
                .limit(30)
                .map(s -> s.substring(0, Math.min(240, s.length())))
                .toList());
    for (int attempt = 0; ; attempt++) {
      String scene = attempt == 0 ? "FOCUS_QUIZ" : "FOCUS_QUIZ_REPAIR";
      String prompt =
          FocusQuizContent.PROMPT + (attempt == 0 ? "" : " 上次输出结构、引文或答案无效或不完整，请重新生成简洁且完整的 JSON。");
      try {
        return ai.complete(
            j.owner(),
            j.course(),
            j.id(),
            scene,
            prompt,
            payload,
            () -> !active(j),
            output -> content.parse(output, ctx.pages()));
      } catch (ApiException ex) {
        if (attempt != 0
            || !Set.of("AI_INVALID_RESPONSE", "AI_OUTPUT_TRUNCATED").contains(ex.code())
            || !ai.canRequest(j.owner(), 1)) throw ex;
        current(j, false);
      }
    }
  }

  private void publish(Job j, FocusQuizContent.Batch batch) {
    tx.executeWithoutResult(
        t -> {
          current(j, true);
          if (!active(j)) return;
          var known = new HashSet<String>();
          stems(j).forEach(s -> known.add(FocusQuizContent.stemKey(s)));
          int singles = 0, shorts = 0, duplicates = 0;
          for (var q : batch.items()) {
            boolean single = q.kind() == QuestionBank.Kind.SINGLE;
            if (single ? singles >= j.snapshot().single() : shorts >= j.snapshot().shortCount())
              continue;
            if (!known.add(FocusQuizContent.stemKey(q.body().stem()))) {
              duplicates++;
              continue;
            }
            bank.publish(
                j.owner(),
                j.course(),
                q.kind(),
                q.body(),
                new QuestionBank.Source(
                    QuestionBank.Origin.FOCUS,
                    j.id() + ":" + (singles + shorts),
                    j.focus(),
                    List.of(q.slideId()),
                    null,
                    null));
            if (single) singles++;
            else shorts++;
          }
          int added = singles + shorts,
              requested = j.snapshot().single() + j.snapshot().shortCount();
          String message = "已新增 " + singles + " 道单选、" + shorts + " 道简答。";
          if (added < requested) {
            if (batch.invalid() > 0) message += " " + batch.invalid() + " 道未通过结构或来源校验。";
            if (duplicates > 0) message += " 跳过 " + duplicates + " 道重复题。";
            if (batch.invalid() + duplicates == 0
                || batch.items().size() + batch.invalid() < requested)
              message += " 本次返回的合格题未达到所选题量或题型配比。";
          }
          int changed =
              db.update(
                  """
UPDATE async_jobs SET status='SUCCEEDED',progress_done=?,result_summary=?,finished_at=CURRENT_TIMESTAMP(3),lease_until=NULL
WHERE id=? AND status='RUNNING' AND lease_until>CURRENT_TIMESTAMP(3)
""",
                  added,
                  encode(Map.of("message", message)),
                  j.id());
          if (changed != 1) throw ApiException.conflict();
          db.update(
              "UPDATE job_attempts SET outcome='SUCCEEDED',finished_at=CURRENT_TIMESTAMP(3) WHERE"
                  + " job_id=? AND outcome='RUNNING'",
              j.id());
        });
  }

  public boolean runOne() {
    tx.executeWithoutResult(
        t -> {
          int expired =
              db.update(
                  """
UPDATE async_jobs SET status='FAILED',error_code='WORKER_INTERRUPTED',error_message='生成中断，请手动重试',
finished_at=CURRENT_TIMESTAMP(3),lease_until=NULL WHERE type='FOCUS_QUIZ' AND status='RUNNING' AND lease_until<=CURRENT_TIMESTAMP(3)
""");
          if (expired == 0) return;
          db.update(
              """
UPDATE job_attempts a JOIN async_jobs j ON j.id=a.job_id SET a.outcome='INTERRUPTED',
a.error_code=j.error_code,a.finished_at=CURRENT_TIMESTAMP(3) WHERE a.outcome='RUNNING' AND j.type='FOCUS_QUIZ'
AND j.status='FAILED' AND j.error_code='WORKER_INTERRUPTED'
""");
          db.update(
              """
UPDATE ai_calls a JOIN async_jobs j ON j.id=a.job_id SET a.status='UNKNOWN',a.error_code='WORKER_INTERRUPTED'
WHERE a.status='SENDING' AND j.type='FOCUS_QUIZ' AND j.status='FAILED' AND j.error_code='WORKER_INTERRUPTED'
""");
        });
    var j = claim();
    if (j == null) return false;
    try {
      var ctx = current(j, false);
      publish(j, generate(j, ctx));
    } catch (RuntimeException error) {
      var api =
          error instanceof ApiException a
              ? a
              : new ApiException(500, "GENERATION_FAILED", "生成失败，请重新尝试");
      tx.executeWithoutResult(
          t -> {
            int changed =
                db.update(
                    "UPDATE async_jobs SET"
                        + " status='FAILED',error_code=?,error_message=?,finished_at=CURRENT_TIMESTAMP(3),lease_until=NULL"
                        + " WHERE id=? AND status='RUNNING'",
                    api.code(),
                    api.getMessage(),
                    j.id());
            if (changed == 1)
              db.update(
                  "UPDATE job_attempts SET"
                      + " outcome='FAILED',error_code=?,finished_at=CURRENT_TIMESTAMP(3) WHERE"
                      + " job_id=? AND outcome='RUNNING'",
                  api.code(),
                  j.id());
          });
    }
    return true;
  }
}
