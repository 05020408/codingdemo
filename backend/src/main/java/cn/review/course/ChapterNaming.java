package cn.review.course;

import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;

public final class ChapterNaming {
  private static final Pattern NUMBER = Pattern.compile("第\\s*([0-9]{1,5}|[零〇一二两三四五六七八九十百]+)\\s*章");
  private ChapterNaming() {}

  private static int number(String text) {
    if (Character.isDigit(text.charAt(0))) return Integer.parseInt(text);
    int total = 0, digit = 0;
    for (char ch : text.toCharArray()) {
      if (ch == '十' || ch == '百') {
        total += Math.max(1, digit) * (ch == '十' ? 10 : 100);
        digit = 0;
      } else digit = "零一二三四五六七八九".indexOf(ch == '两' ? '二' : ch == '〇' ? '零' : ch);
    }
    return total + digit;
  }

  // The upload transaction locks the course. Migration uses this same naming rule.
  public static void attach(JdbcTemplate db, String course, String material, String filename) {
    String title = filename.replaceFirst("(?i)\\.pptx$", "");
    String key = material;
    long order = 1_000_000;
    var match = NUMBER.matcher(title);
    if (match.find()) {
      int n = number(match.group(1));
      String topic = title.substring(match.end()).replaceFirst("^[\\s_·.－—-]+", "")
          .replaceFirst("[\\s_－—-]*[（(][上下][册篇]?[）)]$", "").strip();
      if (topic.matches("[上下][册篇]?")) topic = "";
      title = "第 " + n + " 章" + (topic.isEmpty() ? "" : " · " + topic);
      order = n;
      key = "chapter-" + n;
    }
    if (title.isBlank()) title = filename;
    if (title.length() > 200) title = title.substring(0, title.offsetByCodePoints(0, Math.min(200,title.codePointCount(0,title.length()))));
    db.update("INSERT INTO course_chapters(id,course_id,chapter_key,title,sort_order) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE id=id",
        UUID.randomUUID().toString(), course, key, title, order);
    db.update("UPDATE materials SET chapter_id=(SELECT id FROM course_chapters WHERE course_id=? AND chapter_key=?) WHERE course_id=? AND id=?",
        course,key,course,material);
  }
}
