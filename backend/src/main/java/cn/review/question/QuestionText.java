package cn.review.question;

import java.text.Normalizer;
import java.util.List;
import java.util.regex.Pattern;

record QuestionText(QuestionBank.Kind kind, String stem, List<String> options) {
  private static final Pattern SPACES = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

  static String normalize(String text) {
    return SPACES.matcher(Normalizer.normalize(text, Normalizer.Form.NFC)).replaceAll(" ").strip();
  }

  static QuestionText of(QuestionBank.Kind kind, String stem, List<QuestionBank.Option> options) {
    return new QuestionText(kind, normalize(stem), options.stream().map(o -> normalize(o.text())).toList());
  }

  static QuestionText of(QuestionBank.Kind kind, QuestionBank.Body body) {
    return of(kind, body.stem(), body.options());
  }
}
