import type { QuestionBody, QuestionDetail } from "./questions";

export type PracticeKind = "SINGLE" | "SHORT";
export const ratingLabels = { UNFAMILIAR: "不会", PARTIAL: "部分掌握", MASTERED: "已掌握" };
export type Rating = keyof typeof ratingLabels;
export const outcomeLabels = {
  REVEALED: "待自评",
  RATED: "已自评",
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
  favorite: boolean;
  deleted: boolean;
  mistakeCount: number;
  canResolveMistake: boolean;
  stem: string;
  options: QuestionBody["options"];
  outcome: keyof typeof outcomeLabels;
  written?: { text: string; draftVersion: number; hasReference: boolean; rating: Rating | null };
  feedback?: {
    selectedId?: string;
    correctId?: string;
    reference?: string;
    explanation: string;
    pages: QuestionDetail["pages"];
  };
}
export interface Practice {
  id: string;
  kind: PracticeKind;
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
  kind: PracticeKind;
  createdAt: string;
  finished: boolean;
  total: number;
  completed: number;
}
export function practiceEndpoint(course: string, practice?: string, kind: PracticeKind = "SINGLE") {
  const root =
    "/api/courses/" +
    encodeURIComponent(course) +
    (kind === "SHORT" ? "/short-practices" : "/single-practices");
  return practice ? root + "/" + encodeURIComponent(practice) : root;
}
