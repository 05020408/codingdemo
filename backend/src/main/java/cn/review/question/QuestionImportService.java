package cn.review.question;

import cn.review.common.ApiException;
import cn.review.common.IdempotencyService;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
class QuestionImportService {
  record Preview(
      String fileName,
      String digest,
      List<ExerciseParser.Draft> fragments,
      List<String> warnings) {}

  record Entry(Integer fragment, QuestionBank.Kind kind, QuestionBank.Body body) {}

  record Confirmation(String digest, List<Entry> items) {}

  record Receipt(int count) {}

  private final QuestionBank bank;
  private final IdempotencyService requests;

  QuestionImportService(QuestionBank bank, IdempotencyService requests) {
    this.bank = bank;
    this.requests = requests;
  }

  Preview preview(String owner, String course, MultipartFile file) {
    bank.course(owner, course, false);
    var doc = ExerciseDocument.read(file);
    return new Preview(doc.name(), doc.digest(), ExerciseParser.parse(doc), doc.warnings());
  }

  Receipt confirm(String owner, String course, MultipartFile file, Confirmation input, UUID batch) {
    var preview = preview(owner, course, file);
    if (input == null || !preview.digest().equals(input.digest()))
      throw new ApiException(409, "DOCUMENT_CHANGED", "文件与预览不一致，请重新选择文件");
    if (input.items() == null || input.items().isEmpty() || input.items().size() > 300)
      throw new ApiException(400, "VALIDATION_FAILED", "一次请选择 1 至 300 道题");
    return requests.execute(
        owner,
        "CONFIRM_QUESTION_IMPORT",
        course,
        batch.toString(),
        Map.of("file", preview.fileName(), "confirmation", input),
        200,
        Receipt.class,
        () -> {
          bank.course(owner, course, true);
          int index = 0;
          for (var item : input.items()) {
            if (item == null
                || item.fragment() == null
                || item.fragment() < 0
                || item.fragment() >= preview.fragments().size())
              throw new ApiException(400, "INVALID_SOURCE", "所选题目的原文位置无效");
            String position =
                preview.fragments().get(item.fragment()).position()
                    + " · 原文段 "
                    + (item.fragment() + 1);
            bank.publish(
                owner,
                course,
                item.kind(),
                item.body(),
                new QuestionBank.Source(
                    QuestionBank.Origin.UPLOAD,
                    batch + ":" + index++,
                    null,
                    List.of(),
                    preview.fileName(),
                    position));
          }
          return new Receipt(index);
        });
  }
}
