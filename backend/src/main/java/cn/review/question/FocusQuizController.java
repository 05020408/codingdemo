package cn.review.question;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/courses/{course}/focuses/{focus}/question-generation")
class FocusQuizController {
  private final FocusQuizService quizzes;

  FocusQuizController(FocusQuizService quizzes) {
    this.quizzes = quizzes;
  }

  @GetMapping
  Api<FocusQuizService.Overview> overview(
      @PathVariable String course,
      @PathVariable String focus,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(quizzes.overview(user.id(), course, focus), request);
  }

  @PostMapping
  ResponseEntity<Api<FocusQuizService.Receipt>> start(
      @PathVariable String course,
      @PathVariable String focus,
      @RequestBody FocusQuizService.Request input,
      @RequestHeader("Idempotency-Key") String key,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return ResponseEntity.accepted()
        .body(Api.accepted(quizzes.start(user.id(), course, focus, input, key), request));
  }
}
