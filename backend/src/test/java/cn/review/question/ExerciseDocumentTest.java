package cn.review.question;

import static org.assertj.core.api.Assertions.*;

import cn.review.common.ApiException;
import java.io.*;
import java.util.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class ExerciseDocumentTest {
  MockMultipartFile pdf(String[]... pages) throws Exception {
    try (var doc = new PDDocument();
        var out = new ByteArrayOutputStream()) {
      var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
      for (var lines : pages) {
        var p = new PDPage();
        doc.addPage(p);
        try (var stream = new PDPageContentStream(doc, p)) {
          stream.beginText();
          stream.setFont(font, 12);
          stream.newLineAtOffset(40, 700);
          for (String s : lines) {
            stream.showText(s);
            stream.newLineAtOffset(0, -18);
          }
          stream.endText();
        }
      }
      doc.save(out);
      return new MockMultipartFile("file", "review.pdf", "application/pdf", out.toByteArray());
    }
  }

  @Test
  void inlineChoicesAndAnswerLabelsRemainSeparate() {
    var text =
        new ExerciseDocument.Text(
            "q.docx",
            "",
            List.of(new ExerciseDocument.Line("第 1 段", "1. 选择协议 A. TCP B. IP 答案：A 解析：见正文", false)),
            List.of());
    var item = ExerciseParser.parse(text).get(0);
    assertThat(item.body().options())
        .extracting(QuestionBank.Option::text)
        .containsExactly("TCP", "IP");
    assertThat(item.body().answer()).isEqualTo("A");
    assertThat(item.body().explanation()).isEqualTo("见正文");
  }

  @Test
  void retainsCrossPageTextAndMarksPagesWithoutExtractableText() throws Exception {
    var doc =
        ExerciseDocument.read(
            pdf(
                new String[] {"1. Pick a protocol.", "A. TCP"},
                new String[] {"B. UDP", "2. Explain DNS."},
                new String[] {}));
    var items = ExerciseParser.parse(doc);
    assertThat(items).hasSize(2);
    assertThat(items.get(0).position()).isEqualTo("第 1 页 至 第 2 页");
    assertThat(items.get(0).body().options())
        .extracting(QuestionBank.Option::text)
        .containsExactly("TCP", "UDP");
    assertThat(items.get(0).body().answer()).isEmpty();
    assertThat(items.get(1).position()).isEqualTo("第 2 页");
    assertThat(doc.warnings()).containsExactly("第 3 页没有可提取文字");
    assertThatThrownBy(() -> ExerciseDocument.read(pdf(new String[] {})))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("NO_EXTRACTABLE_TEXT"));
  }

  @Test
  void separateAnswerSheetsAndUnsupportedSectionsNeedStudentReview() {
    var lines =
        List.of(
            "多选题",
            "1. 选出协议",
            "A. TCP",
            "B. UDP",
            "答案：AB",
            "简答题",
            "2. 解释端口",
            "答案：",
            "进程的通信端点。",
            "参考答案",
            "1. AB",
            "2. 见教材");
    var doc =
        new ExerciseDocument.Text(
            "sample.docx",
            "",
            lines.stream().map(s -> new ExerciseDocument.Line("第 1 段", s, false)).toList(),
            List.of());
    var draft = ExerciseParser.parse(doc);
    assertThat(draft).hasSize(5);
    assertThat(draft.get(1).recognized()).isFalse();
    assertThat(draft.get(3).body().answer()).isEqualTo("进程的通信端点。");
    assertThat(draft.get(4).recognized()).isFalse();
    assertThat(draft.get(4).original()).contains("1. AB", "2. 见教材");
  }
}
