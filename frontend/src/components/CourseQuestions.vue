<script setup lang="ts">
import StudyResume from "./StudyResume.vue";
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ApiError, message, request } from "../api";
import {
  kinds,
  origins,
  questionEndpoint,
  type BankListing,
  type QuestionDetail,
  type QuestionItem,
} from "../questions";
import QuestionFavorite from "./QuestionFavorite.vue";
import QuestionImport from "./QuestionImport.vue";
import QuestionEditor from "./QuestionEditor.vue";
import PracticeLauncher from "./PracticeLauncher.vue";

const props = defineProps<{ courseId: string }>();
const route = useRoute(),
  router = useRouter();
function param(key: string) {
  const value = route.query[key];
  return typeof value === "string" ? value : "";
}
const origin = computed(() => param("qOrigin")),
  material = computed(() => param("qMaterial")),
  focus = computed(() => param("qFocus"));
const page = computed(() => {
  const value = Number(param("qPage"));
  return Number.isInteger(value) && value > 0 && value <= 1000000 ? value : 1;
});
const favoritesOnly = computed(() => param("book") === "favorites");
const id = computed(() => param("qId"));
const list = ref<BankListing>(),
  detail = ref<QuestionDetail>();
const loading = ref(true),
  error = ref(""),
  detailError = ref(""),
  notice = ref("");
const editor = ref<QuestionDetail>(),
  deletion = ref<QuestionItem>(),
  dialog = ref<HTMLDialogElement>(),
  deleting = ref(false),
  deleteError = ref("");
const importing = ref(false);
async function imported(count: number, skipped: number) {
  importing.value = false;
  notice.value = "已导入 " + count + " 道习题" + (skipped ? "，跳过 " + skipped + " 道重复题。" : "。");
  await nextTick();
  if (count > 0) await router.replace({query:{tab:"questions",qOrigin:"UPLOAD"}});
  await load();
}
let listRun = 0,
  detailRun = 0;
function query(changes: Record<string, string | undefined>) {
  return {
    tab: "questions",
    book: favoritesOnly.value ? "favorites" : undefined,
    qPage: page.value > 1 ? String(page.value) : undefined,
    qId: id.value || undefined,
    qOrigin: origin.value || undefined,
    qMaterial: material.value || undefined,
    qFocus: focus.value || undefined,
    ...changes,
  };
}
function filter(key: string, event: Event) {
  notice.value = "";
  void router.push({
    query: query({
      [key]: (event.target as HTMLSelectElement).value || undefined,
      qId: undefined,
      qPage: undefined,
    }),
  });
}
function go(target: number, replace = false) {
  const location = { query: query({ qPage: target > 1 ? String(target) : undefined, qId: undefined }) };
  return replace ? router.replace(location) : router.push(location);
}
async function load() {
  const run = ++listRun;
  loading.value = true;
  error.value = "";
  try {
    const params = new URLSearchParams({
      page: String(page.value),
      favoritesOnly: String(favoritesOnly.value),
      origin: origin.value,
      material: material.value,
      focus: focus.value,
    });
    if (!origin.value) params.delete("origin");
    const data = await request<BankListing>(questionEndpoint(props.courseId) + "?" + params);
    if (run !== listRun) return;
    const last = Math.max(1, Math.ceil(data.total / 20));
    if (page.value > last) {
      await go(last, true);
      return;
    }
    list.value = data;
  } catch (cause) {
    if (run === listRun) error.value = message(cause);
  } finally {
    if (run === listRun) loading.value = false;
  }
}
async function loadDetail() {
  const run = ++detailRun;
  detail.value = undefined;
  detailError.value = "";
  if (!id.value) return;
  try {
    const data = await request<QuestionDetail>(questionEndpoint(props.courseId, id.value));
    if (run === detailRun) detail.value = data;
  } catch (cause) {
    if (run === detailRun) detailError.value = message(cause);
  }
}
async function favoriteSaved(questionId: string, favorite: boolean) {
  const item = list.value?.items.find(q => q.id === questionId);
  if (item) item.favorite = favorite;
  if (detail.value?.item.id === questionId) detail.value.item.favorite = favorite;
  if (favoritesOnly.value && !favorite) {
    if (id.value === questionId) await router.replace({query: query({qId: undefined})});
    await load();
  }
}
async function saved(value: QuestionDetail) {
  editor.value = undefined;
  detail.value = value;
  notice.value = "修改已保存";
  if (page.value > 1) {
    // An edited question moves to the top of the filtered list.
    await nextTick();
    await router.replace({ query: query({ qPage: undefined }) });
  } else await load();
}
async function confirmDelete(item: QuestionItem) {
  deletion.value = item;
  deleteError.value = "";
  await nextTick();
  dialog.value?.showModal();
}
async function remove() {
  if (!deletion.value || deleting.value) return;
  deleting.value = true;
  try {
    const item = deletion.value;
    await request(questionEndpoint(props.courseId, item.id) + "?expectedVersion=" + item.version, "DELETE");
    dialog.value?.close();
    notice.value = "题目已删除";
    await router.replace({ query: query({ qId: undefined }) });
    await load();
  } catch (cause) {
    if (cause instanceof ApiError && cause.code === "VERSION_CONFLICT") {
      dialog.value?.close();
      notice.value = "题目已更新，请核对新版后再删除。";
      await Promise.all([load(), loadDetail()]);
    } else deleteError.value = message(cause);
  } finally {
    deleting.value = false;
  }
}
watch([() => props.courseId, origin, material, focus, page, favoritesOnly], load, { immediate: true });
watch([() => props.courseId, id], loadDetail, { immediate: true });
onBeforeUnmount(() => {
  listRun++;
  detailRun++;
});
</script>

<template>
  <section aria-labelledby="bank-title" class="question-bank">
    <header>
      <h2 id="bank-title">{{ favoritesOnly ? "我的收藏" : "课程题库" }}</h2>
      <span v-if="list && !loading && !error" class="muted">{{ list.total }} 道</span>
      <div class="bank-actions">
      <RouterLink class="button secondary" :to="{query:{tab:'questions',book:favoritesOnly ? undefined : 'favorites'}}">
        {{ favoritesOnly ? "返回课程题库" : "我的收藏" }}
      </RouterLink>
      <RouterLink class="button secondary" :to="{query:{tab:'questions',book:'mistakes'}}">错题本</RouterLink>
      <button v-if="!favoritesOnly" class="button secondary" @click="importing=true">导入习题</button>
      </div>
    </header>
    <QuestionImport v-if="importing" :course-id="courseId" @close="importing=false" @imported="imported" />
    <div class="bank-filters">
      <div>
        <label for="bank-origin">来源</label>
        <select id="bank-origin" :value="origin" @change="filter('qOrigin', $event)">
          <option value="">全部来源</option>
          <option v-for="(label, key) in origins" :key="key" :value="key">{{ label }}</option>
        </select>
      </div>
      <div>
        <label for="bank-material">课件</label>
        <select id="bank-material" :value="material" @change="filter('qMaterial', $event)">
          <option value="">全部课件</option>
          <option v-if="material && !list?.materials.some((m) => m.id === material)" :value="material">
            当前课件
          </option>
          <option v-for="m in list?.materials" :key="m.id" :value="m.id">{{ m.label }}</option>
        </select>
      </div>
      <div>
        <label for="bank-focus">复习重点</label>
        <select id="bank-focus" :value="focus" @change="filter('qFocus', $event)">
          <option value="">全部重点</option>
          <option v-if="focus && !list?.focuses.some((f) => f.id === focus)" :value="focus">当前重点</option>
          <option v-for="f in list?.focuses" :key="f.id" :value="f.id">{{ f.label }}</option>
        </select>
      </div>
      <RouterLink v-if="origin || material || focus" class="text-button" :to="{ query: { tab: 'questions', book: favoritesOnly ? 'favorites' : undefined } }"
        >清除筛选</RouterLink
      >
    </div>
    <StudyResume v-if="!favoritesOnly" :course-id="courseId" practice-only :origin="origin" :material="material" :focus="focus" />
    <PracticeLauncher v-if="list && (!favoritesOnly || list.singleCount || list.shortCount)" :favorites-only="favoritesOnly" :course-id="courseId" :origin="origin" :material="material" :focus="focus"
      :short-count="loading || error ? 0 : list.shortCount"
      :single-count="loading || error ? 0 : list.singleCount" />
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <p v-if="loading" class="state-panel" role="status">正在读取题库…</p>
    <p v-else-if="error" class="error" role="alert">
      {{ error }} <button class="text-button" @click="load">重试</button>
    </p>
    <template v-else-if="list">
      <p v-if="!list.items.length" class="state-panel">
        {{ origin || material || focus ? "没有符合筛选条件的习题。" : favoritesOnly ? "还没有收藏。在题库或练习中点击「收藏此题」即可加入。" : "这门课还没有习题。" }}
        <span v-if="!favoritesOnly" class="bank-actions">
          <RouterLink class="text-button" :to="{query:{tab:'materials'}}">从课件出题</RouterLink>
          <RouterLink class="text-button" :to="{query:{tab:'focus',focus:focus || undefined}}">从重点出题</RouterLink>
        </span>
      </p>
      <ul v-else class="bank-list">
        <li v-for="item in list.items" :key="item.id">
          <div class="question-row-head">
            <span class="question-meta">{{ kinds[item.kind] }} · {{ origins[item.origin] }}</span>
            <QuestionFavorite :course-id="courseId" :question-id="item.id" :favorite="item.favorite" :deleted="item.deleted" @saved="favoriteSaved" />
          </div>
          <p v-if="item.deleted">{{item.stem}} <small class="muted">题目已删除，无法练习</small></p>
          <button
            v-else class="question-stem"
            :aria-expanded="id === item.id"
            @click="router.push({ query: query({ qId: id === item.id ? undefined : item.id }) })"
          >
            {{ item.stem }}
          </button>
          <div v-if="!item.deleted && id === item.id" class="question-detail">
            <p v-if="detailError" class="error" role="alert">
              {{ detailError }} <button class="text-button" @click="loadDetail">重试</button>
            </p>
            <p v-else-if="!detail" role="status">正在读取题目…</p>
            <template v-else>
              <ol v-if="detail.body.options.length" type="A">
                <li v-for="option in detail.body.options" :key="option.id">{{ option.text }}</li>
              </ol>
              <details class="answer">
                <summary>参考答案与解析</summary>
                <p>
                  {{
                    detail.item.kind === "SINGLE"
                      ? detail.body.options.find((o) => o.id === detail?.body.answer)?.text ||
                        "原题未提供答案"
                      : detail.body.answer || "原题未提供答案"
                  }}
                </p>
                <p v-if="detail.body.explanation">{{ detail.body.explanation }}</p>
              </details>
              <h3>题目来源</h3>
              <p v-if="detail.fileName">{{ detail.fileName }} · {{ detail.filePosition }}</p>
              <p v-if="detail.focusId">
                <RouterLink
                  v-if="detail.focusAvailable"
                  :to="{ query: { tab: 'focus', focus: detail.focusId }, hash: '#focus-results' }"
                  >{{ detail.focusLabel }}</RouterLink
                >
                <span v-else>{{ detail.focusLabel }}（重点已删除）</span>
              </p>
              <ul v-if="detail.pages.length" class="source-pages">
                <li v-for="s in detail.pages" :key="s.materialId + ':' + s.pageNo">
                  <RouterLink
                    v-if="s.available"
                    :to="{
                      path: '/materials/' + s.materialId + '/read',
                      query: { ...query({}), tab: undefined, from: 'questions', page: String(s.pageNo) },
                    }"
                    >{{ s.materialName }} · 第 {{ s.pageNo }} 页</RouterLink
                  >
                  <span v-else>{{ s.materialName }} · 第 {{ s.pageNo }} 页（原页暂不可用）</span>
                </li>
              </ul>
              <button v-if="detail.pages.some(s => !s.available)" class="text-button" @click="loadDetail">刷新原页状态</button>
              <div class="item-actions">
                <button class="button secondary" @click="editor = detail">编辑题目</button>
                <button class="text-button danger-text" @click="confirmDelete(detail.item)">删除题目</button>
                <small class="muted">版本 {{ detail.item.version }}</small>
              </div>
            </template>
          </div>
        </li>
      </ul>
      <nav v-if="list.total > 20" class="pagination" aria-label="题库分页">
        <button class="button secondary" :disabled="page <= 1" @click="go(page - 1)">上一页</button>
        <span>{{ page }} / {{ Math.ceil(list.total / 20) }}</span>
        <button class="button secondary" :disabled="page * 20 >= list.total" @click="go(page + 1)">
          下一页
        </button>
      </nav>
    </template>
    <QuestionEditor
      v-if="editor"
      :course-id="courseId"
      :question="editor"
      @close="editor = undefined"
      @saved="saved"
      @refreshed="
        (value) => {
          detail = value;
          load();
        }
      "
    />
    <dialog
      ref="dialog"
      class="dialog"
      aria-labelledby="delete-question-heading"
      @cancel="deleting && $event.preventDefault()"
    >
      <h2 id="delete-question-heading">删除这道题？</h2>
      <p class="delete-stem">{{ deletion?.stem }}</p>
      <p v-if="deleteError" class="error" role="alert">{{ deleteError }}</p>
      <div class="dialog-actions">
        <button class="button secondary" autofocus :disabled="deleting" @click="dialog?.close()">取消</button>
        <button class="button danger" :disabled="deleting" @click="remove">确认删除</button>
      </div>
    </dialog>
  </section>
</template>
<style scoped>
.question-bank header,
.item-actions,
.bank-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}
.question-row-head { display: flex; justify-content: space-between; align-items: center; gap: .6rem; flex-wrap: wrap; }
.bank-actions { display: flex; flex-wrap: wrap; gap: .5rem; margin-inline-start: auto; }
.question-bank h2 {
  margin: 0;
}
.bank-filters {
  display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)) auto;
  align-items: end; padding: 14px 16px; background: white; border: 1px solid var(--line);
  border-radius: 10px; margin: 16px 0;
}
.bank-filters > div {
  display: grid;
  gap: 4px;
  max-width: 100%;
  min-width: 0;
}
.bank-filters label {
  margin: 0;
  color: var(--muted);
  font-size: 13px;
}
.bank-filters select {
  width: 100%; min-height: 40px; padding: 6px 9px; border: 1px solid var(--line); border-radius: 7px; background: white; color: var(--ink); font: inherit;
}
.bank-list {
  list-style: none;
  margin: 0;
  padding: 0;
  background: white;
  border: 1px solid var(--line);
  border-radius: 10px;
}
.bank-list > li {
  padding: 16px 20px;
}
.bank-list > li + li,
.question-detail {
  border-top: 1px solid var(--line);
}
.question-meta { display: inline-block; padding: 3px 8px; background: var(--accent-soft); color: var(--accent); border-radius: 4px; font-size: 12px; }
.bank-list > li:has(.question-stem[aria-expanded="true"]) { box-shadow: inset 3px 0 var(--accent); }
.question-detail .answer { padding: .7rem 1rem; border-radius: 6px; background: #f2f6f5; }
.question-stem {
  display: block;
  width: 100%;
  padding: 6px 0;
  border: 0;
  background: none;
  color: var(--ink);
  text-align: start;
  cursor: pointer;
  font: inherit;
  font-weight: 650;
}
.question-stem,
.question-detail,
.delete-stem {
  overflow-wrap: anywhere;
  white-space: pre-line;
}
.question-stem:hover,
.question-stem[aria-expanded="true"] {
  color: var(--accent);
}
.question-detail {
  margin-top: 8px;
  padding-top: 14px;
}
.question-detail h3 {
  margin: 16px 0 6px;
  font-size: 14px;
}
.question-detail p {
  margin: 6px 0;
}
.answer summary {
  cursor: pointer;
  font-weight: 600;
}
.source-pages {
  margin: 0;
  padding-inline-start: 18px;
}
.item-actions {
  margin-top: 14px;
}
.item-actions small {
  margin-inline-start: auto;
}
.delete-stem {
  max-height: 9rem;
  overflow: auto;
}
@media (max-width: 750px) {
  .bank-actions { flex-basis: 100%; margin-inline-start: 0; }
  .bank-actions .button { min-height: 38px; padding: 7px 12px; }
  .bank-filters { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; padding: 12px; }
  .bank-filters > div:first-child { grid-column: 1 / -1; }
}
</style>
