<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ApiError, message, request } from "../api";
import type { Page } from "../api";
import { formatDate } from "../coursePresentation";
import { noteEndpoint, noteFilename } from "../materialNotes";
import type { NoteDocument, NoteEntry } from "../materialNotes";
import AppIcon from "./AppIcon.vue";

const NoteMarkdown = defineAsyncComponent(() => import("./NoteMarkdown.vue"));
const props = defineProps<{ courseId: string }>();
const route = useRoute(), router = useRouter();
const notes = ref<NoteEntry[]>([]);
const total = ref(0);
const loading = ref(true);
const error = ref("");
const expanded = ref("");
const documentNote = ref<NoteDocument>();
const detailError = ref("");
const term = computed(() => typeof route.query.noteQ === "string" ? route.query.noteQ.trim() : "");
const searchDraft = ref(term.value);
const deleteDialog = ref<HTMLDialogElement>();
const deleting = ref(false);
const deleteTarget = ref<NoteEntry>();
const deleteError = ref("");
const notice = ref("");
const pageSize = 20;
const page = computed(() => {
  const value = typeof route.query.notePage === "string" ? Number(route.query.notePage) : 1;
  return Number.isInteger(value) && value > 0 && value <= 1000000 ? value : 1;
});
let generation = 0;
let detailGeneration = 0;

function go(target: number, replace = false, keyword = term.value) {
  const location = { query: { tab: "notes", noteQ: keyword || undefined, notePage: target > 1 ? String(target) : undefined } };
  return replace ? router.replace(location) : router.push(location);
}

async function load() {
  detailGeneration++;
  expanded.value = "";
  const current = ++generation;
  loading.value = true;
  error.value = "";
  try {
    const params = new URLSearchParams({ page: String(page.value), size: String(pageSize) });
    if (term.value) params.set("q", term.value);
    const data = await request<Page<NoteEntry>>(noteEndpoint(props.courseId) + "?" + params);
    if (generation !== current) return;
    const last = Math.max(1, Math.ceil(data.total / pageSize));
    if (page.value > last) {
      await go(last, true);
      return;
    }
    notes.value = data.items;
    total.value = data.total;
  } catch (cause) {
    if (generation === current) error.value = message(cause);
  } finally {
    if (generation === current) loading.value = false;
  }
}

async function togglePreview(note: NoteEntry, retry = false) {
  const current = ++detailGeneration;
  if (expanded.value === note.materialId && !retry) {
    expanded.value = "";
    return;
  }
  expanded.value = note.materialId;
  documentNote.value = undefined;
  detailError.value = "";
  try {
    const value = await request<NoteDocument>(noteEndpoint(props.courseId, note.materialId));
    if (current === detailGeneration) documentNote.value = value;
  } catch (cause) {
    if (current === detailGeneration) detailError.value = message(cause);
  }
}

function sourceLocation(note: NoteEntry, target?: number) {
  return {
    path: `/materials/${note.materialId}/read`,
    query: { from: "notes", notes: "open", page: target ? String(target) : undefined, noteQ: term.value || undefined, notePage: page.value > 1 ? String(page.value) : undefined },
  };
}

function search(value: string) {
  notice.value = "";
  searchDraft.value = value.trim();
  void go(1, false, searchDraft.value);
}

function confirmDelete(note: NoteEntry, event: MouseEvent) {
  (event.currentTarget as HTMLElement).closest("details")?.removeAttribute("open");
  deleteTarget.value = note;
  deleteError.value = "";
  deleteDialog.value?.showModal();
}

async function removeNote() {
  const target = deleteTarget.value;
  if (!target || deleting.value) return;
  deleting.value = true;
  deleteError.value = "";
  try {
    await request(noteEndpoint(props.courseId, target.materialId) + "?expectedVersion=" + target.version, "DELETE");
    notice.value = "已删除「" + noteFilename(target.materialName) + "」。";
  } catch (cause) {
    if (!(cause instanceof ApiError && cause.code === "VERSION_CONFLICT")) {
      deleteError.value = message(cause);
      return;
    }
    notice.value = "这份笔记已有新版本，请查看后再决定是否删除。";
  } finally {
    deleting.value = false;
  }
  deleteDialog.value?.close();
  await load();
}

watch(term, value => { searchDraft.value = value; });
watch([() => props.courseId, page, term], () => { void load(); }, { immediate: true });
onBeforeUnmount(() => { generation++; detailGeneration++; });
</script>

<template>
  <section class="course-notes" aria-labelledby="course-notes-heading">
    <div class="notes-heading">
      <h2 id="course-notes-heading">课程笔记</h2>
      <span v-if="!loading && !error" class="muted">{{ total }} 份</span>
    </div>
    <form class="note-search" role="search" aria-label="搜索课程笔记" @submit.prevent="search(searchDraft)">
      <input v-model="searchDraft" type="search" maxlength="200" aria-label="课件名称或笔记正文" placeholder="搜索课件名称或笔记正文" />
      <button type="submit" class="button secondary">搜索</button>
      <button v-if="term || searchDraft" type="button" class="text-button" @click="search('')">清除</button>
    </form>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <p v-if="loading" class="state-panel" role="status">正在加载笔记…</p>
    <div v-else-if="error" class="state-panel">
      <p class="error" role="alert">{{ error }}</p>
      <button type="button" class="button secondary" @click="load">重新加载</button>
    </div>
    <p v-else-if="term && !notes.length" class="state-panel">没有找到与「{{ term }}」相关的笔记。</p>
    <div v-else-if="!notes.length" class="empty-state">
      <AppIcon name="edit" :size="28" />
      <h3>这门课还没有笔记</h3>
      <p>打开课件，在要记录的那一页点击「记笔记」。</p>
      <RouterLink class="button secondary" :to="{ query: { tab: 'materials' } }">查看课件</RouterLink>
    </div>
    <template v-else>
      <ul class="notes-list">
        <li v-for="note in notes" :key="note.materialId" class="note-row">
          <h3 class="note-title"><AppIcon name="file" :size="18" /><button class="note-open" type="button" :aria-expanded="expanded === note.materialId" @click="togglePreview(note)">{{ noteFilename(note.materialName) }}</button></h3>
          <button v-if="note.snippet" type="button" class="note-open note-snippet" @click="togglePreview(note, true)">{{ note.snippet }}</button>
          <div class="note-meta">
            <time :datetime="note.updatedAt">{{ formatDate(note.updatedAt) }}</time>
            <span v-if="note.sourceStatus !== 'AVAILABLE'">{{ note.sourceStatus === 'DELETED' ? '课件已删除' : '课件暂不可读' }}</span>
            <button type="button" class="text-button" :aria-expanded="expanded === note.materialId" @click="togglePreview(note)">
              {{ expanded === note.materialId ? "收起预览" : "预览" }}
            </button>
            <RouterLink v-if="note.sourceStatus === 'AVAILABLE'" class="text-button" :to="sourceLocation(note)">打开编辑</RouterLink>
            <a class="text-button" :href="noteEndpoint(courseId, note.materialId) + '/download'">下载 .md</a>
            <details class="note-more"><summary>更多</summary>
              <button type="button" class="text-button danger-text" @click="confirmDelete(note, $event)">删除笔记</button>
            </details>
          </div>
          <div v-if="expanded === note.materialId" class="note-detail">
            <template v-if="documentNote">
              <NoteMarkdown v-if="documentNote.markdown.trim()" :content="documentNote.markdown"
                :term="note.snippet ? term : undefined"
                :page-count="documentNote.sourceStatus === 'AVAILABLE' ? documentNote.pageCount : 0"
                @page="router.push(sourceLocation(note, $event))" />
              <p v-else class="muted">这份笔记是空的。</p>
            </template>
            <div v-else-if="detailError">
              <p class="error" role="alert">{{ detailError }}</p>
              <button type="button" class="text-button" @click="togglePreview(note, true)">重试</button>
            </div>
            <p v-else class="muted" role="status">正在加载预览…</p>
          </div>
        </li>
      </ul>
      <nav v-if="total > pageSize" class="pagination" aria-label="笔记分页">
        <button type="button" class="button secondary" :disabled="page <= 1" @click="go(page - 1)">上一页</button>
        <span>{{ page }} / {{ Math.ceil(total / pageSize) }}</span>
        <button type="button" class="button secondary" :disabled="page * pageSize >= total" @click="go(page + 1)">下一页</button>
      </nav>
    </template>
    <dialog ref="deleteDialog" class="dialog" aria-labelledby="note-delete-title" @cancel="deleting && $event.preventDefault()">
      <h2 id="note-delete-title">删除「{{ deleteTarget && noteFilename(deleteTarget.materialName) }}」整份笔记？</h2>
      <p>删除后无法恢复。原课件和课程里的复习重点会保留。</p>
      <p v-if="deleteError" class="error" role="alert">{{ deleteError }}</p>
      <div class="dialog-actions">
        <button type="button" class="button secondary" autofocus :disabled="deleting" @click="deleteDialog?.close()">取消</button>
        <button type="button" class="button danger" :disabled="deleting" @click="removeNote">{{ deleting ? "删除中…" : "确认删除" }}</button>
      </div>
    </dialog>
  </section>
</template>

<style scoped>
.notes-heading { display: flex; align-items: baseline; gap: 12px; margin-bottom: 14px; }
.notes-heading h2 { margin: 0; }
.note-search { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 16px; }
.note-search input { flex: 1 1 180px; max-width: 32rem; min-width: 0; }
.note-open { padding: 0; border: 0; background: none; font: inherit; text-align: start; color: inherit; cursor: pointer; overflow-wrap: anywhere; }
.note-open:hover { text-decoration: underline; }
.note-snippet { margin-top: 8px; color: var(--muted); }
.note-more summary { cursor: pointer; }
.notes-list { margin: 0; padding: 0; list-style: none; background: #fff; border: 1px solid var(--line); border-radius: 10px; }
.note-row { padding: clamp(14px, 2vw, 22px); }
.note-row + .note-row { border-top: 1px solid var(--line); }
.note-title { display: flex; align-items: baseline; gap: 8px; margin: 0; font-size: 16px; overflow-wrap: anywhere; }
.note-title svg { box-sizing: content-box; flex: none; align-self: center; color: var(--course-tone); background: var(--course-paper); border-radius: 3px 6px 6px 3px; border-inline-start: 2px solid var(--course-tone); padding: 8px; }
@media (min-width: 1000px) {
  .note-row { display: grid; grid-template-columns: minmax(0, 1fr) minmax(240px, auto); align-items: center; gap: 0 18px; }
  .note-title { grid-area: 1 / 1; }
  .note-snippet { grid-column: 1; padding-inline-start: 44px; }
  .note-row .note-meta { grid-area: 1 / 2; margin-top: 0; justify-content: flex-end; }
  .note-detail { grid-column: 1 / -1; }
}
.note-detail { min-width: 0; padding: 14px 0 0; margin-top: 14px; border-top: 1px solid var(--line); }
.note-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 16px; margin-top: 10px; color: var(--muted); font-size: 13px; }
</style>
