package cn.review.question;

import cn.review.chat.ReaderAiClient;
import cn.review.common.ApiException;
import cn.review.common.IdempotencyService;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MaterialQuizService {
  private final JdbcTemplate db;
  private final QuestionBank bank;
  private final QuizContent content;
  private final ReaderAiClient ai;
  private final IdempotencyService idem;

  public MaterialQuizService(
      JdbcTemplate db,
      QuestionBank bank,
      QuizContent content,
      ReaderAiClient ai,
      IdempotencyService idem) {
    this.db = db;
    this.bank = bank;
    this.content = content;
    this.ai = ai;
    this.idem = idem;
  }

  QuizContent.Context context(String owner, String course, String material, boolean lock) {
    bank.course(owner, course, lock);
    var rows =
        db.queryForList(
            """
            SELECT m.display_name,m.content_version,t.published_revision FROM materials m
            JOIN material_stages t ON t.material_id=m.id AND t.stage='TEXT'
            WHERE m.id=? AND m.course_id=? AND m.status='ACTIVE'
            """,
            material,
            course);
    if (rows.isEmpty()) throw ApiException.missing();
    var row = rows.get(0);
    if (row.get("published_revision") == null)
      throw new ApiException(409, "TEXT_NOT_READY", "请先完成课件文字提取");
    long version = ((Number) row.get("content_version")).longValue();
    var pages =
        db
            .query(
                """
                SELECT id,page_no,LEFT(text_content,3000) FROM slides
                WHERE material_id=? AND text_revision=? AND deleted_at IS NULL ORDER BY page_no
                """,
                (rs, n) ->
                    new QuizContent.Page(
                        rs.getString(1),
                        rs.getInt(2),
                        version,
                        Objects.toString(rs.getString(3), "")),
                material,
                row.get("published_revision"))
            .stream()
            .filter(p -> !p.text().isBlank())
            .toList();
    if (pages.isEmpty()) throw new ApiException(422, "NO_SOURCE_TEXT", "课件没有可用于出题的文字");
    return new QuizContent.Context((String) row.get("display_name"), version, sample(pages));
  }

  // Contiguous strata span the entire ordered deck. Prefer substantive pages over divider slides.
  static List<QuizContent.Page> sample(List<QuizContent.Page> pages) {
    int sections = Math.min(12, pages.size());
    var selected = new ArrayList<QuizContent.Page>(sections);
    for (int i = 0; i < sections; i++) {
      int from = i * pages.size() / sections, to = (i + 1) * pages.size() / sections;
      selected.add(
          Collections.max(
              pages.subList(from, to), Comparator.comparingInt(p -> p.text().length())));
    }
    return selected;
  }

  public record Request(String previousJobId) {}

  public record Receipt(String jobId) {}

  // Called in the same transaction as publication of TEXT and the verified original slide
  // identities.
  public void textReady(String owner, String course, String material) {
    if (db.queryForObject(
            """
SELECT COUNT(*) FROM material_stages WHERE material_id=? AND stage='QUESTION_GENERATION' AND status='WAITING'
""",
            Integer.class,
            material)
        == 1) enqueue(owner, course, material, true);
  }

  @Transactional
  public Receipt start(String owner, String course, String material, Request input, String key) {
    bank.course(owner, course, true);
    var rows =
        db.queryForList(
            """
            SELECT s.job_id,s.status FROM material_stages s JOIN materials m ON m.id=s.material_id
            WHERE m.course_id=? AND m.id=? AND m.status='ACTIVE' AND s.stage='QUESTION_GENERATION'
            """,
            course,
            material);
    if (rows.isEmpty()) throw ApiException.missing();
    if (input == null) throw new ApiException(400, "VALIDATION_FAILED", "缺少批次标识");
    return idem.execute(
        owner,
        "MATERIAL_QUIZ",
        material,
        key,
        input,
        202,
        Receipt.class,
        () -> {
          var row = rows.get(0);
          if (!Objects.equals(input.previousJobId(), row.get("job_id")))
            throw ApiException.conflict();
          if (Set.of("QUEUED", "RUNNING").contains(row.get("status")))
            return new Receipt((String) row.get("job_id"));
          if (!ai.available()) throw new ApiException(503, "AI_DISABLED", "DeepSeek 尚未启用");
          return enqueue(owner, course, material, false);
        });
  }

  private Receipt enqueue(String owner, String course, String material, boolean automatic) {
    Long version =
        db
            .query(
                """
SELECT m.content_version FROM materials m JOIN material_stages t ON t.material_id=m.id AND t.stage='TEXT'
WHERE m.id=? AND m.course_id=? AND m.status='ACTIVE' AND t.published_revision IS NOT NULL
""",
                (rs, n) -> rs.getLong(1),
                material,
                course)
            .stream()
            .findFirst()
            .orElseThrow(() -> new ApiException(409, "TEXT_NOT_READY", "请先完成课件文字提取"));
    String job = UUID.randomUUID().toString();
    String businessKey =
        "MATERIAL_QUIZ:" + material + ":" + version + ":v1" + (automatic ? "" : ":" + job);
    db.update(
        """
INSERT INTO async_jobs(id,owner_id,course_id,type,target_id,dedup_key,input_snapshot,max_attempts,progress_done,progress_total,run_after)
VALUES(?,?,?,'MATERIAL_QUIZ',?,?,?,1,0,5,CURRENT_TIMESTAMP(3))
""",
        job,
        owner,
        course,
        material,
        businessKey,
        content.encode(new QuizContent.Snapshot("v1:" + version, 3, 2)));
    db.update(
        """
UPDATE material_stages SET requested_revision=IF(job_id IS NULL,1,requested_revision+1),job_id=?,
status='QUEUED',error_code=NULL,error_message=NULL WHERE material_id=? AND stage='QUESTION_GENERATION'
""",
        job,
        material);
    if (!ai.available()) {
      db.update(
          """
UPDATE async_jobs SET status='FAILED',error_code='AI_DISABLED',error_message='DeepSeek 尚未启用，启用后可重试课件出题',
finished_at=CURRENT_TIMESTAMP(3) WHERE id=?
""",
          job);
      sync(job);
    }
    return new Receipt(job);
  }

  private static final String UPDATE_STAGE =
      """
UPDATE material_stages s JOIN async_jobs j ON j.id=s.job_id SET s.status=j.status,
  s.published_revision=IF(j.status='SUCCEEDED' AND j.progress_done>0,s.requested_revision,s.published_revision),
  s.error_code=j.error_code,s.error_message=j.error_message
WHERE s.stage='QUESTION_GENERATION' AND j.type='MATERIAL_QUIZ'
""";

  void sync(String job) {
    db.update(UPDATE_STAGE + " AND j.id=?", job);
  }

  void syncInterrupted() {
    db.update(
        UPDATE_STAGE
            + " AND s.status='RUNNING' AND j.status='FAILED' AND"
            + " j.error_code='WORKER_INTERRUPTED'");
  }
}
