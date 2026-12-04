<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from "vue-router";
import { ApiError, message, request } from "../api";
import QuestionFavorite from "../components/QuestionFavorite.vue";
import ShortAnswerEditor from "../components/ShortAnswerEditor.vue";
import {
  practiceEndpoint,
  outcomeLabels,
  ratingLabels,
  type Rating,
  type PracticeKind,
  type Practice,
  type PracticeItem,
} from "../practices";
const props = withDefaults(defineProps<{ kind?: PracticeKind }>(), { kind: "SINGLE" });
const short = props.kind === "SHORT";
const editor = ref<InstanceType<typeof ShortAnswerEditor>>();
const route = useRoute(),
  router = useRouter();
const course = String(route.params.id),
  id = String(route.params.practice),
  endpoint = practiceEndpoint(course, id, props.kind);
const session = ref<Practice>(),
  busy = ref(false),
  loading = ref(true),
  error = ref(""),
  choice = ref("");
const bankFilters = computed(() => ({
  book: route.query.book === "mistakes" || route.query.book === "favorites" ? route.query.book : undefined,
  resumeFrom: route.query.resumeFrom,
  wrongKind: route.query.wrongKind,
  wrongView: route.query.wrongView,
  wrongGroup: route.query.wrongGroup,
  wrongScope: route.query.wrongScope,
  wrongPage: route.query.wrongPage,
  wrongId: route.query.wrongId,
  qOrigin: route.query.qOrigin,
  qFocus: route.query.qFocus,
  qMaterial: route.query.qMaterial,
  qPage: route.query.qPage,
}));
const summary = computed(
  () => !!session.value?.finished && (!route.query.step || route.query.step === "summary"),
);
const item = computed(() => {
  const run = session.value;
  if (!run || summary.value) return;
  const target = Number(route.query.step);
  return (
    run.items.find((i) => i.position === target) ??
    run.items.find((i) => i.outcome === "REVEALED") ??
    run.items.find((i) => i.outcome === "PENDING" && i.written?.text) ??
    run.items.find((i) => i.outcome === "PENDING") ??
    run.items[0]
  );
});
const nextPending = computed(() =>
  session.value?.items.find((i) => i.outcome === "PENDING" || i.outcome === "REVEALED"),
);
const awaiting = computed(() => session.value?.items.filter((i) => i.outcome === "REVEALED").length ?? 0);
function favoriteSaved(questionId: string, favorite: boolean) {
  const target = session.value?.items.find(q => q.questionId === questionId);
  if (target) target.favorite = favorite;
}
function ratedCount(rating: Rating) {
  return session.value?.items.filter((i) => i.written?.rating === rating).length ?? 0;
}
async function saveBeforeLeaving() {
  return !busy.value && ((await editor.value?.flush()) ?? true);
}
onBeforeRouteLeave((to) => (to.path === "/login" ? true : saveBeforeLeaving()));
onBeforeRouteUpdate(async (to, from) => {
  if (to.path !== from.path) return saveBeforeLeaving();
  if (to.query.step !== from.query.step && Number(to.query.step) !== item.value?.position)
    return (await editor.value?.flush()) ?? true;
});
const reviewNotice = ref(""), kept = ref("");
const reviewCount = computed(() => session.value?.items.filter(i => i.mistakeCount > 0 && !i.deleted).length ?? 0);
async function dismissMistake(current: PracticeItem) {
  if (busy.value || !current.canResolveMistake) return;
  busy.value = true;
  error.value = "";
  try {
    await request(`/api/courses/${course}/mistakes/${current.questionId}/dismissal`, "PUT", {expectedCount:current.mistakeCount});
    current.mistakeCount = 0;
    current.canResolveMistake = false;
    reviewNotice.value = "已移出待巩固，历次作答仍可查看。";
  } catch(e) {
    if (e instanceof ApiError && e.status === 409) await load();
    error.value = message(e);
  } finally {busy.value = false;}
}
const finishDialog = ref<HTMLDialogElement>();
let alive = true;
async function load() {
  loading.value = true;
  error.value = "";
  try {
    session.value = await request<Practice>(endpoint);
  } catch (cause) {
    error.value = message(cause);
  } finally {
    loading.value = false;
  }
}
function step(value: number | "summary") {
  return router.replace({ query: { ...bankFilters.value, step: String(value) } });
}
async function submit(skip: boolean) {
  const current = item.value;
  if (!current || busy.value || (!skip && !choice.value)) return;
  busy.value = true;
  error.value = "";
  try {
    const result = await request<Practice>(
      endpoint + "/items/" + current.position,
      "PUT",
      skip ? { skip: true } : { optionId: choice.value },
    );
    if (!alive) return;
    await step(current.position);
    session.value = result;
  } catch (cause) {
    if (alive && cause instanceof ApiError && cause.status === 409) {
      await step(current.position);
      await load();
    }
    if (alive) error.value = message(cause);
  } finally {
    busy.value = false;
  }
}
async function writtenAction(action: "skip" | "submit" | "rating", rating?: Rating) {
  const current = item.value;
  if (!current || busy.value) return;
  busy.value = true;
  error.value = "";
  try {
    const field = editor.value;
    if (field && !(await field.flush())) return;
    const body = action === "rating" ? { rating } : field?.answer();
    const result = await request<Practice>(
      endpoint + "/items/" + current.position + "/" + action,
      "PUT",
      body,
    );
    await step(current.position);
    session.value = result;
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 409 && editor.value) {
      editor.value.showConflict(cause);
    } else {
      if (cause instanceof ApiError && cause.status === 409) await load();
      error.value = message(cause);
    }
  } finally {
    busy.value = false;
  }
}
async function finish() {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  try {
    if (editor.value && !(await editor.value.flush())) {
      finishDialog.value?.close();
      return;
    }
    const result = await request<Practice>(endpoint + "/finish", "PUT");
    if (!alive) return;
    finishDialog.value?.close();
    session.value = result;
    await step("summary");
  } catch (cause) {
    finishDialog.value?.close();
    error.value = message(cause);
  } finally {
    busy.value = false;
  }
}
function optionText(i: PracticeItem, key?: string) {
  return i.options.find((o) => o.id === key)?.text ?? "";
}
watch(
  () => item.value?.position,
  () => {
    reviewNotice.value = "";
    kept.value = "";
    choice.value = "";
    error.value = "";
  },
);
onMounted(load);
onBeforeUnmount(() => {
  alive = false;
});
</script>
<template>
  <section class="page-content practice-view">
    <RouterLink
      class="button secondary"
      :to="{ path: '/courses/' + course, query: bankFilters.resumeFrom==='progress' ? {tab:'progress'} : { tab: 'questions', ...bankFilters } }"
      >{{bankFilters.resumeFrom === "progress" ? "返回复习进展" : bankFilters.book === "mistakes" ? "返回错题本" : bankFilters.book === "favorites" ? "返回我的收藏" : "返回课程题库"}}</RouterLink
    >
    <header>
      <h1>{{ summary ? "练习结果" : short ? "简答练习" : "单选练习" }}</h1>
      <button
        v-if="session && !session.finished"
        class="text-button"
        :disabled="busy"
        @click="finishDialog?.showModal()"
      >
        提前结束
      </button>
    </header>
    <p v-if="loading" class="state-panel" role="status">正在读取练习…</p>
    <p v-if="error" class="error" role="alert">
      {{ error }} <button v-if="!session" class="text-button" @click="load">重试</button>
    </p>
    <template v-if="session && !loading">
      <section v-if="summary" class="practice-card">
        <template v-if="short">
          <dl class="score">
            <div v-for="(label, rating) in ratingLabels" :key="rating">
              <dt>{{ label }}</dt>
              <dd>{{ ratedCount(rating) }}</dd>
            </div>
          </dl>
          <p class="muted">
            跳过 {{ session.score.skipped }} 题 · 未提交 {{ session.score.pending }} 题 · 待自评
            {{ awaiting }} 题
          </p>
        </template>
        <template v-else>
          <dl class="score">
            <div>
              <dt>正确率</dt>
              <dd>{{ session.score.percent === null ? "暂无" : session.score.percent + "%" }}</dd>
            </div>
            <div>
              <dt>已判分</dt>
              <dd>{{ session.score.graded }}</dd>
            </div>
            <div>
              <dt>答对</dt>
              <dd>{{ session.score.correct }}</dd>
            </div>
          </dl>
          <p class="muted">
            跳过 {{ session.score.skipped }} 题 · 未作答 {{ session.score.pending }} 题 · 无标准答案已作答
            {{ session.score.ungraded }} 题
          </p>
        </template>
        <p v-if="reviewCount">本场还有 {{ reviewCount }} 道题在待巩固列表中。</p>
        <RouterLink v-if="!bankFilters.book" class="text-button" :to="{path:'/courses/'+course,query:{tab:'questions',book:'mistakes'}}">查看错题本</RouterLink>
        <ol class="review">
          <li v-for="i in session.items" :key="i.position">
            <button class="text-button" @click="step(i.position)">{{ i.stem }}</button
            ><small>{{
              i.written?.rating ? ratingLabels[i.written.rating] : outcomeLabels[i.outcome]
            }}</small>
          </li>
        </ol>
      </section>
      <article v-else-if="item" class="practice-card">
        <div class="practice-position"><span>第 <strong>{{ item.position }}</strong> / {{ session.items.length }} 题</span>
        <QuestionFavorite :key="item.questionId" :course-id="course" :question-id="item.questionId" :favorite="item.favorite" :deleted="item.deleted" :disabled="busy" @pending="busy = $event" @saved="favoriteSaved" />
        </div>
        <progress class="question-position-track" :max="session.items.length" :value="item.position" aria-label="当前题序" />
        <h2 id="practice-stem">{{ item.stem }}</h2>
        <ShortAnswerEditor
          v-if="item.written && item.outcome === 'PENDING' && !session.finished"
          :key="item.position"
          ref="editor"
          :written="item.written"
          :endpoint="endpoint + '/items/' + item.position"
          :disabled="busy"
          @submit="writtenAction($event ? 'skip' : 'submit')"
          @reload="load"
        />
        <div v-else-if="item.written" class="written-review">
          <strong>我的回答</strong>
          <p>{{ item.written.text || "未填写" }}</p>
          <template v-if="item.feedback">
            <strong>参考答案</strong>
            <p>{{ item.feedback.reference || "原题未提供参考答案" }}</p>
            <template v-if="item.feedback.explanation"
              ><strong>解析</strong>
              <p>{{ item.feedback.explanation }}</p></template
            >
          </template>
          <fieldset v-if="item.outcome === 'REVEALED' && !session.finished" class="ratings">
            <legend>你掌握到什么程度？</legend>
            <button
              v-for="(label, rating) in ratingLabels"
              :key="rating"
              class="button secondary"
              :disabled="busy"
              @click="writtenAction('rating', rating)"
            >
              {{ label }}
            </button>
          </fieldset>
          <p v-else class="muted">
            {{
              item.written.rating
                ? "我的自评 · " + ratingLabels[item.written.rating]
                : outcomeLabels[item.outcome]
            }}
          </p>
        </div>
        <fieldset
          v-else
          aria-labelledby="practice-stem"
          :disabled="busy || session.finished || item.outcome !== 'PENDING'"
        >
          <label
            v-for="(o, index) in item.options"
            :key="o.id"
            :class="{ chosen: (item.feedback?.selectedId || choice) === o.id }"
          >
            <input
              type="radio"
              name="practice-choice"
              :checked="(item.feedback?.selectedId || choice) === o.id"
              @change="choice = o.id"
            />
            <span>{{ String.fromCharCode(65 + index) }}. {{ o.text }}</span>
          </label>
        </fieldset>
        <div v-if="!short && item.outcome === 'PENDING' && !session.finished" class="action-row">
          <button class="button primary" :disabled="busy || !choice" @click="submit(false)">提交答案</button>
          <button class="text-button" :disabled="busy" @click="submit(true)">跳过本题</button>
        </div>
        <template v-else-if="item.outcome !== 'PENDING' || session.finished">
          <div v-if="!short" class="feedback" role="status">
            <strong>{{ outcomeLabels[item.outcome] }}</strong>
            <template v-if="item.feedback">
              <p>你的选择：{{ optionText(item, item.feedback.selectedId) }}</p>
              <p v-if="item.feedback.correctId">正确答案：{{ optionText(item, item.feedback.correctId) }}</p>
              <p v-else>原题没有标准答案，你的选择已记录。</p>
              <p v-if="item.feedback.explanation">解析：{{ item.feedback.explanation }}</p>
            </template>
          </div>
          <div v-if="item.canResolveMistake && kept !== item.questionId" class="action-row">
            <button class="button secondary" :disabled="busy" @click="dismissMistake(item)">移出待巩固</button>
            <button class="text-button" :disabled="busy" @click="kept = item.questionId; reviewNotice = '已保留在错题本。'">保留再练</button>
          </div>
          <p v-if="reviewNotice" role="status" class="notice">{{reviewNotice}}</p>
          <p v-else-if="item.mistakeCount && (item.outcome === 'INCORRECT' || ['UNFAMILIAR','PARTIAL'].includes(item.written?.rating ?? ''))" class="muted">已收录在错题本，可稍后重练。</p>
          <ul v-if="item.feedback?.pages.length" class="sources">
            <li v-for="s in item.feedback.pages" :key="s.materialId + ':' + s.pageNo">
              <RouterLink
                v-if="s.available"
                :to="{
                  path: '/materials/' + s.materialId + '/read',
                  query: {
                    ...bankFilters,
                    from: 'practice',
                    practice: id,
                    practiceKind: short ? 'SHORT' : undefined,
                    step: String(item.position),
                    page: String(s.pageNo),
                  },
                }"
              >
                {{ s.materialName }} · 第 {{ s.pageNo }} 页</RouterLink
              ><span v-else>{{ s.materialName }} · 第 {{ s.pageNo }} 页（原页暂不可用）</span>
            </li>
          </ul>
          <button v-if="session.finished" class="button primary" @click="step('summary')">
            查看练习结果
          </button>
          <button
            v-else-if="nextPending && nextPending.position !== item.position"
            class="button primary"
            @click="step(nextPending.position)"
          >
            下一题
          </button>
        </template>
      </article>
    </template>
    <dialog
      ref="finishDialog"
      class="dialog"
      aria-labelledby="end-heading"
      @cancel="busy && $event.preventDefault()"
    >
      <h2 id="end-heading">提前结束练习？</h2>
      <p v-if="short">
        还有 {{ session?.score.pending }} 道未提交、{{ awaiting }} 道待自评。结束后可查看已保存的回答。
      </p>
      <p v-else>剩余 {{ session?.score.pending }} 道未作答题将保留为空，不计入正确率。</p>
      <div class="dialog-actions">
        <button class="button secondary" :disabled="busy" autofocus @click="finishDialog?.close()">
          继续作答
        </button>
        <button class="button primary" :disabled="busy" @click="finish">结束练习</button>
      </div>
    </dialog>
  </section>
</template>
<style scoped>
.practice-view {
  max-width: 54rem;
  margin-inline: auto;
}
header,
.action-row,
.score {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
}
header {
  justify-content: space-between;
  margin: 20px 0 12px;
}
header h1,
h2 {
  margin: 0;
}
.practice-card {
  background: white;
  padding: clamp(16px, 3vw, 32px);
  border: 1px solid var(--line);
  border-radius: 12px;
  overflow-wrap: anywhere;
}
.practice-card h2 {
  font-size: 1.25rem;
  white-space: pre-line;
}
fieldset {
  display: grid;
  min-width: 0;
  margin: 16px 0;
  padding: 0;
  border: 0;
  gap: 8px;
}
fieldset label {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin: 0;
  padding: 10px 14px;
  border: 1px solid var(--line);
  border-radius: 8px;
  white-space: pre-line;
}
fieldset input {
  width: auto;
  flex: none;
}
fieldset label.chosen {
  border-color: var(--accent);
}
.feedback {
  margin: 12px 0;
  padding: 14px;
  background: #f2f6fa;
  border-radius: 8px;
  white-space: pre-line;
}
.feedback p {
  margin: 6px 0 0;
}
.score {
  align-items: flex-start;
  gap: clamp(20px, 6vw, 70px);
  margin: 0;
}
.score dt,
.review small {
  color: var(--muted);
}
.score dd {
  margin: 0;
  font-size: 1.7rem;
  font-weight: 650;
}
.review,
.sources {
  padding-inline-start: 22px;
}
.review li {
  padding: 6px 0;
}
.review button {
  text-align: start;
  overflow-wrap: anywhere;
}
.review small {
  margin-inline-start: 8px;
}
.written-review {
  margin: 1rem 0;
}
.written-review p {
  white-space: pre-wrap;
  margin: 0.35rem 0 1rem;
}
.ratings {
  display: flex;
  flex-wrap: wrap;
}
.ratings legend {
  margin-bottom: 0.5rem;
}
.practice-position { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: .5rem; color: var(--muted); border-bottom: 1px solid var(--line); padding-bottom: .75rem; margin-bottom: 1rem; }
.practice-position strong { font-size: 1.25rem; color: #24565a; }
.practice-card fieldset label.chosen { background: #eaf3ef; border-color: #33746f; }
.practice-card fieldset label:focus-within { outline: 2px solid #33746f; outline-offset: 1px; }
.practice-card .score { padding: 18px; background: var(--accent-soft); border-radius: 8px; }
.practice-card { border-top: 4px solid var(--accent); box-shadow: var(--page-shadow); }
.practice-position { margin-bottom: 0; border: 0; }
.question-position-track { appearance: none; display: block; width: 100%; height: 4px; margin: 0 0 1.25rem; border: 0; border-radius: 3px; overflow: hidden; background: var(--line); }
.question-position-track::-webkit-progress-bar { background: var(--line); }
.question-position-track::-webkit-progress-value { background: var(--accent); }
.question-position-track::-moz-progress-bar { background: var(--accent); }
.practice-card fieldset label:not(.chosen):has(input:enabled):hover { border-color: var(--accent); cursor: pointer; }
</style>
