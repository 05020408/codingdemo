package cn.review.question;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/courses/{course}/question-imports")
class QuestionImportController {
  private final QuestionImportService imports;

  QuestionImportController(QuestionImportService imports) {
    this.imports = imports;
  }

  @PostMapping(value = "/preview", consumes = "multipart/form-data")
  Api<QuestionImportService.Preview> preview(
      @PathVariable String course,
      @RequestPart MultipartFile file,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(imports.preview(user.id(), course, file), request);
  }

  @PostMapping("/duplicates")
  Api<List<Integer>> duplicates(
      @PathVariable String course, @RequestBody List<QuestionImportService.Entry> items,
      @AuthenticationPrincipal StudentPrincipal user, HttpServletRequest request) {
    return Api.ok(imports.duplicates(user.id(), course, items), request);
  }

  @PostMapping(value = "/{batch}/confirm", consumes = "multipart/form-data")
  Api<QuestionImportService.Receipt> confirm(
      @PathVariable String course,
      @PathVariable UUID batch,
      @RequestPart MultipartFile file,
      @RequestPart QuestionImportService.Confirmation confirmation,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(imports.confirm(user.id(), course, file, confirmation, batch), request);
  }
}
