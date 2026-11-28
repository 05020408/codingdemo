package cn.review.question;

import cn.review.chat.ReaderAiClient;
import cn.review.common.ApiException;
import cn.review.question.QuestionBank.Origin;
import cn.review.question.QuizContent.Context;
import cn.review.question.QuizContent.Snapshot;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class QuizWorker {
  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final ReaderAiClient ai;
  private final QuestionBank bank;
  private final QuizContent content;
  private final FocusQuizService focuses;
  private final MaterialQuizService materials;

  QuizWorker(
      JdbcTemplate db,
      TransactionTemplate tx,
      ReaderAiClient ai,
      QuestionBank bank,
      QuizContent content,
      FocusQuizService focuses,
      MaterialQuizService materials) {
    this.db = db;
    this.tx = tx;
    this.ai = ai;
    this.bank = bank;
    this.content = content;
    this.focuses = focuses;
    this.materials = materials;
  }

  record Job(
      String id, String owner, String course, String target, Origin origin, Snapshot snapshot) {
    boolean material() {
      return origin == Origin.MATERIAL;
    }
  }

  private Job claim(Origin origin) {
    return tx.execute(
        s -> {
          var rows =
              db.query(
                  """
SELECT id,owner_id,course_id,target_id,input_snapshot FROM async_jobs
WHERE type=? AND status='QUEUED' ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
""",
                  (rs, n) ->
                      new Job(
                          rs.getString(1),
                          rs.getString(2),
                          rs.getString(3),
                          rs.getString(4),
                          origin,
                          content.snapshot(rs.getString(5))),
                  origin.name() + "_QUIZ");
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
          if (j.material()) materials.sync(j.id());
          return j;
        });
  }

  private Context current(Job j, boolean lock) {
    var ctx =
        j.material()
            ? materials.context(j.owner(), j.course(), j.target(), lock)
            : focuses.context(j.owner(), j.course(), j.target(), lock);
    if (!(j.material() ? "v1:" + ctx.revision() : content.fingerprint(ctx))
        .equals(j.snapshot().fingerprint()))
      throw new ApiException(409, "SOURCE_CHANGED", "课件或关联页已变化，请核对来源后重新生成");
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
    if (j.material())
      return db.queryForList(
          """
SELECT v.stem FROM questions q JOIN question_versions v ON v.question_id=q.id AND v.version=q.version
WHERE q.course_id=? AND q.origin='MATERIAL' AND NOT q.deleted AND EXISTS
(SELECT 1 FROM question_pages p WHERE p.question_id=q.id AND p.material_id=?) ORDER BY q.updated_at DESC,q.id
""",
          String.class,
          j.course(),
          j.target());
    return db.queryForList(
        """
SELECT v.stem FROM questions q JOIN question_versions v ON v.question_id=q.id AND v.version=q.version
WHERE q.course_id=? AND q.focus_id=? AND NOT q.deleted ORDER BY q.updated_at DESC,q.id
""",
        String.class,
        j.course(),
        j.target());
  }

  private QuizContent.Batch generate(Job j, Context ctx) {
    var payload =
        Map.of(
            j.material() ? "material" : "focus",
            ctx.topic(),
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
      String scene = j.origin().name() + "_QUIZ" + (attempt == 0 ? "" : "_REPAIR");
      String prompt =
          (j.material() ? QuizContent.MATERIAL_PROMPT : QuizContent.FOCUS_PROMPT)
              + (attempt == 0 ? "" : " 上次输出结构、引文或答案无效或不完整，请重新生成简洁且完整的 JSON。");
      try {
        return ai.complete(
            j.owner(),
            j.course(),
            j.id(),
            scene,
            prompt,
            payload,
            () -> !active(j),
            output -> content.parse(output, ctx.pages(), j.origin()));
      } catch (ApiException ex) {
        if (attempt != 0
            || !Set.of("AI_INVALID_RESPONSE", "AI_OUTPUT_TRUNCATED").contains(ex.code())
            || !ai.canRequest(j.owner(), 1)) throw ex;
        current(j, false);
      }
    }
  }

  private void publish(Job j, Context supplied, QuizContent.Batch batch) {
    tx.executeWithoutResult(
        t -> {
          if (!current(j, true).equals(supplied))
            throw new ApiException(409, "SOURCE_CHANGED", "出题依据已更新，请重试");
          if (!active(j)) return;
          var known = new HashSet<String>();
          stems(j).forEach(s -> known.add(QuizContent.stemKey(s)));
          int singles = 0, shorts = 0, duplicates = 0;
          for (var q : batch.items()) {
            boolean single = q.kind() == QuestionBank.Kind.SINGLE;
            if (single ? singles >= j.snapshot().single() : shorts >= j.snapshot().shortCount())
              continue;
            if (!known.add(QuizContent.stemKey(q.body().stem()))) {
              duplicates++;
              continue;
            }
            bank.publish(
                j.owner(),
                j.course(),
                q.kind(),
                q.body(),
                new QuestionBank.Source(
                    j.origin(),
                    j.id() + ":" + (singles + shorts),
                    j.material() ? null : j.target(),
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
                  content.encode(Map.of("message", message)),
                  j.id());
          if (changed != 1) throw ApiException.conflict();
          if (j.material()) materials.sync(j.id());
          db.update(
              "UPDATE job_attempts SET outcome='SUCCEEDED',finished_at=CURRENT_TIMESTAMP(3) WHERE"
                  + " job_id=? AND outcome='RUNNING'",
              j.id());
        });
  }

  public boolean runOne(Origin origin) {
    tx.executeWithoutResult(
        t -> {
          int expired =
              db.update(
                  """
UPDATE async_jobs SET status='FAILED',error_code='WORKER_INTERRUPTED',error_message='生成中断，请手动重试',
finished_at=CURRENT_TIMESTAMP(3),lease_until=NULL WHERE type=? AND status='RUNNING' AND lease_until<=CURRENT_TIMESTAMP(3)
""",
                  origin.name() + "_QUIZ");
          if (expired == 0) return;
          if (origin == Origin.MATERIAL) materials.syncInterrupted();
          db.update(
              """
UPDATE job_attempts a JOIN async_jobs j ON j.id=a.job_id SET a.outcome='INTERRUPTED',
a.error_code=j.error_code,a.finished_at=CURRENT_TIMESTAMP(3) WHERE a.outcome='RUNNING' AND j.type IN ('FOCUS_QUIZ','MATERIAL_QUIZ')
AND j.status='FAILED' AND j.error_code='WORKER_INTERRUPTED'
""");
          db.update(
              """
UPDATE ai_calls a JOIN async_jobs j ON j.id=a.job_id SET a.status='UNKNOWN',a.error_code='WORKER_INTERRUPTED'
WHERE a.status='SENDING' AND j.type IN ('FOCUS_QUIZ','MATERIAL_QUIZ') AND j.status='FAILED' AND j.error_code='WORKER_INTERRUPTED'
""");
        });
    var j = claim(origin);
    if (j == null) return false;
    try {
      var ctx = current(j, false);
      publish(j, ctx, generate(j, ctx));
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
            if (changed == 1 && j.material()) materials.sync(j.id());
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
