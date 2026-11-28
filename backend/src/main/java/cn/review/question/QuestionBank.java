package cn.review.question;

import cn.review.common.ApiException;
import cn.review.course.CourseMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QuestionBank {
  public enum Origin {
    MATERIAL,
    FOCUS,
    UPLOAD
  }

  public enum Kind {
    SINGLE,
    SHORT
  }

  public record Option(String id, String text) {}

  // SINGLE answers use the persistent option ID; an empty uploaded answer means unknown.
  public record Body(String stem, List<Option> options, String answer, String explanation) {}

  public record Source(
      Origin origin,
      String key,
      String focusId,
      List<String> slideIds,
      String fileName,
      String filePosition) {}

  public record Edit(int expectedVersion, Body body) {}

  public record Item(String id, Kind kind, Origin origin, String stem, int version, boolean favorite, boolean deleted) {}

  public record Filter(String id, String label) {}

  public record Listing(
      List<Item> items,
      long total,
      long singleCount,
      long shortCount,
      int page,
      int size,
      List<Filter> materials,
      List<Filter> focuses) {}

  public record SourcePage(String materialId, String materialName, int pageNo, boolean available) {}

  public record Detail(
      Item item,
      Body body,
      String focusId,
      String focusLabel,
      boolean focusAvailable,
      String fileName,
      String filePosition,
      List<SourcePage> pages) {}

  private final JdbcTemplate db;
  private final NamedParameterJdbcTemplate named;
  private final CourseMapper courses;
  private final ObjectMapper json;

  public QuestionBank(JdbcTemplate db, CourseMapper courses, ObjectMapper json) {
    this.db = db;
    this.named = new NamedParameterJdbcTemplate(db);
    this.courses = courses;
    this.json = json;
  }

  void course(String owner, String course, boolean lock) {
    var row = lock ? courses.lock(course, owner) : courses.byOwner(course, owner);
    if (row == null || !"ACTIVE".equals(row.status())) throw ApiException.missing();
  }

  private static ApiException invalid(String message) {
    return new ApiException(400, "VALIDATION_FAILED", message);
  }

  Body validate(Kind kind, Origin origin, Body body) {
    if (kind == null || body == null) throw invalid("缺少题型或题目正文");
    String stem = ApiException.text(body.stem(), "题干", 1, 8000);
    String explanation = ApiException.text(body.explanation(), "解析", 0, 8000);
    String answer = ApiException.text(body.answer(), "答案", origin == Origin.UPLOAD ? 0 : 1, 8000);
    var options = body.options() == null ? List.<Option>of() : body.options();
    if (kind == Kind.SHORT && !options.isEmpty()) throw invalid("简答题不能包含选项");
    if (kind == Kind.SINGLE && (options.size() < 2 || options.size() > 10))
      throw invalid("单选题应有 2 至 10 个选项");
    Set<String> ids = new HashSet<>(), texts = new HashSet<>();
    List<Option> clean = new ArrayList<>();
    for (var option : options) {
      if (option == null
          || option.id() == null
          || !option.id().matches("[A-Za-z0-9_-]{1,64}")
          || !ids.add(option.id())) throw invalid("选项标识无效或重复");
      String text = ApiException.text(option.text(), "选项", 1, 2000);
      if (!texts.add(text)) throw invalid("选项内容不能重复");
      clean.add(new Option(option.id(), text));
    }
    if (kind == Kind.SINGLE && !answer.isEmpty() && !ids.contains(answer))
      throw invalid("正确答案必须是现有选项");
    return new Body(stem, clean, answer, explanation);
  }

  // Called by a producer after validation/generation or explicit import confirmation.
  @Transactional
  public String publish(String owner, String course, Kind kind, Body body, Source source) {
    course(owner, course, true);
    if (source == null || source.origin() == null) throw invalid("缺少题目来源");
    String key = ApiException.text(source.key(), "题源标识", 1, 160);
    var prior =
        db.queryForList(
            "SELECT id FROM questions WHERE course_id=? AND origin=? AND source_key=?",
            String.class,
            course,
            source.origin().name(),
            key);
    if (!prior.isEmpty()) return prior.get(0);
    var clean = validate(kind, source.origin(), body);
    var slides =
        source.slideIds() == null ? Set.<String>of() : new LinkedHashSet<>(source.slideIds());
    String focus = null, file = null, position = null;
    if (source.origin() == Origin.UPLOAD) {
      if (!slides.isEmpty() || source.focusId() != null) throw invalid("导入题应引用原文件位置");
      file = ApiException.text(source.fileName(), "文件名", 1, 255);
      position = ApiException.text(source.filePosition(), "原始位置", 1, 255);
    } else {
      if (slides.isEmpty()) throw invalid("生成题需要课件原页");
      if (source.origin() == Origin.FOCUS) {
        var labels =
            db.queryForList(
                "SELECT content FROM focus_items WHERE id=? AND course_id=? AND deleted_at IS NULL",
                String.class,
                source.focusId(),
                course);
        if (labels.isEmpty()) throw invalid("重点来源已失效");
        focus = labels.get(0);
      } else if (source.focusId() != null) throw invalid("课件题不能指定重点");
    }

    String id = UUID.randomUUID().toString();
    db.update(
        """
INSERT INTO questions(id,course_id,origin,source_key,kind,focus_id,focus_label,file_name,file_position)
VALUES(?,?,?,?,?,?,?,?,?)
""",
        id,
        course,
        source.origin().name(),
        key,
        kind.name(),
        source.focusId(),
        focus,
        file,
        position);
    Set<String> materials = new HashSet<>();
    for (String slide : slides) {
      var refs =
          db.query(
              """
SELECT m.id,m.display_name,s.page_no FROM slides s JOIN materials m ON m.id=s.material_id
WHERE s.id=? AND s.deleted_at IS NULL AND s.text_revision IS NOT NULL
  AND m.status='ACTIVE' AND (m.mapping_status='VERIFIED' OR ?) AND m.course_id=?
""",
              (rs, n) -> new SourcePage(rs.getString(1), rs.getString(2), rs.getInt(3), true),
              slide,
              source.origin() == Origin.MATERIAL,
              course);
      if (refs.isEmpty()) throw invalid("课件页尚未就绪、已失效或不属于当前课程");
      if (source.origin() == Origin.FOCUS
          && db.queryForObject(
                  """
SELECT COUNT(*) FROM focus_slide_links l JOIN focus_items f ON f.id=l.focus_id JOIN slides s ON s.id=l.slide_id
WHERE l.focus_id=? AND l.slide_id=? AND l.decision<>'REJECTED'
  AND l.matched_focus_revision=f.content_revision AND l.matched_text_revision=s.text_revision
""",
                  Integer.class,
                  source.focusId(),
                  slide)
              == 0) throw invalid("此页与重点没有有效关联");
      var ref = refs.get(0);
      materials.add(ref.materialId());
      db.update(
          "INSERT INTO question_pages(question_id,slide_id,material_id,material_name,page_no)"
              + " VALUES(?,?,?,?,?)",
          id,
          slide,
          ref.materialId(),
          ref.materialName(),
          ref.pageNo());
    }
    if (source.origin() == Origin.MATERIAL && materials.size() != 1) throw invalid("课件题只能引用同一份课件");
    insertVersion(id, 1, clean);
    return id;
  }

  private void insertVersion(String id, int version, Body body) {
    try {
      db.update(
          "INSERT INTO question_versions(question_id,version,stem,options_json,answer,explanation)"
              + " VALUES(?,?,?,?,?,?)",
          id,
          version,
          body.stem(),
          json.writeValueAsString(body.options()),
          body.answer(),
          body.explanation());
    } catch (JsonProcessingException error) {
      throw new IllegalStateException(error);
    }
  }

  private static final String CURRENT =
      " FROM questions q JOIN question_versions v ON v.question_id=q.id AND v.version=q.version ";

  private List<Option> readOptions(String value) {
    try {
      return json.readValue(value, new TypeReference<List<Option>>() {});
    } catch (JsonProcessingException error) {
      throw new IllegalStateException(error);
    }
  }

  Set<QuestionText> activeQuestionTexts(String course) {
    Set<QuestionText> texts = new HashSet<>();
    db.query("SELECT q.kind,v.stem,v.options_json" + CURRENT + "WHERE q.course_id=? AND NOT q.deleted",
        rs -> { texts.add(QuestionText.of(Kind.valueOf(rs.getString(1)),
            rs.getString(2), readOptions(rs.getString(3)))); }, course);
    return texts;
  }

  private Item item(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Item(
        rs.getString("id"),
        Kind.valueOf(rs.getString("kind")),
        Origin.valueOf(rs.getString("origin")),
        rs.getString("stem"),
        rs.getInt("version"), rs.getBoolean("favorite"), rs.getBoolean("deleted"));
  }

  @Transactional(readOnly = true)
  public Listing list(
      String owner,
      String course,
      Origin origin,
      String material,
      String focus,
      boolean favoritesOnly,
      int page,
      int size) {
    course(owner, course, false);
    if (page < 1 || page > 1000000 || size < 1 || size > 100) throw invalid("分页参数无效");
    var params =
        Map.of(
            "course",
            course,
            "origin",
            origin == null ? "" : origin.name(),
            "material",
            material,
            "focus",
            focus,
            "limit",
            size,
            "offset",
            (page - 1) * size);
    String scope = FILTER_SCOPE + (favoritesOnly ? " AND q.favorite" : " AND NOT q.deleted");
    var counts = named.queryForObject("""
        SELECT COUNT(*), COUNT(CASE WHEN NOT q.deleted AND q.kind='SINGLE' THEN 1 END),
            COUNT(CASE WHEN NOT q.deleted AND q.kind='SHORT' THEN 1 END)
        FROM questions q
        """ + scope, params, (rs,n) -> new long[]{rs.getLong(1),rs.getLong(2),rs.getLong(3)});
    var items =
        named.query(
            "SELECT q.id,q.kind,q.origin,v.stem,q.version,q.favorite,q.deleted"
                + CURRENT
                + scope
                + " ORDER BY q.updated_at DESC,q.id DESC LIMIT :limit OFFSET :offset",
            params,
            (rs, n) -> item(rs));
    var materials =
        db.query(
            """
SELECT p.material_id,MIN(p.material_name) AS label FROM question_pages p JOIN questions q ON q.id=p.question_id
WHERE q.course_id=? AND NOT q.deleted GROUP BY p.material_id ORDER BY label,p.material_id
""",
            (rs, n) -> new Filter(rs.getString(1), rs.getString(2)),
            course);
    var focuses =
        db.query(
            """
SELECT q.focus_id,COALESCE(MAX(f.content),MIN(q.focus_label)) AS label FROM questions q
LEFT JOIN focus_items f ON f.id=q.focus_id AND f.deleted_at IS NULL
WHERE q.course_id=? AND NOT q.deleted AND q.focus_id IS NOT NULL GROUP BY q.focus_id ORDER BY label,q.focus_id
""",
            (rs, n) -> new Filter(rs.getString(1), rs.getString(2)),
            course);
    return new Listing(items, counts[0], counts[1], counts[2], page, size, materials, focuses);
  }

  static final String FILTER_SCOPE = """
      WHERE q.course_id=:course AND (:origin='' OR q.origin=:origin)
        AND (:focus='' OR q.focus_id=:focus)
        AND (:material='' OR EXISTS (SELECT 1 FROM question_pages p WHERE p.question_id=q.id AND p.material_id=:material))
      """;

  @Transactional(readOnly = true)
  public Detail get(String owner, String course, String id) {
    course(owner, course, false);
    return detail(course, id);
  }

  private Detail detail(String course, String id) {
    var pages =
        db.query(
            """
SELECT p.material_id,p.material_name,p.page_no,
    (m.status='ACTIVE' AND m.mapping_status='VERIFIED' AND m.pdf_asset_id IS NOT NULL
     AND s.id IS NOT NULL AND s.deleted_at IS NULL AND s.page_no=p.page_no) AS available
FROM question_pages p JOIN questions q ON q.id=p.question_id
LEFT JOIN materials m ON m.id=p.material_id LEFT JOIN slides s ON s.id=p.slide_id
WHERE q.course_id=? AND q.id=? AND NOT q.deleted ORDER BY p.material_name,p.material_id,p.page_no
""",
            (rs, n) ->
                new SourcePage(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getBoolean(4)),
            course,
            id);
    var rows =
        db.query(
            "SELECT q.*,v.stem,v.options_json,v.answer,v.explanation,f.id AS live_focus"
                + CURRENT
                + "LEFT JOIN focus_items f ON f.id=q.focus_id AND f.deleted_at IS NULL WHERE"
                + " q.course_id=? AND q.id=? AND NOT q.deleted",
            (rs, n) -> {
              var item = item(rs);
              var body =
                  new Body(
                      item.stem(),
                      readOptions(rs.getString("options_json")),
                      rs.getString("answer"),
                      rs.getString("explanation"));
              return new Detail(
                  item,
                  body,
                  rs.getString("focus_id"),
                  rs.getString("focus_label"),
                  rs.getString("live_focus") != null,
                  rs.getString("file_name"),
                  rs.getString("file_position"),
                  pages);
            },
            course,
            id);
    if (rows.isEmpty()) throw ApiException.missing();
    return rows.get(0);
  }

  public record Favorite(Boolean favorite) {}

  @Transactional
  public Favorite favorite(String owner, String course, String id, Favorite input) {
    course(owner, course, true);
    if (input == null || input.favorite() == null) throw invalid("请指定收藏状态");
    boolean deleted = db.query("SELECT deleted FROM questions WHERE course_id=? AND id=?",
        (rs,n) -> rs.getBoolean(1),course,id).stream().findFirst().orElseThrow(ApiException::missing);
    if (deleted && input.favorite()) throw new ApiException(409,"QUESTION_DELETED","原题已删除，无法加入收藏");
    db.update("UPDATE questions SET favorite=? WHERE course_id=? AND id=?",input.favorite(),course,id);
    return input;
  }

  @Transactional
  public Detail edit(String owner, String course, String id, Edit edit) {
    course(owner, course, true);
    var current = detail(course, id);
    if (edit == null || edit.expectedVersion() < 1) throw invalid("缺少有效题目版本");
    var clean = validate(current.item().kind(), current.item().origin(), edit.body());
    if (current.body().equals(clean)) return current;
    if (current.item().version() != edit.expectedVersion()) throw ApiException.conflict();
    int version = current.item().version() + 1;
    insertVersion(id, version, clean);
    db.update(
        "UPDATE questions SET version=?,updated_at=CURRENT_TIMESTAMP(3) WHERE id=? AND course_id=?",
        version,
        id,
        course);
    return detail(course, id);
  }

  @Transactional
  public void delete(String owner, String course, String id, int expectedVersion) {
    course(owner, course, true);
    if (expectedVersion < 1) throw invalid("缺少有效题目版本");
    int changed =
        db.update(
            "UPDATE questions SET deleted=TRUE WHERE id=? AND course_id=? AND version=? AND NOT"
                + " deleted",
            id,
            course,
            expectedVersion);
    if (changed == 0
        && db.queryForObject(
                "SELECT COUNT(*) FROM questions WHERE id=? AND course_id=? AND NOT deleted",
                Integer.class,
                id,
                course)
            > 0) throw ApiException.conflict();
  }
}
