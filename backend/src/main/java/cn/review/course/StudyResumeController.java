package cn.review.course;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class StudyResumeController {
  private final JdbcTemplate db;
  private final CourseService courses;
  public StudyResumeController(JdbcTemplate db, CourseService courses) { this.db=db; this.courses=courses; }
  record Reading(String courseId,String courseName,String id,String title,int page,int total,Instant time) {}
  record Practice(String courseId,String courseName,String id,String kind,String book,String origin,String material,
      String focus,int completed,int total,Integer draftPage,Instant time,boolean worked) {}
  record Review(String courseId,String courseName,int count,Instant time) {}
  record Resume(Reading reading,Practice practice,Practice finished,Review review) {}

  @GetMapping({"/study-resume","/courses/{course}/study-resume"})
  @Transactional(readOnly=true)
  public Api<?> resume(@PathVariable(required=false) String course,@AuthenticationPrincipal StudentPrincipal user,
      @RequestParam(defaultValue="") String origin, @RequestParam(defaultValue="") String material,
      @RequestParam(defaultValue="") String focus, @RequestParam(defaultValue="false") boolean bank,
      @RequestParam(defaultValue="false") boolean draftOnly, HttpServletRequest req) {
    if (course != null) courses.get(user.id(),course);
    String scope = course == null ? "" : course;
    if (draftOnly) {
      var draft = practice(user.id(),scope,false,origin,material,focus,bank,true);
      return Api.ok(new Resume(null,draft,null,null),req);
    }
    var reads = db.query("""
        SELECT c.id,c.name,m.id,m.display_name,r.last_page_no,m.slide_count,r.updated_at
        FROM reading_progress r JOIN materials m ON m.id=r.material_id JOIN courses c ON c.id=m.course_id
        WHERE c.owner_id=? AND r.owner_id=c.owner_id AND c.status='ACTIVE' AND m.status='ACTIVE'
        AND m.mapping_status='VERIFIED' AND m.pdf_asset_id IS NOT NULL AND r.last_page_no BETWEEN 1 AND m.slide_count
        AND (?='' OR c.id=?) ORDER BY r.updated_at DESC,m.id LIMIT 1
        """, (rs,n)->new Reading(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
            rs.getInt(5),rs.getInt(6),rs.getTimestamp(7).toInstant()),user.id(),scope,scope);
    var reviews = db.query("""
        SELECT c.id,c.name,COUNT(*),MAX(m.last_wrong_at) last_wrong FROM question_mistakes m
        JOIN questions q ON q.id=m.question_id JOIN courses c ON c.id=q.course_id
        WHERE c.owner_id=? AND c.status='ACTIVE' AND m.active AND NOT q.deleted AND (?='' OR c.id=?)
        GROUP BY c.id,c.name ORDER BY last_wrong DESC,c.id LIMIT 1
        """, (rs,n)->new Review(rs.getString(1),rs.getString(2),rs.getInt(3),rs.getTimestamp(4).toInstant()),
        user.id(),scope,scope);
    return Api.ok(new Resume(first(reads),practice(user.id(),scope,false,origin,material,focus,bank,false),practice(user.id(),scope,true,origin,material,focus,bank,false),first(reviews)),req);
  }
  private static <T> T first(List<T> rows) { return rows.isEmpty() ? null : rows.get(0); }
  private Practice practice(String owner,String course,boolean finished, String origin, String material, String focus, boolean bank, boolean draftOnly) {
    return first(db.query("""
        SELECT c.id,c.name,s.id,s.kind,CASE WHEN s.mistake_scope<>'' THEN 'mistakes'
          WHEN s.favorites_only THEN 'favorites' ELSE '' END,s.origin_filter,s.material_filter,s.focus_filter,
          SUM(i.outcome NOT IN ('PENDING','REVEALED')),COUNT(*),
          MIN(CASE WHEN i.outcome='PENDING' AND i.answer_text<>'' THEN i.position_no END) AS draft_page,
          GREATEST(s.created_at,COALESCE(s.finished_at,s.created_at),COALESCE(MAX(i.rated_at),s.created_at),
            COALESCE(MAX(i.submitted_at),s.created_at),COALESCE(MAX(i.draft_saved_at),s.created_at)) activity,
          COUNT(COALESCE(i.rated_at,i.submitted_at,i.draft_saved_at))>0 worked
        FROM practice_sessions s JOIN courses c ON c.id=s.course_id
        JOIN practice_items i ON i.practice_id=s.id AND i.course_id=s.course_id
        WHERE c.owner_id=? AND c.status='ACTIVE' AND (?='' OR c.id=?) AND (s.finished_at IS NOT NULL)=?
        AND (?='' OR s.origin_filter=?) AND (?='' OR s.material_filter=?) AND (?='' OR s.focus_filter=?)
        AND (NOT ? OR (s.mistake_scope='' AND NOT s.favorites_only))
        GROUP BY c.id,s.course_id,s.id HAVING NOT ? OR draft_page IS NOT NULL
        ORDER BY worked DESC,activity DESC,s.id LIMIT 1
        """,(rs,n)->new Practice(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
            rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getInt(9),rs.getInt(10),
            rs.getObject(11,Integer.class),rs.getTimestamp(12).toInstant(),rs.getBoolean(13)),owner,course,course,finished,origin,origin,material,material,focus,focus,bank,draftOnly));
  }
}
