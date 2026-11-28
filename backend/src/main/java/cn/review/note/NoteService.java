package cn.review.note;

import cn.review.common.ApiException;
import cn.review.course.CourseMapper;
import cn.review.course.CourseRow;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NoteService {
  private static final int MAX_LENGTH = 250000;
  private static final String SOURCE_STATUS = """
      CASE WHEN m.id IS NULL OR m.status<>'ACTIVE' THEN 'DELETED'
           WHEN m.mapping_status='VERIFIED' AND m.pdf_asset_id IS NOT NULL THEN 'AVAILABLE'
           ELSE 'UNAVAILABLE' END AS source_status
      """;
  private final JdbcTemplate db;
  private final CourseMapper courses;

  public NoteService(JdbcTemplate db, CourseMapper courses) {
    this.db = db;
    this.courses = courses;
  }

  public Document get(String owner, String course, String material) {
    requireActive(courses.byOwner(course, owner));
    return document(owner, course, material);
  }

  @Transactional
  public Document save(String owner, String course, String material, Save input) {
    // Use the same lock as course and material deletion before reading or changing the document.
    requireActive(courses.lock(course, owner));
    Document current = document(owner, course, material);
    if ("DELETED".equals(current.sourceStatus())) {
      throw new ApiException(409, "SOURCE_UNAVAILABLE", "课件已删除，已保存的笔记仍可查看和下载");
    }
    if (input.expectedVersion() == null || input.expectedVersion() < 0 || input.markdown() == null
        || input.markdown().length() > Math.max(MAX_LENGTH, current.markdown().length())) {
      throw new ApiException(400, "VALIDATION_FAILED", "笔记内容过长或版本参数不正确");
    }
    // If the previous response was lost, retrying the same content gets the saved version.
    if (current.markdown().equals(input.markdown())) return current;
    if (current.version() != input.expectedVersion()) {
      if (current.version() > 0 && current.updatedAt() == null) {
        throw new ApiException(409, "NOTE_DELETED", "这份笔记已在另一窗口删除");
      }
      throw ApiException.conflict();
    }
    if (current.version() == 0) {
      db.update("""
          INSERT INTO material_notes(material_id,course_id,owner_id,material_name,markdown)
          VALUES(?,?,?,?,?)
          """, material, course, owner, current.materialName(), input.markdown());
    } else {
      db.update("""
          UPDATE material_notes SET markdown=?,deleted=FALSE,row_version=row_version+1,updated_at=CURRENT_TIMESTAMP(3)
          WHERE material_id=? AND course_id=? AND owner_id=?
          """, input.markdown(), material, course, owner);
    }
    return document(owner, course, material);
  }

  @Transactional
  public void delete(String owner, String course, String material, long expectedVersion) {
    requireActive(courses.lock(course, owner));
    if (expectedVersion < 1) throw new ApiException(400, "VALIDATION_FAILED", "笔记版本不正确");
    // Keep only the revision so an editor from before deletion cannot recreate the old document.
    int changed = db.update("""
        UPDATE material_notes SET markdown='',deleted=TRUE,row_version=row_version+1,updated_at=CURRENT_TIMESTAMP(3)
        WHERE owner_id=? AND course_id=? AND material_id=? AND deleted=FALSE AND row_version=?
        """, owner, course, material, expectedVersion);
    if (changed == 0) {
      var versions = db.queryForList("""
          SELECT row_version FROM material_notes WHERE owner_id=? AND course_id=? AND material_id=? AND deleted=FALSE
          """, Long.class, owner, course, material);
      if (!versions.isEmpty()) throw ApiException.conflict();
      return;
    }
    db.update("DELETE FROM notes WHERE owner_id=? AND course_id=? AND source_material_id=?", owner, course, material);
  }

  @Transactional(readOnly = true)
  public Page list(String owner, String course, int page, int size, String search) {
    requireActive(courses.byOwner(course, owner));
    if (page < 1 || page > 1000000 || size < 1 || size > 100) {
      throw new ApiException(400, "VALIDATION_FAILED", "分页参数不正确");
    }
    String term = ApiException.text(search, "关键词", 0, 200);
    var params = Map.of("owner", owner, "course", course, "q", term, "limit", size, "offset", (page - 1) * size,
        "clipMarker", "^\\[zhijian-note-(answer|focus)-[A-Za-z0-9-]+\\]: #(ai-answer|focus)\\r?$");
    var query = new NamedParameterJdbcTemplate(db);
    String hits = """
        WITH documents AS (
          SELECT n.material_id,n.course_id,n.material_name,n.updated_at,n.row_version,
            CASE WHEN :q='' THEN '' ELSE REGEXP_REPLACE(n.markdown,:clipMarker,'',1,0,'m') END AS body
          FROM material_notes n WHERE n.course_id=:course AND n.owner_id=:owner AND n.deleted=FALSE
        ), hits AS (
          SELECT d.*, CASE WHEN :q='' THEN 0 ELSE LOCATE(LOWER(:q),LOWER(d.body) COLLATE utf8mb4_bin) END AS hit
          FROM documents d
        )
        """;
    String filter = " WHERE :q='' OR n.hit>0 OR LOCATE(LOWER(:q),LOWER(n.material_name) COLLATE utf8mb4_bin)>0";
    Long total = query.queryForObject(hits + "SELECT COUNT(*) FROM hits n" + filter, params, Long.class);
    var items = query.query(hits + """
        SELECT n.material_id,n.material_name,n.updated_at,n.row_version, %s,
          CASE WHEN n.hit>0 THEN CONCAT(
            SUBSTRING_INDEX(SUBSTRING(n.body,GREATEST(1,n.hit-40),LEAST(40,n.hit-1)),CHAR(10),-1),
            SUBSTRING(n.body,n.hit,CHAR_LENGTH(:q)),
            SUBSTRING_INDEX(SUBSTRING(n.body,n.hit+CHAR_LENGTH(:q),60),CHAR(10),1)) END AS snippet
        FROM hits n
        LEFT JOIN materials m ON m.id=n.material_id AND m.course_id=n.course_id
        """.formatted(SOURCE_STATUS) + filter + " ORDER BY n.updated_at DESC,n.material_id DESC LIMIT :limit OFFSET :offset",
        params, (rs, row) -> new Entry(
            rs.getString("material_id"), rs.getString("material_name"), rs.getString("source_status"),
            rs.getTimestamp("updated_at").toInstant(), rs.getLong("row_version"), rs.getString("snippet")));
    return new Page(items, page, size, total);
  }

  private Document document(String owner, String course, String material) {
    var rows = db.query("""
        SELECT n.material_id,n.material_name,n.markdown,n.row_version,IF(n.deleted,NULL,n.updated_at) AS updated_at,
               COALESCE(m.slide_count,0) AS page_count, %s
        FROM material_notes n
        LEFT JOIN materials m ON m.id=n.material_id AND m.course_id=n.course_id
        WHERE n.course_id=? AND n.owner_id=? AND n.material_id=? AND (NOT n.deleted OR m.status='ACTIVE')
        """.formatted(SOURCE_STATUS), (rs, row) -> new Document(
            rs.getString("material_id"), rs.getString("material_name"), rs.getString("markdown"),
            rs.getLong("row_version"), rs.getInt("page_count"), rs.getString("source_status"),
            rs.getTimestamp("updated_at") == null ? null : rs.getTimestamp("updated_at").toInstant()), course, owner, material);
    if (!rows.isEmpty()) return rows.get(0);
    var sources = db.query("""
        SELECT m.id,m.display_name,m.slide_count, %s
        FROM materials m
        WHERE m.id=? AND m.course_id=? AND m.status='ACTIVE'
        """.formatted(SOURCE_STATUS), (rs, row) -> new Document(
            rs.getString("id"), rs.getString("display_name"), "", 0, rs.getInt("slide_count"),
            rs.getString("source_status"), null), material, course);
    if (sources.isEmpty()) throw ApiException.missing();
    return sources.get(0);
  }

  private void requireActive(CourseRow row) {
    if (row == null || !"ACTIVE".equals(row.status())) throw ApiException.missing();
  }

  public record Save(String markdown, Long expectedVersion) {}
  public record Document(String materialId, String materialName, String markdown, long version,
                         int pageCount, String sourceStatus, Instant updatedAt) {}
  public record Entry(String materialId, String materialName, String sourceStatus, Instant updatedAt, long version, String snippet) {}
  public record Page(List<Entry> items, int page, int size, long total) {}
}
