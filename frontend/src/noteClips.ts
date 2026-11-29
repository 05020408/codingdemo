export interface NoteClip {
  id: string;
  kind: "answer" | "focus";
  markdown: string;
}

interface Source {
  slideId: string;
  materialId: string;
  materialName: string;
  pageNo: number;
  available: boolean;
  changed: boolean;
}

interface AnswerTurn {
  id: string;
  question: string;
  sources: readonly Source[];
  answer: {
    explanation: string;
    supplement: string;
    limitations: string;
    citations: readonly { slideId: string }[];
  };
}

function plainMarkdown(value: string) {
  return value.replace(/\r\n?/g, "\n")
    .replace(/[\\`*_<>\[\]{}()#!|~$+-]/g, "\\$&")
    .replace(/^(\s*\d+)\./gm, "$1\\.");
}

function sourceLabel(source: Source, materialId: string) {
  const page = "第 " + source.pageNo + " 页";
  if (source.materialId !== materialId || !source.available) {
    const citation = source.materialId === materialId ? page : plainMarkdown(source.materialName) + " · " + page;
    return citation + (source.available ? "" : "（来源不可用）");
  }
  return "[" + page + "](#page-" + source.pageNo + ")" + (source.changed ? "（课件已更新）" : "");
}

export function formatAnswerNote(turn: AnswerTurn, materialId: string): NoteClip {
  const question = plainMarkdown(turn.question.replace(/\s+/g, " ").trim());
  const parts = ["## " + (question || "AI 答疑")];
  const firstSource = turn.sources[0];
  if (firstSource) parts.push("提问页：" + sourceLabel(firstSource, materialId));
  const cited = new Set(turn.answer.citations.map(citation => citation.slideId));
  const pages = turn.sources.filter(source => cited.has(source.slideId));
  if (pages.length) {
    parts.push("回答引用：" + [...new Set(pages.map(source => sourceLabel(source, materialId)))].join("、"));
  }
  for (const [label, text] of [
    ["AI 解释", turn.answer.explanation],
    ["补充解释与例子", turn.answer.supplement],
    ["回答限制", turn.answer.limitations],
  ]) {
    if (text.trim()) parts.push("### " + label + "\n\n" + plainMarkdown(text.trim()));
  }
  return { id: "answer-" + turn.id, kind: "answer", markdown: parts.join("\n\n") };
}

export interface FocusPageLink {
  materialId: string;
  materialName: string;
  pageNo: number;
  decision: string;
  needsReview: boolean;
  sourceAvailable: boolean;
  previewAvailable: boolean;
}

export function focusNoteTargets(links: readonly FocusPageLink[]) {
  const groups = new Map<string, { materialId: string; materialName: string; pages: Set<number> }>();
  for (const link of links) {
    if (link.decision !== "CONFIRMED" || link.needsReview || !link.sourceAvailable || !link.previewAvailable) continue;
    let group = groups.get(link.materialId);
    if (!group) {
      group = { materialId: link.materialId, materialName: link.materialName, pages: new Set() };
      groups.set(link.materialId, group);
    }
    group.pages.add(link.pageNo);
  }
  return Array.from(groups.values(), group => ({ ...group, pages: [...group.pages].sort((a, b) => a - b) }));
}

export function formatFocusNote(focus: { id: string; content: string }, pages: number[]): NoteClip {
  const references = pages.map(page => `[第 ${page} 页](#page-${page})`);
  return {
    id: "focus-" + focus.id, kind: "focus",
    markdown: "## 复习重点\n\n" + plainMarkdown(focus.content.trim()) + "\n\n关联页：" + references.join("、"),
  };
}

function marker(clip: NoteClip) {
  // A Markdown reference definition is hidden in the preview and survives saving and export.
  return "[zhijian-note-" + clip.id + "]: " + (clip.kind === "answer" ? "#ai-answer" : "#focus");
}

// Keep reference definitions on disk so previously saved clips remain identifiable.
const clipDefinition = /^\[zhijian-note-(?:focus|answer)-[a-f0-9-]{36}\]: #(?:focus|ai-answer)\r?\n(?:\r?\n)?/gim;

export function noteEditorText(markdown: string) {
  return markdown.replace(clipDefinition, "");
}

export function updateNoteEditorText(markdown: string, edited: string) {
  if (!edited) return "";
  const original = noteEditorText(markdown);
  if (original === edited) return markdown;
  let start = 0;
  while (start < original.length && start < edited.length && original[start] === edited[start]) start++;
  let end = original.length;
  let newEnd = edited.length;
  while (end > start && newEnd > start && original[end-1] === edited[newEnd-1]) { end--; newEnd--; }

  const pieces: string[] = [];
  let hidden = 0, cursor = 0;
  for (const match of markdown.matchAll(clipDefinition)) {
    const anchor = match.index! - hidden;
    hidden += match[0].length;
    if (anchor > start && anchor < end) continue;
    const shifted = anchor <= start ? anchor : anchor + newEnd - end;
    // When two lines are joined, keep the definition at the start of the resulting line.
    const at = shifted === 0 ? 0 : edited.lastIndexOf("\n", shifted - 1) + 1;
    pieces.push(edited.slice(cursor, at), match[0]);
    cursor = at;
  }
  return pieces.join("") + edited.slice(cursor);
}

function openFence(markdown: string) {
  let opened = "";
  for (const line of markdown.split("\n")) {
    const matched = /^ {0,3}(`{3,}|~{3,})(.*)$/.exec(line);
    if (!matched) continue;
    const [, fence = "", rest = ""] = matched;
    if (opened) {
      if (fence[0] === opened[0] && fence.length >= opened.length && !rest.trim()) opened = "";
    } else if (fence[0] === "~" || !rest.includes("`")) opened = fence;
  }
  return opened;
}

export function appendNoteClip(markdown: string, clip: NoteClip) {
  const reference = marker(clip);
  const existing = ("\n" + markdown + "\n").indexOf("\n" + reference + "\n");
  const blockOffset = reference.length + 2;
  if (existing >= 0) {
    return { markdown, position: Math.min(markdown.length, existing + blockOffset), added: false };
  }
  const fence = openFence(markdown);
  const separator = fence ? "\n" + fence + "\n\n" : markdown ? "\n\n" : "";
  const prefix = markdown + separator + reference + "\n\n";
  return { markdown: prefix + clip.markdown + "\n", position: prefix.length, added: true };
}
