package cn.review.question;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/courses/{course}/single-practices")
public class PracticeController {
  private final SingleChoicePractice practices;

  public PracticeController(SingleChoicePractice practices) {
    this.practices = practices;
  }

  @PutMapping("/{id}")
  Api<SingleChoicePractice.Session> start(
      @PathVariable String course,
      @PathVariable UUID id,
      @RequestBody SingleChoicePractice.Start input,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.start(user.id(), course, id.toString(), input), request);
  }

  @GetMapping("/{id}")
  Api<SingleChoicePractice.Session> get(
      @PathVariable String course,
      @PathVariable UUID id,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.get(user.id(), course, id.toString()), request);
  }

  @GetMapping
  Api<List<SingleChoicePractice.HistoryItem>> history(
      @PathVariable String course,
      @RequestParam(defaultValue = "1") int page,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.history(user.id(), course, page), request);
  }

  @PutMapping("/{id}/items/{position}")
  Api<SingleChoicePractice.Session> submit(
      @PathVariable String course,
      @PathVariable UUID id,
      @PathVariable int position,
      @RequestBody SingleChoicePractice.Submission input,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.submit(user.id(), course, id.toString(), position, input), request);
  }

  @PutMapping("/{id}/finish")
  Api<SingleChoicePractice.Session> finish(
      @PathVariable String course,
      @PathVariable UUID id,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.finish(user.id(), course, id.toString()), request);
  }
}
