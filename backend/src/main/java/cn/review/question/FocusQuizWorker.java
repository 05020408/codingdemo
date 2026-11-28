package cn.review.question;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
class FocusQuizWorker {
  private final FocusQuizService quizzes;

  FocusQuizWorker(FocusQuizService quizzes) {
    this.quizzes = quizzes;
  }

  @Scheduled(fixedDelayString = "${app.jobs.poll-delay-ms:1000}")
  public void tick() {
    quizzes.runOne();
  }
}
