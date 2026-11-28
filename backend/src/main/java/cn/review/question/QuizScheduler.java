package cn.review.question;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
class QuizScheduler {
  private final QuizWorker quizzes;

  QuizScheduler(QuizWorker quizzes) {
    this.quizzes = quizzes;
  }

  @Scheduled(fixedDelayString = "${app.jobs.poll-delay-ms:1000}")
  public void focus() {
    quizzes.runOne(QuestionBank.Origin.FOCUS);
  }

  @Scheduled(fixedDelayString = "${app.jobs.poll-delay-ms:1000}")
  public void material() {
    quizzes.runOne(QuestionBank.Origin.MATERIAL);
  }
}
