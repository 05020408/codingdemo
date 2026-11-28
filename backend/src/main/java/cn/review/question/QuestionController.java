package cn.review.question;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/courses/{course}/questions")
public class QuestionController {
  private final QuestionBank bank;

  public QuestionController(QuestionBank bank) {
    this.bank = bank;
  }

  @GetMapping
  Api<QuestionBank.Listing> list(
      @PathVariable String course,
      @RequestParam(required = false) QuestionBank.Origin origin,
      @RequestParam(defaultValue = "") String material,
      @RequestParam(defaultValue = "") String focus,
      @RequestParam(defaultValue = "false") boolean favoritesOnly,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "20") int size,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(bank.list(user.id(), course, origin, material, focus, favoritesOnly, page, size), request);
  }

  @GetMapping("/{id}")
  Api<QuestionBank.Detail> get(
      @PathVariable String course,
      @PathVariable String id,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(bank.get(user.id(), course, id), request);
  }

  @PutMapping("/{id}/favorite")
  Api<QuestionBank.Favorite> favorite(
      @PathVariable String course, @PathVariable String id,
      @RequestBody QuestionBank.Favorite input, @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(bank.favorite(user.id(),course,id,input),request);
  }

  @PutMapping("/{id}")
  Api<QuestionBank.Detail> edit(
      @PathVariable String course,
      @PathVariable String id,
      @RequestBody QuestionBank.Edit edit,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(bank.edit(user.id(), course, id, edit), request);
  }

  @DeleteMapping("/{id}")
  ResponseEntity<Void> delete(
      @PathVariable String course,
      @PathVariable String id,
      @RequestParam int expectedVersion,
      @AuthenticationPrincipal StudentPrincipal user) {
    bank.delete(user.id(), course, id, expectedVersion);
    return ResponseEntity.noContent().build();
  }
}
