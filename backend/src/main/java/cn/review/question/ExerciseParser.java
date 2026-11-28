package cn.review.question;

import static cn.review.question.QuestionBank.*;

import cn.review.common.ApiException;
import java.util.*;
import java.util.regex.*;

final class ExerciseParser {
  record Draft(
      String position, String original, boolean recognized, Kind kind, Body body, String warning) {}

  private static final Pattern START =
      Pattern.compile(
          "^(?:第\\s*\\d{1,4}\\s*题\\s*[:：、.]?|[（(]\\d{1,4}[）)]|\\d{1,4}[、．)）]|\\d{1,4}\\.(?!\\d))\\s*(.*)$");
  private static final Pattern OPTION = Pattern.compile("^\\s*([A-Ja-jＡ-Ｊ])[.．、:：)）]\\s*(.*)$");
  private static final Pattern INLINE =
      Pattern.compile(
          "(?<=\\S)\\s+(?=[A-Ja-jＡ-Ｊ][.．、)）]|(?:参考答案|正确答案|答案解析|答案|解析)\\s*[:：]|【(?:参考答案|答案|解析)】)");
  private static final Pattern ANSWER =
      Pattern.compile("^(?:【(?:参考)?答案】|(?:参考答案|答案|正确答案)\\s*[:：])\\s*(.*)$");
  private static final Pattern EXPLANATION =
      Pattern.compile("^(?:【(?:答案)?解析】|(?:答案解析|解析)\\s*[:：])\\s*(.*)$");
  private static final Pattern KEY = Pattern.compile("^(?:参考答案|答案汇总|答案与解析|参考答案与解析|答案)\\s*[:：]?$");
  private static final Pattern HEADING =
      Pattern.compile(
          "^(?:[一二三四五六七八九十]+[、.．]\\s*)?(?:单项选择题|单选题|选择题|简答题|多项选择题|多选题|判断题|填空题)(?:\\s*[（(].*[)）])?\\s*[:：]?$");
  private static final Pattern UNSUPPORTED = Pattern.compile("多[项]?选[择]?题|判断题|填空题");

  static List<Draft> parse(ExerciseDocument.Text doc) {
    List<Draft> result = new ArrayList<>();
    List<ExerciseDocument.Line> block = new ArrayList<>();
    boolean recognized = false, answerSheet = false, unsupported = false;
    var lines = doc.lines();
    for (int i = 0; i < lines.size(); i++) {
      var line = lines.get(i);
      boolean heading = HEADING.matcher(line.text()).matches();
      boolean key =
          KEY.matcher(line.text()).matches()
              && (!recognized
                  || line.text().contains("汇总")
                  || line.text().contains("解析")
                  || (i + 1 < lines.size() && START.matcher(lines.get(i + 1).text()).matches()));
      var start = START.matcher(line.text());
      boolean newQuestion = !answerSheet && !key && (line.numbered() || start.matches());
      if (heading || key || newQuestion) {
        flush(result, block, recognized, unsupported);
        if (heading) {
          answerSheet = false;
          unsupported = UNSUPPORTED.matcher(line.text()).find();
        }
        if (key) answerSheet = true;
        recognized = newQuestion;
        // Section titles and separate answer sheets remain available in the preview.
      }
      block.add(line);
    }
    flush(result, block, recognized, unsupported);
    return result;
  }

  private static void flush(
      List<Draft> out, List<ExerciseDocument.Line> lines, boolean recognized, boolean unsupported) {
    if (lines.isEmpty()) return;
    if (out.size() >= 300) throw new ApiException(413, "TOO_MANY_FRAGMENTS", "预览超过 300 段，请拆分文件后导入");
    String first = lines.get(0).position(), last = lines.get(lines.size() - 1).position();
    String pos = first.equals(last) ? first : first + " 至 " + last;
    String raw = String.join("\n", lines.stream().map(ExerciseDocument.Line::text).toList());
    StringBuilder stem = new StringBuilder(),
        answer = new StringBuilder(),
        explanation = new StringBuilder();
    StringBuilder target = stem;
    List<String> ids = new ArrayList<>();
    List<StringBuilder> choices = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      String text = lines.get(i).text();
      var start = START.matcher(text);
      if (i == 0 && recognized && start.matches()) text = start.group(1);
      for (String token : INLINE.split(text)) {
        var opt = OPTION.matcher(token);
        var ans = ANSWER.matcher(token);
        var exp = EXPLANATION.matcher(token);
        if (ans.matches()) {
          target = answer;
          append(target, ans.group(1));
        } else if (exp.matches()) {
          target = explanation;
          append(target, exp.group(1));
        } else if (opt.matches() && target != answer && target != explanation) {
          ids.add(
              java.text.Normalizer.normalize(opt.group(1), java.text.Normalizer.Form.NFKC)
                  .toUpperCase(Locale.ROOT));
          target = new StringBuilder();
          choices.add(target);
          append(target, opt.group(2));
        } else append(target, token);
      }
    }
    Kind kind = ids.isEmpty() ? Kind.SHORT : Kind.SINGLE;
    var options = new ArrayList<Option>();
    for (int i = 0; i < ids.size(); i++)
      options.add(new Option(ids.get(i), choices.get(i).toString()));
    String value = answer.toString();
    String warning = "";
    boolean select = recognized && !unsupported && !stem.isEmpty();
    if (!recognized) warning = "未识别为独立题目，可对照原文补录";
    else if (unsupported) warning = "该题型需手动整理为单选题或简答题";
    else if (kind == Kind.SINGLE) {
      String normalized =
          java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
              .strip()
              .toUpperCase(Locale.ROOT);
      if (value.isEmpty() || ids.contains(normalized)) value = normalized;
      else {
        value = "";
        warning = "答案未匹配到单个选项，请核对原文";
        select = false;
      }
      if (ids.size() < 2 || new HashSet<>(ids).size() != ids.size()) {
        warning = "选项不完整或标号重复，请核对";
        select = false;
      }
    }
    out.add(
        new Draft(
            pos,
            raw,
            select,
            kind,
            new Body(stem.toString(), options, value, explanation.toString()),
            warning));
    lines.clear();
  }

  private static void append(StringBuilder into, String text) {
    if (text.isBlank()) return;
    if (!into.isEmpty()) into.append('\n');
    into.append(text.strip());
  }
}
