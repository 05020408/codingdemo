package cn.review.question;

import cn.review.common.ApiException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SingleChoicePractice {
  public record Start(QuestionBank.Origin origin, String material, String focus, int count) {}

  public record Submission(String optionId, boolean skip) {}

  public record Feedback(
      String selectedId,
      String correctId,
      String explanation,
      List<QuestionBank.SourcePage> pages) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Item(
      int position,
      String questionId,
      int version,
      String stem,
      List<QuestionBank.Option> options,
      String outcome,
      Feedback feedback) {}

  public record Score(
      int graded, int correct, int skipped, int ungraded, int pending, Integer percent) {}

  public record Session(String id, boolean finished, List<Item> items, Score score) {}

  public record HistoryItem(
      String id, Instant createdAt, boolean finished, int total, int completed) {}

  private record Header(
      String origin, String material, String focus, int count, boolean finished) {}

  private final JdbcTemplate db;
  private final NamedParameterJdbcTemplate named;
  private final ObjectMapper json;
  private final QuestionBank bank;

  public SingleChoicePractice(JdbcTemplate db, ObjectMapper json, QuestionBank bank) {
    this.db = db;
    this.named = new NamedParameterJdbcTemplate(db);
    this.json = json;
    this.bank = bank;
  }

  private static ApiException invalid(String text) {
    return new ApiException(400, "VALIDATION_FAILED", text);
  }

  private Optional<Header> header(String course, String id) {
    return db
        .query(
            """
SELECT origin_filter,material_filter,focus_filter,requested_count,finished_at IS NOT NULL
FROM practice_sessions WHERE course_id=? AND id=?
""",
            (rs, n) ->
                new Header(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getInt(4),
                    rs.getBoolean(5)),
            course,
            id)
        .stream()
        .findFirst();
  }

  @Transactional
  public Session start(String owner, String course, String id, Start input) {
    bank.course(owner, course, true);
    if (input == null || input.count() < 1 || input.count() > 100) throw invalid("请选择 1 至 100 道题");
    String origin = input.origin() == null ? "" : input.origin().name();
    String material = ApiException.text(input.material(), "课件标识", 0, 36);
    String focus = ApiException.text(input.focus(), "重点标识", 0, 36);
    var previous = header(course, id);
    if (previous.isPresent()) {
      var h = previous.get();
      if (!h.origin().equals(origin)
          || !h.material().equals(material)
          || !h.focus().equals(focus)
          || h.count() != input.count()) throw ApiException.conflict();
      return view(course, id, h.finished());
    }
    db.update(
        "INSERT INTO"
            + " practice_sessions(course_id,id,origin_filter,material_filter,focus_filter,requested_count)"
            + " VALUES(?,?,?,?,?,?)",
        course,
        id,
        origin,
        material,
        focus,
        input.count());
    int added =
        named.update(
            """
INSERT INTO practice_items(course_id,practice_id,position_no,question_id,version)
SELECT :course,:id,ROW_NUMBER() OVER (ORDER BY RAND()) AS pos,q.id,q.version FROM questions q
"""
                + QuestionBank.FILTER_SCOPE
                + " AND q.kind='SINGLE' ORDER BY pos LIMIT :count",
            Map.of(
                "course",
                course,
                "id",
                id,
                "origin",
                origin,
                "material",
                material,
                "focus",
                focus,
                "count",
                input.count()));
    if (added == 0) throw new ApiException(422, "NO_SINGLE_QUESTIONS", "当前筛选范围内没有单选题");
    return view(course, id, false);
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Session get(String owner, String course, String id) {
    bank.course(owner, course, false);
    return view(course, id, header(course, id).orElseThrow(ApiException::missing).finished());
  }

  @Transactional(readOnly = true)
  public List<HistoryItem> history(String owner, String course, int page) {
    bank.course(owner, course, false);
    if (page < 1 || page > 1000000) throw invalid("页码无效");
    return db.query(
        """
SELECT s.id,s.created_at,s.finished_at IS NOT NULL,COUNT(*),SUM(i.outcome<>'PENDING')
FROM practice_sessions s JOIN practice_items i ON i.course_id=s.course_id AND i.practice_id=s.id
WHERE s.course_id=? GROUP BY s.course_id,s.id ORDER BY s.created_at DESC,s.id DESC LIMIT 10 OFFSET ?
""",
        (rs, n) ->
            new HistoryItem(
                rs.getString(1),
                rs.getTimestamp(2).toInstant(),
                rs.getBoolean(3),
                rs.getInt(4),
                rs.getInt(5)),
        course,
        (page - 1) * 10);
  }

  private List<QuestionBank.Option> options(String value) {
    try {
      return json.readValue(value, new TypeReference<List<QuestionBank.Option>>() {});
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException(ex);
    }
  }

  private static final String VERSION_JOIN =
      """
FROM practice_items i JOIN question_versions v ON v.question_id=i.question_id AND v.version=i.version
WHERE i.course_id=? AND i.practice_id=?
""";

  private Session view(String course, String id, boolean finished) {
    Map<Integer, List<QuestionBank.SourcePage>> pages = new HashMap<>();
    db.query(
        """
        SELECT i.position_no,p.material_id,p.material_name,p.page_no,
          (m.status='ACTIVE' AND m.mapping_status='VERIFIED' AND m.pdf_asset_id IS NOT NULL
          AND s.id IS NOT NULL AND s.deleted_at IS NULL AND s.page_no=p.page_no) AS available
        FROM practice_items i JOIN question_pages p ON p.question_id=i.question_id
        LEFT JOIN materials m ON m.id=p.material_id LEFT JOIN slides s ON s.id=p.slide_id
        WHERE i.course_id=? AND i.practice_id=? AND i.selected_id IS NOT NULL
        ORDER BY i.position_no,p.material_name,p.material_id,p.page_no
        """,
        rs -> {
          pages
              .computeIfAbsent(rs.getInt(1), p -> new ArrayList<>())
              .add(
                  new QuestionBank.SourcePage(
                      rs.getString(2), rs.getString(3), rs.getInt(4), rs.getBoolean(5)));
        },
        course,
        id);
    var items =
        db.query(
            """
SELECT i.position_no,i.question_id,i.version,i.outcome,i.selected_id,v.stem,v.options_json,
  IF(i.selected_id IS NULL,NULL,v.answer) AS answer,IF(i.selected_id IS NULL,NULL,v.explanation) AS explanation
"""
                + VERSION_JOIN
                + " ORDER BY i.position_no",
            (rs, n) -> {
              int pos = rs.getInt("position_no");
              var choices = options(rs.getString("options_json"));
              Collections.shuffle(
                  choices, new Random(UUID.fromString(id).getLeastSignificantBits() ^ pos));
              String selected = rs.getString("selected_id");
              Feedback feedback =
                  selected == null
                      ? null
                      : new Feedback(
                          selected,
                          rs.getString("answer"),
                          rs.getString("explanation"),
                          pages.getOrDefault(pos, List.of()));
              return new Item(
                  pos,
                  rs.getString("question_id"),
                  rs.getInt("version"),
                  rs.getString("stem"),
                  choices,
                  rs.getString("outcome"),
                  feedback);
            },
            course,
            id);
    int correct = 0, graded = 0, skipped = 0, ungraded = 0, pending = 0;
    for (var item : items) {
      switch (item.outcome()) {
        case "CORRECT" -> {
          correct++;
          graded++;
        }
        case "INCORRECT" -> graded++;
        case "SKIPPED" -> skipped++;
        case "UNGRADED" -> ungraded++;
        case "PENDING" -> pending++;
        default -> throw new IllegalStateException("Unknown outcome");
      }
    }
    return new Session(
        id,
        finished,
        items,
        new Score(
            graded,
            correct,
            skipped,
            ungraded,
            pending,
            graded == 0 ? null : (int) Math.round(100.0 * correct / graded)));
  }

  @Transactional
  public Session submit(String owner, String course, String id, int position, Submission input) {
    bank.course(owner, course, true);
    var h = header(course, id).orElseThrow(ApiException::missing);
    if (input == null
        || (input.skip() && input.optionId() != null)
        || (!input.skip() && (input.optionId() == null || input.optionId().isBlank())))
      throw invalid("请选择一个选项，或跳过本题");
    var rows =
        db.queryForList(
            "SELECT i.outcome,i.selected_id,v.answer,v.options_json "
                + VERSION_JOIN
                + " AND i.position_no=?",
            course,
            id,
            position);
    if (rows.isEmpty()) throw ApiException.missing();
    var row = rows.get(0);
    String old = (String) row.get("outcome");
    if (!old.equals("PENDING")) {
      if ((input.skip() && old.equals("SKIPPED"))
          || (!input.skip() && input.optionId().equals(row.get("selected_id"))))
        return view(course, id, h.finished());
      throw new ApiException(409, "ALREADY_SUBMITTED", "本题已在另一窗口处理，请刷新查看");
    }
    if (h.finished()) throw new ApiException(409, "PRACTICE_FINISHED", "练习已经结束");
    String outcome = "SKIPPED";
    if (!input.skip()) {
      if (options((String) row.get("options_json")).stream()
          .noneMatch(o -> o.id().equals(input.optionId()))) throw invalid("所选选项不属于本题版本");
      String correct = (String) row.get("answer");
      outcome =
          correct.isEmpty()
              ? "UNGRADED"
              : correct.equals(input.optionId()) ? "CORRECT" : "INCORRECT";
    }
    db.update(
        """
        UPDATE practice_items SET outcome=?,selected_id=?,submitted_at=CURRENT_TIMESTAMP(3)
        WHERE course_id=? AND practice_id=? AND position_no=?
        """,
        outcome,
        input.optionId(),
        course,
        id,
        position);
    int remaining =
        db.queryForObject(
            "SELECT COUNT(*) FROM practice_items WHERE course_id=? AND practice_id=? AND"
                + " outcome='PENDING'",
            Integer.class,
            course,
            id);
    if (remaining == 0) markFinished(course, id);
    return view(course, id, remaining == 0);
  }

  private void markFinished(String course, String id) {
    db.update(
        "UPDATE practice_sessions SET finished_at=CURRENT_TIMESTAMP(3) WHERE course_id=? AND id=?"
            + " AND finished_at IS NULL",
        course,
        id);
  }

  @Transactional
  public Session finish(String owner, String course, String id) {
    bank.course(owner, course, true);
    header(course, id).orElseThrow(ApiException::missing);
    markFinished(course, id);
    return view(course, id, true);
  }
}
