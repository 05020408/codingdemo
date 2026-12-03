package cn.review.question;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/courses/{course}/mistakes")
class MistakeController {
  private final MistakeBook book;

  MistakeController(MistakeBook book) {
    this.book = book;
  }

  @GetMapping
  Api<MistakeBook.Listing> list(
      @RequestParam(required=false) QuestionBank.Kind kind,
      @PathVariable String course,
      @RequestParam(defaultValue = "1") int page,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(book.list(user.id(), course, page,kind), request);
  }

  @GetMapping("/{question}/attempts")
  Api<List<MistakeBook.Attempt>> attempts(
      @PathVariable String course,
      @PathVariable String question,
      @RequestParam(defaultValue = "1") int page,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(book.attempts(user.id(), course, question, page), request);
  }

  @PutMapping("/{question}/dismissal")
  ResponseEntity<Void> dismiss(
      @PathVariable String course,
      @PathVariable String question,
      @RequestBody MistakeBook.Dismiss input,
      @AuthenticationPrincipal StudentPrincipal user) {
    book.dismiss(user.id(), course, question, input);
    return ResponseEntity.noContent().build();
  }
}
