export const origins = { MATERIAL: "课件生成", FOCUS: "重点生成", UPLOAD: "上传习题" };
export const kinds = { SINGLE: "单选题", SHORT: "简答题" };
export interface QuestionItem {
  id: string;
  kind: keyof typeof kinds;
  origin: keyof typeof origins;
  favorite: boolean;
  deleted: boolean;
  stem: string;
  version: number;
}
export interface QuestionBody {
  stem: string;
  options: { id: string; text: string }[];
  answer: string;
  explanation: string;
}
export interface QuestionDetail {
  item: QuestionItem;
  body: QuestionBody;
  focusId: string | null;
  focusLabel: string | null;
  focusAvailable: boolean;
  fileName: string | null;
  filePosition: string | null;
  pages: { materialId: string; materialName: string; pageNo: number; available: boolean }[];
}
export interface BankListing {
  items: QuestionItem[];
  total: number;
  singleCount: number;
  shortCount: number;
  materials: { id: string; label: string }[];
  focuses: { id: string; label: string }[];
}
export function questionEndpoint(courseId: string, id?: string) {
  const bank = "/api/courses/" + encodeURIComponent(courseId) + "/questions";
  return id ? bank + "/" + encodeURIComponent(id) : bank;
}
