package cn.review.question;

import cn.review.chat.ReaderAiClient;
import cn.review.common.*;
import cn.review.question.QuizContent.Context;
import cn.review.question.QuizContent.Snapshot;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FocusQuizService {
  public record Request(long contentRevision, int single, int shortCount) {}

  public record Receipt(String jobId) {}

  public record Status(String jobId, String state, int requested, int added, String message) {}

  public record Overview(boolean aiAvailable, int questionCount, Status latest) {}

  private final JdbcTemplate db;
  private final QuestionBank bank;
  private final ReaderAiClient ai;
  private final QuizContent content;
  private final IdempotencyService idem;

  FocusQuizService(
      JdbcTemplate db,
      QuestionBank bank,
      ReaderAiClient ai,
      QuizContent content,
      IdempotencyService idem) {
    this.db = db;
    this.bank = bank;
    this.ai = ai;
    this.content = content;
    this.idem = idem;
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

  Context context(String owner, String course, String id, boolean lock) {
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
                    new QuizContent.Page(
                        rs.getString(1), rs.getInt(2), rs.getLong(3), rs.getString(4)),
                id,
                course,
                f.revision())
            .stream()
            .filter(p -> !p.text().isBlank())
            .toList();
    return new Context(f.content(), f.revision(), pages);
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
              content.encode(
                  new Snapshot(content.fingerprint(ctx), input.single(), input.shortCount())),
              input.single() + input.shortCount());
          return new Receipt(job);
        });
  }
}
