package cn.review.question;

import cn.review.common.ApiException;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class MistakeBook {
  record Item(
      String id,
      QuestionBank.Kind kind,
      QuestionBank.Origin origin,
      String stem,
      int wrongCount,
      Instant lastWrongAt,
      boolean deleted, String recentResult) {}

  record Listing(List<Item> items, long total, long singleCount, long shortCount) {}

  record FocusCount(String focus, int practiced, int active, int historical, Instant lastWrongAt) {}
  record FocusMistake(String id, QuestionBank.Kind kind, String stem, int wrongCount,
      boolean active, boolean deleted, String recentResult, String practiceId, int position) {}

  // Orphaned questions and questions without a focus share the final group.
  private static final String FOCUS_JOIN = """
      LEFT JOIN focus_items f ON f.id=q.focus_id AND f.course_id=q.course_id AND f.deleted_at IS NULL
      """;

  @Transactional(readOnly = true)
  public List<FocusCount> focusCounts(String owner, String course) {
    bank.course(owner, course, false);
    return db.query("""
        SELECT f.id,COUNT(g.question_id),COUNT(CASE WHEN m.active THEN 1 END),
          COUNT(m.question_id),MAX(m.last_wrong_at)
        FROM questions q LEFT JOIN question_mistakes m ON m.question_id=q.id
        LEFT JOIN (SELECT DISTINCT question_id FROM practice_items
                   WHERE course_id=? AND outcome IN ('CORRECT','INCORRECT','RATED')) g ON g.question_id=q.id
        """ + FOCUS_JOIN + "WHERE q.course_id=? GROUP BY f.id",
        (r,n) -> new FocusCount(r.getString(1),r.getInt(2),r.getInt(3),r.getInt(4),
            r.getTimestamp(5) == null ? null : r.getTimestamp(5).toInstant()), course, course);
  }

  @Transactional(readOnly = true)
  public List<FocusMistake> focusMistakes(String owner, String course, String focus) {
    bank.course(owner, course, false);
    return db.query("""
        SELECT q.id,q.kind,v.stem,m.wrong_count,m.active,q.deleted,
               COALESCE(i.self_rating,i.outcome),i.practice_id,i.position_no
        FROM questions q JOIN question_mistakes m ON m.question_id=q.id
        JOIN question_versions v ON v.question_id=q.id AND v.version=q.version
        """ + FOCUS_JOIN + """
        LEFT JOIN LATERAL (
            SELECT a.self_rating,a.outcome,a.practice_id,a.position_no FROM practice_items a
            WHERE a.course_id=q.course_id AND a.question_id=q.id AND a.outcome IN ('CORRECT','INCORRECT','RATED')
            ORDER BY COALESCE(a.rated_at,a.submitted_at) DESC,a.practice_id DESC LIMIT 1
        ) i ON TRUE
        WHERE q.course_id=? AND f.id <=> ? ORDER BY m.active DESC,m.last_wrong_at DESC,q.id
        """, (r,n) -> new FocusMistake(r.getString(1),QuestionBank.Kind.valueOf(r.getString(2)),
            r.getString(3),r.getInt(4),r.getBoolean(5),r.getBoolean(6),r.getString(7),
            r.getString(8),r.getInt(9)), course, focus);
  }

  record Attempt(
      String practiceId, int position, int version, Instant time, String outcome, String rating) {}

  record Dismiss(Integer expectedCount) {}

  private final JdbcTemplate db;
  private final QuestionBank bank;

  MistakeBook(JdbcTemplate db, QuestionBank bank) {
    this.db = db;
    this.bank = bank;
  }

  // The caller already holds the course lock and has made a new, terminal grading decision.
  void record(String course, String practice, int position) {
    db.update(
        """
INSERT INTO question_mistakes(question_id,wrong_count,last_wrong_at)
SELECT question_id,1,COALESCE(rated_at,submitted_at) FROM practice_items
WHERE course_id=? AND practice_id=? AND position_no=?
ON DUPLICATE KEY UPDATE wrong_count=wrong_count+1, active=TRUE,last_wrong_at=CURRENT_TIMESTAMP(3)
""",
        course,
        practice,
        position);
  }

  private static int offset(int page, int size) {
    if (page < 1 || page > 1_000_000) throw new ApiException(400, "INVALID_PAGE", "页码无效");
    return (page - 1) * size;
  }

  private static final String ACTIVE =
      """
      FROM questions q JOIN question_mistakes m ON m.question_id=q.id AND m.active
      """;

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Listing list(String owner, String course, int page, QuestionBank.Kind kind) {
    String filter=kind==null ? "" : kind.name();
    bank.course(owner, course, false);
    long[] totals =
        db.queryForObject(
            "SELECT COUNT(CASE WHEN ?='' OR q.kind=? THEN 1 END),COUNT(CASE WHEN NOT q.deleted AND q.kind='SINGLE' THEN 1 END),"
                + "COUNT(CASE WHEN NOT q.deleted AND q.kind='SHORT' THEN 1 END) "
                + ACTIVE
                + " WHERE q.course_id=?",
            (rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)},
            filter,filter,course);
    var items =
        db.query(
            """
            SELECT q.id,q.kind,q.origin,v.stem,m.wrong_count,m.last_wrong_at,q.deleted,
              (SELECT COALESCE(i.self_rating,i.outcome) FROM practice_items i WHERE i.course_id=q.course_id
               AND i.question_id=q.id AND i.submitted_at IS NOT NULL
               ORDER BY COALESCE(i.rated_at,i.submitted_at) DESC,i.practice_id DESC LIMIT 1) recent_result
            """
                + ACTIVE
                + """
                  JOIN question_versions v ON v.question_id=q.id AND v.version=q.version
                  WHERE q.course_id=? AND (?='' OR q.kind=?) ORDER BY m.last_wrong_at DESC,q.id LIMIT 20 OFFSET ?
                  """,
            (rs, n) ->
                new Item(
                    rs.getString(1),
                    QuestionBank.Kind.valueOf(rs.getString(2)),
                    QuestionBank.Origin.valueOf(rs.getString(3)),
                    rs.getString(4),
                    rs.getInt(5),
                    rs.getTimestamp(6).toInstant(),
                    rs.getBoolean(7),rs.getString(8)),
            course,filter,filter,
            offset(page, 20));
    return new Listing(items, totals[0], totals[1], totals[2]);
  }

  private int wrongCount(String course, String question) {
    return db
        .query(
            """
            SELECT m.wrong_count FROM question_mistakes m JOIN questions q ON q.id=m.question_id
            WHERE q.course_id=? AND q.id=?
            """,
            (rs, n) -> rs.getInt(1),
            course,
            question)
        .stream()
        .findFirst()
        .orElseThrow(ApiException::missing);
  }

  @Transactional(readOnly = true)
  public List<Attempt> attempts(String owner, String course, String question, int page) {
    bank.course(owner, course, false);
    wrongCount(course, question);
    return db.query(
        """
SELECT practice_id,position_no,version,COALESCE(rated_at,submitted_at) AS event_at,outcome,self_rating
FROM practice_items WHERE course_id=? AND question_id=? AND submitted_at IS NOT NULL
ORDER BY event_at DESC,practice_id DESC LIMIT 10 OFFSET ?
""",
        (rs, n) ->
            new Attempt(
                rs.getString(1),
                rs.getInt(2),
                rs.getInt(3),
                rs.getTimestamp(4).toInstant(),
                rs.getString(5),
                rs.getString(6)),
        course,
        question,
        offset(page, 10));
  }

  @Transactional
  public void dismiss(String owner, String course, String question, Dismiss input) {
    bank.course(owner, course, true);
    if (input == null || input.expectedCount() == null || input.expectedCount() < 1)
      throw new ApiException(400, "VALIDATION_FAILED", "缺少待移出记录的次数");
    if (wrongCount(course, question) != input.expectedCount())
      throw new ApiException(409, "MISTAKE_CHANGED", "这道题有新的错题记录，请查看后再移出");
    db.update("UPDATE question_mistakes SET active=FALSE WHERE question_id=?", question);
  }
}
