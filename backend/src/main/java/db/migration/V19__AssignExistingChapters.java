package db.migration;

import cn.review.course.ChapterNaming;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

public class V19__AssignExistingChapters extends BaseJavaMigration {
  @Override public void migrate(Context context) {
    var db = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(),true));
    var materials = db.queryForList("SELECT id,course_id,display_name FROM materials WHERE status='ACTIVE' AND chapter_id IS NULL ORDER BY created_at,id");
    for (var m : materials) ChapterNaming.attach(db,(String)m.get("course_id"),(String)m.get("id"),(String)m.get("display_name"));
  }
}
