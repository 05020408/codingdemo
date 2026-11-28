package cn.review.question;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
class MaterialQuizController {
  private final MaterialQuizService quizzes;

  MaterialQuizController(MaterialQuizService quizzes) {
    this.quizzes = quizzes;
  }

  @PostMapping("/api/courses/{course}/materials/{material}/question-generation")
  ResponseEntity<Api<MaterialQuizService.Receipt>> start(
      @PathVariable String course,
      @PathVariable String material,
      @RequestBody MaterialQuizService.Request input,
      @RequestHeader("Idempotency-Key") String key,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return ResponseEntity.accepted()
        .body(Api.accepted(quizzes.start(user.id(), course, material, input, key), request));
  }
}
