import type { QuestionBody, QuestionDetail } from "./questions";

export const outcomeLabels = {
  PENDING: "未作答",
  SKIPPED: "已跳过",
  CORRECT: "答对了",
  INCORRECT: "答错了",
  UNGRADED: "未判分",
};
export interface PracticeItem {
  position: number;
  questionId: string;
  version: number;
  stem: string;
  options: QuestionBody["options"];
  outcome: keyof typeof outcomeLabels;
  feedback?: { selectedId: string; correctId: string; explanation: string; pages: QuestionDetail["pages"] };
}
export interface Practice {
  id: string;
  finished: boolean;
  items: PracticeItem[];
  score: {
    graded: number;
    correct: number;
    skipped: number;
    pending: number;
    ungraded: number;
    percent: number | null;
  };
}
export interface PracticeHistory {
  id: string;
  createdAt: string;
  finished: boolean;
  total: number;
  completed: number;
}
export function practiceEndpoint(course: string, practice?: string) {
  const root = "/api/courses/" + encodeURIComponent(course) + "/single-practices";
  return practice ? root + "/" + encodeURIComponent(practice) : root;
}
