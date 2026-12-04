<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ApiError, message, request } from "../api";
import { kinds, origins } from "../questions";
import {
  outcomeLabels,
  practiceEndpoint,
  ratingLabels,
  type PracticeKind,
  type Rating,
} from "../practices";
import PracticeLauncher from "./PracticeLauncher.vue";
import MistakeFocusDashboard from "./MistakeFocusDashboard.vue";

interface Mistake {
  id: string;
  stem: string;
  kind: PracticeKind;
  origin: keyof typeof origins;
  wrongCount: number;
  lastWrongAt: string;
  recentResult: keyof typeof ratingLabels | keyof typeof outcomeLabels | null;
  deleted: boolean;
}
interface Listing {
  items: Mistake[];
  total: number;
  singleCount: number;
  shortCount: number;
}
interface Attempt {
  practiceId: string;
  position: number;
  version: number;
  time: string;
  outcome: keyof typeof outcomeLabels;
  rating: Rating | null;
}
function recentLabel(value: Mistake["recentResult"]) {
  if (!value) return "暂无记录";
  return value in ratingLabels ? ratingLabels[value as Rating] : outcomeLabels[value as keyof typeof outcomeLabels];
}
const props = defineProps<{ courseId: string }>();
const route = useRoute(),
  router = useRouter();
const base = "/api/courses/" + encodeURIComponent(props.courseId) + "/mistakes";
const byQuestion = computed(() => route.query.wrongView === "list" ||
  (route.query.wrongView !== "focus" && !!(route.query.wrongId || route.query.wrongPage || route.query.wrongKind)));
const kind=computed(()=>route.query.wrongKind==="SHORT" || route.query.wrongKind==="SINGLE" ? route.query.wrongKind : undefined);
const page = computed(() => {
  const n = Number(route.query.wrongPage);
  return Number.isInteger(n) && n > 0 && n <= 1000000 ? n : 1;
});
const expanded = computed(() =>
  typeof route.query.wrongId === "string" ? route.query.wrongId : "",
);
const listing = ref<Listing>(),
  loading = ref(true),
  action = ref(false);
const error = ref(""),
  notice = ref("");
const history = ref<Attempt[]>([]),
  historyPage = ref(1),
  more = ref(false);
const historyError = ref(""),
  historyBusy = ref(false);
let listRun = 0,
  historyRun = 0,
  alive = true;
let retryQuestion = "",
  retryId = "";

function query(n: number, id?: string) {
  return {
    tab: "questions",
    book: "mistakes",
    wrongView: "list",
    wrongKind: kind.value,
    wrongPage: n > 1 ? String(n) : undefined,
    wrongId: id || undefined,
  };
}
function date(value: string) {
  return new Date(value).toLocaleString("zh-CN", { hour12: false });
}

async function load() {
  const run = ++listRun;
  loading.value = true;
  error.value = "";
  try {
    const result = await request<Listing>(base + "?page=" + page.value + (kind.value ? "&kind="+kind.value : ""));
    if (run !== listRun) return;
    const last = Math.max(1, Math.ceil(result.total / 20));
    if (page.value > last) {
      await router.replace({ query: query(last) });
      return;
    }
    listing.value = result;
  } catch (cause) {
    if (run === listRun) error.value = message(cause);
  } finally {
    if (run === listRun) loading.value = false;
  }
}
async function loadHistory(n: number) {
  const run = ++historyRun;
  historyError.value = "";
  historyBusy.value = false;
  if (n === 1) {
    historyPage.value = 1;
    history.value = [];
    more.value = false;
  }
  if (!expanded.value) return;
  historyBusy.value = true;
  try {
    const data = await request<Attempt[]>(
      base + "/" + encodeURIComponent(expanded.value) + "/attempts?page=" + n,
    );
    if (run !== historyRun) return;
    history.value = n === 1 ? data : [...history.value, ...data];
    historyPage.value = n;
    more.value = data.length === 10;
  } catch (cause) {
    if (run === historyRun) historyError.value = message(cause);
  } finally {
    if (run === historyRun) historyBusy.value = false;
  }
}
function location(item: Pick<Mistake, "id" | "kind">, practice: string, step?: number, group?: string) {
  const family = item.kind === "SHORT" ? "short-practices" : "practices";
  return {
    path: "/courses/" + props.courseId + "/" + family + "/" + practice,
    query: {
      ...(group ? { ...route.query, wrongView: "focus", wrongGroup: group } : query(page.value, item.id)),
      step: step ? String(step) : undefined,
    },
  };
}
async function retry(item: Pick<Mistake, "id" | "kind">, group?: string) {
  if (action.value) return;
  action.value = true;
  error.value = "";
  if (retryQuestion !== item.id) {
    retryQuestion = item.id;
    retryId = crypto.randomUUID();
  }
  try {
    await request(practiceEndpoint(props.courseId, retryId, item.kind), "PUT", {
      count: 1,
      mistakeScope: item.id,
    });
    if (alive) await router.push(location(item, retryId, undefined, group));
  } catch (cause) {
    if (alive) {
      if (cause instanceof ApiError && cause.status === 422 && byQuestion.value) await load();
      error.value = message(cause);
    }
  } finally {
    action.value = false;
  }
}
async function dismiss(item: Mistake) {
  if (action.value) return;
  action.value = true;
  error.value = "";
  notice.value = "";
  try {
    await request(base + "/" + item.id + "/dismissal", "PUT", {
      expectedCount: item.wrongCount,
    });
    if (!alive) return;
    if (expanded.value === item.id)
      await router.replace({ query: query(page.value) });
    notice.value = "已移出错题本，历次作答仍可在练习记录中查看。";
    await load();
  } catch (cause) {
    if (alive) {
      if (cause instanceof ApiError && cause.status === 409) await load();
      error.value = message(cause);
    }
  } finally {
    action.value = false;
  }
}
watch([page,kind,byQuestion], () => {
  error.value = ""; notice.value = "";
  if (byQuestion.value) void load();
  else listRun++;
}, { immediate: true });
watch(expanded, () => loadHistory(1), { immediate: true });
onBeforeUnmount(() => {
  alive = false;
  listRun++;
  historyRun++;
});
</script>
<template>
  <section class="mistake-book" aria-labelledby="mistake-title">
    <header>
      <h2 id="mistake-title">错题本</h2>
      <span v-if="byQuestion && listing && !loading" class="muted"
        >{{ listing.total }} 道</span
      >
      <RouterLink class="button secondary" :to="{ query: { tab: 'questions' } }"
        >返回课程题库</RouterLink
      >
    </header>
    <nav class="book-views" aria-label="错题查看方式">
      <RouterLink :aria-current-value="!byQuestion ? 'page' : 'false'" :to="{query:{tab:'questions',book:'mistakes',wrongView:'focus'}}">按重点看</RouterLink>
      <RouterLink :aria-current-value="byQuestion ? 'page' : 'false'" :to="{query:{tab:'questions',book:'mistakes',wrongView:'list'}}">全部错题</RouterLink>
    </nav>
    <template v-if="!byQuestion">
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <MistakeFocusDashboard :course-id="courseId" :busy="action" @retry="retry" />
    </template>
    <template v-else>
    <label v-if="listing" class="mistake-filter">题型
      <select aria-label="错题题型" :value="kind || ''" @change="router.replace({query:{...query(1),wrongKind:($event.target as HTMLSelectElement).value || undefined}})">
        <option value="">全部题型</option><option value="SINGLE">单选题</option><option value="SHORT">简答题</option>
      </select>
    </label>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <p v-if="error" class="error" role="alert">
      {{ error }} <button class="text-button" @click="load">刷新列表</button>
    </p>
    <p v-if="loading" class="state-panel" role="status">正在读取错题…</p>
    <template v-else-if="listing">
      <p v-if="listing.total === 0" class="state-panel">
        {{ kind ? '当前题型暂无错题' : '暂无待巩固的错题' }}
      </p>
      <PracticeLauncher
        v-if="kind && (kind==='SHORT' ? listing.shortCount : listing.singleCount)"
        :fixed-kind="kind"
        :course-id="courseId"
        mistakes-only
        origin=""
        material=""
        focus=""
        :single-count="listing.singleCount"
        :short-count="listing.shortCount"
      />
      <ul v-if="listing.items.length" class="mistake-list">
        <li v-for="item in listing.items" :key="item.id">
          <small
            >{{ kinds[item.kind] }} · {{ origins[item.origin] }} · 累计需复习
            {{ item.wrongCount }} 次</small
          >
          <h3>{{ item.stem }}</h3>
          <small>最近作答：{{ recentLabel(item.recentResult) }} · 上次收录 {{ date(item.lastWrongAt) }}</small>
          <div class="actions">
            <button
              v-if="!item.deleted"
              class="button secondary"
              :disabled="action"
              @click="retry(item)"
            >
              重练此题
            </button>
            <span v-else class="muted">原题已删除，可查看历史作答</span>
            <button
              class="text-button"
              :aria-expanded="expanded === item.id"
              @click="
                router.replace({
                  query: query(
                    page,
                    expanded === item.id ? undefined : item.id,
                  ),
                })
              "
            >
              历次作答
            </button>
            <button
              class="text-button"
              :disabled="action"
              @click="dismiss(item)"
            >
              移出待巩固
            </button>
          </div>
          <section
            v-if="expanded === item.id"
            class="attempts"
            aria-label="历次作答"
          >
            <ul>
              <li v-for="a in history" :key="a.practiceId">
                <RouterLink :to="location(item, a.practiceId, a.position)"
                  >{{ date(a.time) }} ·
                  {{
                    a.rating ? ratingLabels[a.rating] : outcomeLabels[a.outcome]
                  }}
                  · 题目 v{{ a.version }}</RouterLink
                >
              </li>
            </ul>
            <p v-if="historyBusy" role="status">正在读取作答…</p>
            <p v-if="historyError" class="error">
              {{ historyError }}
              <button
                class="text-button"
                @click="loadHistory(history.length ? historyPage + 1 : 1)"
              >
                重试
              </button>
            </p>
            <button
              v-else-if="more && !historyBusy"
              class="text-button"
              @click="loadHistory(historyPage + 1)"
            >
              更多作答
            </button>
          </section>
        </li>
      </ul>
      <nav v-if="listing.total > 20" aria-label="错题分页">
        <button
          class="button secondary"
          :disabled="page === 1"
          @click="router.push({ query: query(page - 1) })"
        >
          上一页
        </button>
        <span>{{ page }} / {{ Math.ceil(listing.total / 20) }}</span>
        <button
          class="button secondary"
          :disabled="page * 20 >= listing.total"
          @click="router.push({ query: query(page + 1) })"
        >
          下一页
        </button>
      </nav>
    </template>
    </template>
  </section>
</template>
<style scoped>
.mistake-book header,
.actions,
.mistake-book nav {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  flex-wrap: wrap;
}
header h2 {
  margin: 0;
}
.book-views { margin-block: 1rem; border-bottom: 1px solid var(--line); }
.book-views a { padding: .55rem .8rem; color: var(--muted); text-decoration: none; border-bottom: 2px solid transparent; }
.book-views a[aria-current="page"] { color: var(--ink); font-weight: 700; border-color: #16827a; }
header a {
  margin-inline-start: auto;
}
.mistake-filter { display: flex; align-items: center; width: fit-content; flex-wrap: wrap; gap: .65rem; color: var(--muted); }
.mistake-filter select { font: inherit; padding: .5rem 1rem; border: 1px solid var(--line); border-radius: 7px; background: white; color: var(--ink); }
.mistake-list {
  padding: 0;
  list-style: none;
  border: 1px solid var(--line);
  border-radius: 0.65rem;
  background: white;
}
.mistake-list > li {
  padding: 1rem 1.25rem;
}
.mistake-list > li + li {
  border-top: 1px solid var(--line);
}
.mistake-list h3 {
  font-size: 1rem;
  margin: 0.4rem 0;
  white-space: pre-line;
  overflow-wrap: anywhere;
}
small {
  color: var(--muted);
}
.actions {
  margin-top: 0.7rem;
}
.attempts {
  margin-top: 0.8rem;
  border-top: 1px solid var(--line);
}
.attempts ul {
  padding-inline-start: 1.4rem;
}
.attempts li {
  margin: 0.45rem 0;
}
</style>
