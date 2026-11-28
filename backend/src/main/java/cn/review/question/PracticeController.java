package cn.review.question;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/courses/{course}")
public class PracticeController {
  private final PracticeSessions practices;

  public PracticeController(PracticeSessions practices) {
    this.practices = practices;
  }

  private static final String FAMILY = "/{family:single-practices|short-practices}";

  private QuestionBank.Kind kind(String family) {
    return family.equals("short-practices") ? QuestionBank.Kind.SHORT : QuestionBank.Kind.SINGLE;
  }

  @PutMapping(FAMILY + "/{id}")
  Api<PracticeSessions.Session> start(
      @PathVariable String family,
      @PathVariable String course,
      @PathVariable UUID id,
      @RequestBody PracticeSessions.Start input,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.start(user.id(), course, id.toString(), kind(family), input), request);
  }

  @GetMapping(FAMILY + "/{id}")
  Api<PracticeSessions.Session> get(
      @PathVariable String family,
      @PathVariable String course,
      @PathVariable UUID id,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.get(user.id(), course, id.toString(), kind(family)), request);
  }

  @GetMapping("/{family:practices|single-practices|short-practices}")
  Api<List<PracticeSessions.HistoryItem>> history(
      @PathVariable String family,
      @PathVariable String course,
      @RequestParam(defaultValue = "1") int page,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(
        practices.history(
            user.id(), course, family.equals("practices") ? null : kind(family), page),
        request);
  }

  @PutMapping("/single-practices/{id}/items/{position}")
  Api<PracticeSessions.Session> submit(
      @PathVariable String course,
      @PathVariable UUID id,
      @PathVariable int position,
      @RequestBody PracticeSessions.Submission input,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.submit(user.id(), course, id.toString(), position, input), request);
  }

  @PutMapping(FAMILY + "/{id}/finish")
  Api<PracticeSessions.Session> finish(
      @PathVariable String family,
      @PathVariable String course,
      @PathVariable UUID id,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.finish(user.id(), course, id.toString(), kind(family)), request);
  }

  @PutMapping("/short-practices/{id}/items/{position}/draft")
  Api<PracticeSessions.DraftReceipt> draft(
      @PathVariable String course,
      @PathVariable UUID id,
      @PathVariable int position,
      @RequestBody PracticeSessions.AnswerInput input,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.draft(user.id(), course, id.toString(), position, input), request);
  }

  @PutMapping("/short-practices/{id}/items/{position}/{action:submit|skip}")
  Api<PracticeSessions.Session> written(
      @PathVariable String course,
      @PathVariable UUID id,
      @PathVariable int position,
      @PathVariable String action,
      @RequestBody PracticeSessions.AnswerInput input,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(
        practices.submitWritten(
            user.id(), course, id.toString(), position, input, action.equals("skip")),
        request);
  }

  @PutMapping("/short-practices/{id}/items/{position}/rating")
  Api<PracticeSessions.Session> rate(
      @PathVariable String course,
      @PathVariable UUID id,
      @PathVariable int position,
      @RequestBody PracticeSessions.SelfAssessment input,
      @AuthenticationPrincipal StudentPrincipal user,
      HttpServletRequest request) {
    return Api.ok(practices.rate(user.id(), course, id.toString(), position, input), request);
  }
}
