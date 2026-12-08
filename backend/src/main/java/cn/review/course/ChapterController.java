package cn.review.course;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import cn.review.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/courses/{course}/chapters")
public class ChapterController {
  private final JdbcTemplate db;
  private final CourseService courses;
  public ChapterController(JdbcTemplate db, CourseService courses) { this.db=db; this.courses=courses; }

  record Chapter(String id,String title,List<Material> materials,List<Focus> focuses) {}
  record Material(String id,String name) {}
  record Page(String material,String name,int page,boolean readable,String chapter) {}
  record SummarySource(String material,String name,String version,int number,String text) {}
  record Focus(String id,String content,String mastery,long version,String creationOrigin,String topic,String goal,String selfCheck,List<Page> pages,List<SummarySource> sources) {}
  record Tree(Collection<Chapter> chapters,List<Focus> unassigned) {}
  record Rename(String title,String expectedTitle) {}
  record Reorder(List<String> previous,List<String> next) {}
  record Move(String previousChapterId,long expectedVersion) {}

  private static final String CHAPTERS = "SELECT id,title FROM course_chapters WHERE course_id=? ORDER BY sort_order,title,id";

  @GetMapping
  @Transactional(readOnly=true)
  Api<Tree> tree(@PathVariable String course,@AuthenticationPrincipal StudentPrincipal user,HttpServletRequest req) {
    return Api.ok(buildTree(user.id(),course),req);
  }
  public Map<String,String> chapterFocusTexts(String owner,String course,String chapter) {
    Map<String,String> result=new LinkedHashMap<>();
    for(var group:buildTree(owner,course).chapters()) {
      if(group.id().equals(chapter)) for(var focus:group.focuses()) result.put(focus.id(),focus.content());
    }
    return result;
  }
  private Tree buildTree(String owner,String course) {
    courses.get(owner,course);
    Map<String,Chapter> chapters = new LinkedHashMap<>();
    db.query(CHAPTERS,(RowCallbackHandler)r->{
      String id=r.getString("id");
      chapters.put(id,new Chapter(id,r.getString("title"),new ArrayList<>(),new ArrayList<>()));
    },course);
    db.query("SELECT id,chapter_id,display_name FROM materials WHERE course_id=? AND status='ACTIVE' ORDER BY created_at,id",
        (RowCallbackHandler)r->{
          Chapter chapter=chapters.get(r.getString("chapter_id"));
          if(chapter!=null) chapter.materials().add(new Material(r.getString("id"),r.getString("display_name")));
        },course);
    Map<String,List<Page>> references = new HashMap<>();
    db.query("""
        SELECT l.focus_id,m.id,m.display_name,s.page_no,m.chapter_id,
          (m.mapping_status='VERIFIED' AND m.pdf_asset_id IS NOT NULL) AS readable
        FROM focus_items f JOIN focus_slide_links l ON l.focus_id=f.id
        JOIN slides s ON s.id=l.slide_id JOIN materials m ON m.id=s.material_id AND m.course_id=f.course_id
        WHERE f.course_id=? AND f.deleted_at IS NULL AND m.status='ACTIVE' AND s.deleted_at IS NULL
          AND l.decision='CONFIRMED' AND l.matched_focus_revision=f.content_revision AND l.matched_text_revision=s.text_revision
        ORDER BY m.display_name,m.id,s.page_no
        """,(RowCallbackHandler)r->references.computeIfAbsent(r.getString("focus_id"),k->new ArrayList<>())
          .add(new Page(r.getString("id"),r.getString("display_name"),r.getInt("page_no"),r.getBoolean("readable"),r.getString("chapter_id"))),course);
    List<Focus> unassigned=new ArrayList<>();
    Map<String,List<SummarySource>> sources=new HashMap<>();
    db.query("""
        SELECT f.id,m.id,m.display_name,v.id,v.version_no,x.evidence FROM chapter_focus_sources x
        JOIN focus_items f ON f.id=x.focus_id JOIN material_summary_versions v ON v.id=x.version_id
        JOIN materials m ON m.id=v.material_id AND m.course_id=f.course_id
        WHERE f.course_id=? AND f.deleted_at IS NULL AND m.status='ACTIVE'
        ORDER BY m.display_name,v.version_no,x.source_no
        """,(RowCallbackHandler)r->sources.computeIfAbsent(r.getString(1),k->new ArrayList<>())
            .add(new SummarySource(r.getString(2),r.getString(3),r.getString(4),r.getInt(5),r.getString(6))),course);
    db.query("""
        SELECT f.id,f.content,f.mastery_status,f.row_version,f.creation_origin,f.study_topic,f.study_goal,f.self_check,f.chapter_id,m.chapter_id AS summary_chapter
        FROM focus_items f LEFT JOIN material_summary_versions v ON v.id=f.summary_version_id
        LEFT JOIN materials m ON m.id=v.material_id AND m.course_id=f.course_id AND m.status='ACTIVE'
        WHERE f.course_id=? AND f.deleted_at IS NULL ORDER BY f.created_at,f.id
        """,(RowCallbackHandler)r->{
          String id=r.getString("id");
          var pages=references.getOrDefault(id,List.of());
          String chapter=r.getString("chapter_id");
          if(chapter==null) chapter=r.getString("summary_chapter");
          if(chapter==null && !pages.isEmpty()) {
            String first=pages.get(0).chapter();
            if(first!=null && pages.stream().allMatch(p->first.equals(p.chapter()))) chapter=first;
          }
          var group=chapters.get(chapter);
          (group==null ? unassigned : group.focuses()).add(new Focus(id,r.getString("content"),r.getString("mastery_status"),r.getLong("row_version"),r.getString("creation_origin"),r.getString("study_topic"),r.getString("study_goal"),r.getString("self_check"),pages,sources.getOrDefault(id,List.of())));
        },course);
    return new Tree(chapters.values(),unassigned);
  }

  private void lock(String course,String owner) {
    if(db.queryForList("SELECT id FROM courses WHERE id=? AND owner_id=? AND status='ACTIVE' FOR UPDATE",String.class,course,owner).isEmpty())
      throw ApiException.missing();
  }
  @PutMapping("/{id}")
  @Transactional
  Api<Void> create(@PathVariable String course,@PathVariable UUID id,@RequestBody Rename in,@AuthenticationPrincipal StudentPrincipal user,HttpServletRequest req) {
    lock(course,user.id());
    String title=ApiException.text(in.title(),"章节名",1,200);
    var existing=db.queryForList("SELECT title FROM course_chapters WHERE course_id=? AND id=?",String.class,course,id.toString());
    if(existing.isEmpty()) {
      long order=db.queryForObject("SELECT COALESCE(MAX(sort_order),0)+1 FROM course_chapters WHERE course_id=?",Long.class,course);
      db.update("INSERT INTO course_chapters(id,course_id,chapter_key,title,sort_order) VALUES(?,?,?,?,?)",
          id.toString(),course,id.toString(),title,order);
    } else if(!existing.get(0).equals(title)) throw ApiException.conflict();
    return Api.ok(null,req);
  }

  @PutMapping("/{id}/title")
  @Transactional
  Api<Void> rename(@PathVariable String course,@PathVariable String id,@RequestBody Rename in,@AuthenticationPrincipal StudentPrincipal user,HttpServletRequest req) {
    lock(course,user.id());
    String title=ApiException.text(in.title(),"章节名",1,200);
    if(db.update("UPDATE course_chapters SET title=? WHERE course_id=? AND id=? AND BINARY title=?",title,course,id,in.expectedTitle())!=1)
      throw ApiException.conflict();
    return Api.ok(null,req);
  }

  @PutMapping("/order")
  @Transactional
  Api<Void> reorder(@PathVariable String course,@RequestBody Reorder in,@AuthenticationPrincipal StudentPrincipal user,HttpServletRequest req) {
    lock(course,user.id());
    var actual=db.query(CHAPTERS,(r,i)->r.getString("id"),course);
    if(!actual.equals(in.previous()) || in.next()==null || in.next().size()!=actual.size() || !new HashSet<>(in.next()).equals(new HashSet<>(actual)))
      throw ApiException.conflict();
    for(int i=0;i<actual.size();i++) db.update("UPDATE course_chapters SET sort_order=? WHERE course_id=? AND id=?",i+1,course,in.next().get(i));
    return Api.ok(null,req);
  }

  @PutMapping("/{id}/{kind:focuses|materials}/{item}")
  @Transactional
  Api<Void> assign(@PathVariable String course,@PathVariable String id,@PathVariable String kind,@PathVariable String item,
      @RequestBody Move in,@AuthenticationPrincipal StudentPrincipal user,HttpServletRequest req) {
    lock(course,user.id());
    if(db.queryForList("SELECT id FROM course_chapters WHERE course_id=? AND id=?",String.class,course,id).isEmpty()) throw ApiException.missing();
    int changed=kind.equals("focuses")
      ? db.update("UPDATE focus_items SET chapter_id=?,row_version=row_version+1 WHERE id=? AND course_id=? AND deleted_at IS NULL AND row_version=?",
          id,item,course,in.expectedVersion())
      : db.update("UPDATE materials SET chapter_id=? WHERE id=? AND course_id=? AND status='ACTIVE' AND chapter_id <=> ?",
          id,item,course,in.previousChapterId());
    if(changed!=1) throw ApiException.conflict();
    return Api.ok(null,req);
  }
}
