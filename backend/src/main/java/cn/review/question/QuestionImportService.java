package cn.review.question;

import cn.review.common.ApiException;
import cn.review.common.IdempotencyService;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
class QuestionImportService {
  record Preview(
      String fileName,
      String digest,
      List<ExerciseParser.Draft> fragments,
      List<String> warnings,
      List<Integer> existingFragments) {}

  record Entry(Integer fragment, QuestionBank.Kind kind, QuestionBank.Body body,
      @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean keepDuplicate) {}

  record Confirmation(String digest, List<Entry> items) {}

  record Receipt(int count, int skipped) {}

  private final QuestionBank bank;
  private final IdempotencyService requests;

  QuestionImportService(QuestionBank bank, IdempotencyService requests) {
    this.bank = bank;
    this.requests = requests;
  }

  Preview preview(String owner, String course, MultipartFile file) {
    bank.course(owner, course, false);
    var doc = ExerciseDocument.read(file);
    var fragments = ExerciseParser.parse(doc);
    var existing = bank.activeQuestionTexts(course);
    List<Integer> matches = new ArrayList<>();
    for (int i = 0; i < fragments.size(); i++) {
      var draft = fragments.get(i);
      if (existing.contains(QuestionText.of(draft.kind(), draft.body()))) matches.add(i);
    }
    return new Preview(doc.name(), doc.digest(), fragments, doc.warnings(), matches);
  }

  List<Integer> duplicates(String owner, String course, List<Entry> items) {
    bank.course(owner, course, false);
    if (items == null || items.size() > 300)
      throw new ApiException(400, "VALIDATION_FAILED", "一次最多核对 300 道题");
    var existing = bank.activeQuestionTexts(course);
    List<Integer> matches = new ArrayList<>();
    for (int i = 0; i < items.size(); i++) {
      var item = items.get(i);
      if (item == null) throw new ApiException(400, "VALIDATION_FAILED", "缺少题目");
      var clean = bank.validate(item.kind(), QuestionBank.Origin.UPLOAD, item.body());
      if (existing.contains(QuestionText.of(item.kind(), clean))) matches.add(i);
    }
    return matches;
  }

  Receipt confirm(String owner, String course, MultipartFile file, Confirmation input, UUID batch) {
    bank.course(owner, course, false);
    var doc = ExerciseDocument.read(file);
    var fragments = ExerciseParser.parse(doc);
    if (input == null || !doc.digest().equals(input.digest()))
      throw new ApiException(409, "DOCUMENT_CHANGED", "文件与预览不一致，请重新选择文件");
    if (input.items() == null || input.items().isEmpty() || input.items().size() > 300)
      throw new ApiException(400, "VALIDATION_FAILED", "一次请选择 1 至 300 道题");
    return requests.execute(
        owner,
        "CONFIRM_QUESTION_IMPORT",
        course,
        batch.toString(),
        Map.of("file", doc.name(), "confirmation", input),
        200,
        Receipt.class,
        () -> {
          bank.course(owner, course, true);
          var seen = bank.activeQuestionTexts(course);
          int inserted = 0, skipped = 0;
          for (var item : input.items()) {
            if (item == null
                || item.fragment() == null
                || item.fragment() < 0
                || item.fragment() >= fragments.size())
              throw new ApiException(400, "INVALID_SOURCE", "所选题目的原文位置无效");
            var clean = bank.validate(item.kind(), QuestionBank.Origin.UPLOAD, item.body());
            if (!seen.add(QuestionText.of(item.kind(), clean)) && !item.keepDuplicate()) {
              skipped++;
              continue;
            }
            String position =
                fragments.get(item.fragment()).position()
                    + " · 原文段 "
                    + (item.fragment() + 1);
            bank.publish(
                owner,
                course,
                item.kind(),
                clean,
                new QuestionBank.Source(
                    QuestionBank.Origin.UPLOAD,
                    batch + ":" + inserted++,
                    null,
                    List.of(),
                    doc.name(),
                    position));
          }
          return new Receipt(inserted, skipped);
        });
  }
}
