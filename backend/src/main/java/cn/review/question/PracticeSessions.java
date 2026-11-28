package cn.review.question;

import cn.review.common.ApiException;
import cn.review.question.QuestionBank.Kind;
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
public class PracticeSessions {
  public record Start(
      QuestionBank.Origin origin, String material, String focus, int count, String mistakeScope, boolean favoritesOnly) {}

  public record Submission(String optionId, boolean skip) {}

  public enum Rating {
    UNFAMILIAR,
    PARTIAL,
    MASTERED
  }

  public record AnswerInput(String text, Integer expectedVersion) {}

  public record SelfAssessment(Rating rating) {}

  public record Written(String text, int draftVersion, boolean hasReference, Rating rating) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Feedback(
      String selectedId,
      String correctId,
      String reference,
      String explanation,
      List<QuestionBank.SourcePage> pages) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Item(
      int position,
      String questionId,
      int version,
      String stem,
      boolean favorite,
      boolean deleted, int mistakeCount, boolean canResolveMistake,
      List<QuestionBank.Option> options,
      String outcome,
      Written written,
      Feedback feedback) {}

  public record Score(
      int graded, int correct, int skipped, int ungraded, int pending, Integer percent) {}

  public record Session(String id, Kind kind, boolean finished, List<Item> items, Score score) {}

  public record HistoryItem(
      String id, Kind kind, Instant createdAt, boolean finished, int total, int completed) {}

  private record Header(
      Kind kind,
      String origin,
      String material,
      String focus,
      int count,
      boolean finished,
      String mistakeScope, boolean favoritesOnly) {}

  private final JdbcTemplate db;
  private final NamedParameterJdbcTemplate named;
  private final ObjectMapper json;
  private final QuestionBank bank;

  private final MistakeBook mistakes;

  public PracticeSessions(
      JdbcTemplate db, ObjectMapper json, QuestionBank bank, MistakeBook mistakes) {
    this.mistakes = mistakes;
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
SELECT origin_filter,material_filter,focus_filter,requested_count,finished_at IS NOT NULL,kind,mistake_scope,favorites_only
FROM practice_sessions WHERE course_id=? AND id=?
""",
            (rs, n) ->
                new Header(
                    Kind.valueOf(rs.getString(6)),
                    rs.getString(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getInt(4),
                    rs.getBoolean(5),
                    rs.getString(7),rs.getBoolean(8)),
            course,
            id)
        .stream()
        .findFirst();
  }

  private Header requireHeader(String course, String id, Kind kind) {
    return header(course, id).filter(h -> h.kind() == kind).orElseThrow(ApiException::missing);
  }

  @Transactional
  public Session start(String owner, String course, String id, Kind kind, Start input) {
    bank.course(owner, course, true);
    if (input == null || input.count() < 1 || input.count() > 100) throw invalid("请选择 1 至 100 道题");
    String origin = input.origin() == null ? "" : input.origin().name();
    String material = ApiException.text(input.material(), "课件标识", 0, 36);
    String focus = ApiException.text(input.focus(), "重点标识", 0, 36);
    String scope = ApiException.text(input.mistakeScope(), "错题范围", 0, 36);
    if (!scope.isEmpty()
        && !scope.equals("ALL")
        && !scope.matches("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))
      throw invalid("错题范围无效");
    var previous = header(course, id);
    if (previous.isPresent()) {
      var h = previous.get();
      if (h.kind() != kind
          || !h.origin().equals(origin)
          || !h.material().equals(material)
          || !h.focus().equals(focus)
          || h.count() != input.count()
          || h.favoritesOnly() != input.favoritesOnly()
          || !h.mistakeScope().equals(scope)) throw ApiException.conflict();
      return view(course, id, kind, h.finished());
    }
    db.update(
        "INSERT INTO"
            + " practice_sessions(course_id,id,origin_filter,material_filter,focus_filter,requested_count,kind,mistake_scope,favorites_only)"
            + " VALUES(?,?,?,?,?,?,?,?,?)",
        course,
        id,
        origin,
        material,
        focus,
        input.count(),
        kind.name(),
        scope,input.favoritesOnly());
    int added =
        named.update(
            """
INSERT INTO practice_items(course_id,practice_id,position_no,question_id,version)
SELECT :course,:id,ROW_NUMBER() OVER (ORDER BY RAND()) AS pos,q.id,q.version FROM questions q
"""
                + (scope.isEmpty()
                    ? ""
                    : " JOIN question_mistakes m ON m.question_id=q.id AND m.active ")
                + QuestionBank.FILTER_SCOPE
                + " AND NOT q.deleted"
                + (input.favoritesOnly() ? " AND q.favorite" : "")
                + (scope.isEmpty() || scope.equals("ALL") ? "" : " AND q.id=:mistake ")
                + " AND q.kind=:kind ORDER BY pos LIMIT :count",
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
                "kind",
                kind.name(),
                "mistake",
                scope,
                "count",
                input.count()));
    if (added == 0)
      throw new ApiException(
          422,
          "NO_" + kind.name() + "_QUESTIONS",
          kind == Kind.SHORT ? "当前筛选范围内没有简答题" : "当前筛选范围内没有单选题");
    return view(course, id, kind, false);
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Session get(String owner, String course, String id, Kind kind) {
    bank.course(owner, course, false);
    return view(course, id, kind, requireHeader(course, id, kind).finished());
  }

  @Transactional(readOnly = true)
  public List<HistoryItem> history(String owner, String course, Kind kind, int page) {
    bank.course(owner, course, false);
    if (page < 1 || page > 1000000) throw invalid("页码无效");
    return db.query(
        """
SELECT s.id,s.created_at,s.finished_at IS NOT NULL,COUNT(*),SUM(i.outcome NOT IN ('PENDING','REVEALED')),s.kind
FROM practice_sessions s JOIN practice_items i ON i.course_id=s.course_id AND i.practice_id=s.id
WHERE s.course_id=? AND (? IS NULL OR s.kind=?) GROUP BY s.course_id,s.id ORDER BY s.created_at DESC,s.id DESC LIMIT 10 OFFSET ?
""",
        (rs, n) ->
            new HistoryItem(
                rs.getString(1),
                Kind.valueOf(rs.getString(6)),
                rs.getTimestamp(2).toInstant(),
                rs.getBoolean(3),
                rs.getInt(4),
                rs.getInt(5)),
        course,
        kind == null ? null : kind.name(),
        kind == null ? null : kind.name(),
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
JOIN questions q ON q.id=i.question_id
LEFT JOIN question_mistakes m ON m.question_id=i.question_id AND m.active
WHERE i.course_id=? AND i.practice_id=?
""";

  private Session view(String course, String id, Kind kind, boolean finished) {
    Map<Integer, List<QuestionBank.SourcePage>> pages = new HashMap<>();
    db.query(
        """
SELECT i.position_no,p.material_id,p.material_name,p.page_no,
  (m.status='ACTIVE' AND m.mapping_status='VERIFIED' AND m.pdf_asset_id IS NOT NULL
  AND s.id IS NOT NULL AND s.deleted_at IS NULL AND s.page_no=p.page_no) AS available
FROM practice_items i JOIN question_pages p ON p.question_id=i.question_id
LEFT JOIN materials m ON m.id=p.material_id LEFT JOIN slides s ON s.id=p.slide_id
WHERE i.course_id=? AND i.practice_id=? AND (i.selected_id IS NOT NULL OR i.outcome IN ('REVEALED','RATED'))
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
SELECT i.position_no,i.question_id,i.version,i.outcome,i.selected_id,v.stem,v.options_json,q.favorite,q.deleted,COALESCE(m.wrong_count,0) mistake_count,
  (NOT q.deleted AND m.last_wrong_at <= COALESCE(i.rated_at,i.submitted_at) AND (i.outcome='CORRECT' OR i.self_rating='MASTERED')) can_resolve,
  i.answer_text,i.draft_version,i.self_rating,(v.answer <> '') AS has_reference,
  IF(i.selected_id IS NOT NULL OR i.outcome IN ('REVEALED','RATED'),v.answer,NULL) AS answer,
  IF(i.selected_id IS NOT NULL OR i.outcome IN ('REVEALED','RATED'),v.explanation,NULL) AS explanation
"""
                + VERSION_JOIN
                + " ORDER BY i.position_no",
            (rs, n) -> {
              int pos = rs.getInt("position_no");
              var choices = options(rs.getString("options_json"));
              Collections.shuffle(
                  choices, new Random(UUID.fromString(id).getLeastSignificantBits() ^ pos));
              String selected = rs.getString("selected_id");
              boolean shortAnswer = kind == Kind.SHORT;
              String rating = rs.getString("self_rating");
              Written written =
                  shortAnswer
                      ? new Written(
                          Objects.toString(rs.getString("answer_text"), ""),
                          rs.getInt("draft_version"),
                          rs.getBoolean("has_reference"),
                          rating == null ? null : Rating.valueOf(rating))
                      : null;
              Feedback feedback =
                  rs.getString("answer") == null
                      ? null
                      : new Feedback(
                          selected,
                          shortAnswer ? null : rs.getString("answer"),
                          shortAnswer ? rs.getString("answer") : null,
                          rs.getString("explanation"),
                          pages.getOrDefault(pos, List.of()));
              return new Item(
                  pos,
                  rs.getString("question_id"),
                  rs.getInt("version"),
                  rs.getString("stem"),rs.getBoolean("favorite"),rs.getBoolean("deleted"),
                  rs.getInt("mistake_count"),rs.getBoolean("can_resolve"),choices,
                  rs.getString("outcome"),
                  written,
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
        case "REVEALED", "RATED" -> {
          /* Self-assessment is independent of objective scoring. */
        }
        default -> throw new IllegalStateException("Unknown outcome");
      }
    }
    return new Session(
        id,
        kind,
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
    Kind kind = Kind.SINGLE;
    var h = requireHeader(course, id, kind);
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
        return view(course, id, kind, h.finished());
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
    if (outcome.equals("INCORRECT")) mistakes.record(course, id, position);
    return afterItem(course, id, kind);
  }

  private Session afterItem(String course, String id, Kind kind) {
    int remaining =
        db.queryForObject(
            "SELECT COUNT(*) FROM practice_items WHERE course_id=? AND practice_id=? AND outcome IN"
                + " ('PENDING','REVEALED')",
            Integer.class,
            course,
            id);
    if (remaining == 0) markFinished(course, id);
    return view(course, id, kind, remaining == 0);
  }

  private record ShortRow(
      String outcome, String text, int revision, String rating, boolean finished) {}

  private ShortRow lockShortItem(String owner, String course, String id, int position) {
    bank.course(owner, course, true);
    var h = requireHeader(course, id, Kind.SHORT);
    return db
        .query(
            """
            SELECT outcome,COALESCE(answer_text,''),draft_version,self_rating FROM practice_items
            WHERE course_id=? AND practice_id=? AND position_no=?
            """,
            (rs, n) ->
                new ShortRow(
                    rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4), h.finished()),
            course,
            id,
            position)
        .stream()
        .findFirst()
        .orElseThrow(ApiException::missing);
  }

  private static void validateText(AnswerInput input) {
    if (input == null
        || input.text() == null
        || input.expectedVersion() == null
        || input.expectedVersion() < 0) throw invalid("请提供回答与草稿版本");
    if (input.text().length() > 16000) throw invalid("每题回答最多 16000 个字符");
  }

  private static void requireEditable(ShortRow row, AnswerInput input) {
    if (row.finished() || !row.outcome().equals("PENDING"))
      throw new ApiException(409, "ANSWER_LOCKED", "这道题已结束编辑，请查看最新记录");
    if (row.revision() != input.expectedVersion())
      throw new ApiException(409, "DRAFT_CONFLICT", "草稿已在其他窗口更新，请核对最新内容");
  }

  public record DraftReceipt(int draftVersion) {}

  @Transactional
  public DraftReceipt draft(
      String owner, String course, String id, int position, AnswerInput input) {
    var row = lockShortItem(owner, course, id, position);
    validateText(input);
    if (row.outcome().equals("PENDING") && !row.finished() && row.text().equals(input.text()))
      return new DraftReceipt(row.revision());
    requireEditable(row, input);
    db.update(
        """
UPDATE practice_items SET answer_text=?,draft_version=draft_version+1,draft_saved_at=CURRENT_TIMESTAMP(3)
WHERE course_id=? AND practice_id=? AND position_no=?
""",
        input.text(),
        course,
        id,
        position);
    return new DraftReceipt(row.revision() + 1);
  }

  @Transactional
  public Session submitWritten(
      String owner, String course, String id, int position, AnswerInput input, boolean skip) {
    var row = lockShortItem(owner, course, id, position);
    validateText(input);
    if (!skip && input.text().isBlank()) throw invalid("请先填写回答");
    boolean replay =
        skip
            ? row.outcome().equals("SKIPPED")
            : row.outcome().equals("REVEALED") || row.outcome().equals("RATED");
    if (replay && row.text().equals(input.text()))
      return view(course, id, Kind.SHORT, row.finished());
    requireEditable(row, input);
    db.update(
        """
UPDATE practice_items SET answer_text=?,draft_version=draft_version+1,outcome=?,submitted_at=CURRENT_TIMESTAMP(3)
WHERE course_id=? AND practice_id=? AND position_no=?
""",
        input.text(),
        skip ? "SKIPPED" : "REVEALED",
        course,
        id,
        position);
    return afterItem(course, id, Kind.SHORT);
  }

  @Transactional
  public Session rate(String owner, String course, String id, int position, SelfAssessment input) {
    var row = lockShortItem(owner, course, id, position);
    if (input == null || input.rating() == null) throw invalid("请选择掌握程度");
    if (input.rating().name().equals(row.rating()))
      return view(course, id, Kind.SHORT, row.finished());
    if (row.finished() || !row.outcome().equals("REVEALED"))
      throw new ApiException(409, "RATING_UNAVAILABLE", "请在提交回答后完成一次自评");
    db.update(
        """
        UPDATE practice_items SET outcome='RATED',self_rating=?,rated_at=CURRENT_TIMESTAMP(3)
        WHERE course_id=? AND practice_id=? AND position_no=?
        """,
        input.rating().name(),
        course,
        id,
        position);
    if (input.rating() == Rating.UNFAMILIAR || input.rating() == Rating.PARTIAL)
      mistakes.record(course, id, position);
    return afterItem(course, id, Kind.SHORT);
  }

  private void markFinished(String course, String id) {
    db.update(
        "UPDATE practice_sessions SET finished_at=CURRENT_TIMESTAMP(3) WHERE course_id=? AND id=?"
            + " AND finished_at IS NULL",
        course,
        id);
  }

  @Transactional
  public Session finish(String owner, String course, String id, Kind kind) {
    bank.course(owner, course, true);
    requireHeader(course, id, kind);
    markFinished(course, id);
    return view(course, id, kind, true);
  }
}
