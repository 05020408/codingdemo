package cn.review.course;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface CourseMapper {
    String COLUMNS="id,owner_id,name,remark,status,lifecycle_version,row_version,created_at,updated_at";
    String SEARCH="owner_id=#{owner} AND status='ACTIVE' AND (#{q}='' OR LOCATE(#{q},name)>0 OR LOCATE(#{q},COALESCE(remark,''))>0)";
    @Select("SELECT "+COLUMNS+" FROM courses WHERE "+SEARCH+" ORDER BY updated_at DESC,id DESC LIMIT #{size} OFFSET #{offset}")
    List<CourseRow> list(@Param("owner")String owner,@Param("offset")int offset,@Param("size")int size,@Param("q")String q);
    @Select("SELECT COUNT(*) FROM courses WHERE "+SEARCH)
    long count(@Param("owner")String owner,@Param("q")String q);
    @Select("SELECT "+COLUMNS+" FROM courses WHERE id=#{id} AND owner_id=#{owner}")
    CourseRow byOwner(@Param("id")String id,@Param("owner")String owner);
    @Select("SELECT "+COLUMNS+" FROM courses WHERE id=#{id} AND owner_id=#{owner} FOR UPDATE")
    CourseRow lock(@Param("id")String id,@Param("owner")String owner);
    @Select("""
        SELECT COUNT(*) AS total,
               COUNT(CASE WHEN location = 2 THEN 1 END) AS confirmed,
               COUNT(CASE WHEN location = 1 THEN 1 END) AS candidateOnly,
               COUNT(CASE WHEN mastery_status = 'MASTERED' THEN 1 END) AS mastered,
               COUNT(CASE WHEN mastery_status = 'IN_PROGRESS' THEN 1 END) AS inProgress,
               COUNT(CASE WHEN mastery_status = 'NOT_STARTED' THEN 1 END) AS notStarted
        FROM (
          SELECT f.mastery_status, (
            SELECT MAX(CASE WHEN l.decision = 'CONFIRMED' THEN 2 ELSE 1 END)
            FROM focus_slide_links l
            JOIN slides s ON s.id = l.slide_id AND s.deleted_at IS NULL
            JOIN materials m ON m.id = s.material_id AND m.status = 'ACTIVE' AND m.course_id = f.course_id
            WHERE l.focus_id = f.id AND l.decision IN ('CANDIDATE','CONFIRMED')
              AND l.matched_focus_revision = f.content_revision AND l.matched_text_revision = s.text_revision
          ) AS location
          FROM focus_items f WHERE f.course_id = #{course} AND f.deleted_at IS NULL
        ) focus_locations
        """)
    CourseService.FocusProgress focusProgress(String course);

    @Select("""
        SELECT attempts.*, mistakes.toReview, mistakes.shortToReview
        FROM (SELECT COUNT(CASE WHEN outcome IN ('CORRECT','INCORRECT') THEN 1 END) AS graded,
               COUNT(CASE WHEN outcome = 'CORRECT' THEN 1 END) AS correct,
               COUNT(CASE WHEN outcome = 'UNGRADED' THEN 1 END) AS ungraded,
               COUNT(CASE WHEN outcome IN ('REVEALED','RATED') THEN 1 END) AS shortSubmitted,
               COUNT(CASE WHEN outcome = 'RATED' THEN 1 END) AS shortRated
              FROM practice_items WHERE course_id = #{course}) attempts
        CROSS JOIN (SELECT COUNT(*) AS toReview, COUNT(CASE WHEN q.kind='SHORT' THEN 1 END) AS shortToReview
                    FROM questions q JOIN question_mistakes m ON m.question_id=q.id AND m.active
                    WHERE q.course_id=#{course} AND NOT q.deleted) mistakes
        """)
    CourseService.PracticeProgress practiceProgress(String course);

    @Insert("INSERT INTO courses(id,owner_id,name,remark) VALUES(#{id},#{owner},#{name},#{remark})")
    void insert(@Param("id")String id,@Param("owner")String owner,@Param("name")String name,@Param("remark")String remark);
    @Update("UPDATE courses SET name=#{name},remark=#{remark},row_version=row_version+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=#{id} AND owner_id=#{owner} AND status='ACTIVE' AND row_version=#{version}")
    int edit(@Param("id")String id,@Param("owner")String owner,@Param("name")String name,@Param("remark")String remark,@Param("version")long version);
    @Update("UPDATE courses SET status='DELETING',lifecycle_version=lifecycle_version+1,row_version=row_version+1,deleted_at=CURRENT_TIMESTAMP(3),updated_at=CURRENT_TIMESTAMP(3) WHERE id=#{id} AND owner_id=#{owner} AND status='ACTIVE' AND row_version=#{version}")
    int markDeleting(@Param("id")String id,@Param("owner")String owner,@Param("version")long version);
}
