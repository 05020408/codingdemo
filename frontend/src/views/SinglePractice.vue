<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ApiError, message, request } from "../api";
import { practiceEndpoint, outcomeLabels, type Practice, type PracticeItem } from "../practices";
const route = useRoute(),
  router = useRouter();
const course = String(route.params.id),
  id = String(route.params.practice),
  endpoint = practiceEndpoint(course, id);
const session = ref<Practice>(),
  busy = ref(false),
  loading = ref(true),
  error = ref(""),
  choice = ref("");
const bankFilters = computed(() => ({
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
    run.items.find((i) => i.outcome === "PENDING") ??
    run.items[0]
  );
});
const nextPending = computed(() => session.value?.items.find((i) => i.outcome === "PENDING"));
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
async function finish() {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  try {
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
function optionText(i: PracticeItem, key: string) {
  return i.options.find((o) => o.id === key)?.text ?? "";
}
watch(
  () => item.value?.position,
  () => {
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
      :to="{ path: '/courses/' + course, query: { tab: 'questions', ...bankFilters } }"
      >返回课程题库</RouterLink
    >
    <header>
      <h1>{{ summary ? "练习结果" : "单选练习" }}</h1>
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
        <ol class="review">
          <li v-for="i in session.items" :key="i.position">
            <button class="text-button" @click="step(i.position)">{{ i.stem }}</button
            ><small>{{ outcomeLabels[i.outcome] }}</small>
          </li>
        </ol>
      </section>
      <article v-else-if="item" class="practice-card">
        <p class="muted">第 {{ item.position }} / {{ session.items.length }} 题</p>
        <h2 id="practice-stem">{{ item.stem }}</h2>
        <fieldset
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
        <div v-if="item.outcome === 'PENDING' && !session.finished" class="action-row">
          <button class="button primary" :disabled="busy || !choice" @click="submit(false)">提交答案</button>
          <button class="text-button" :disabled="busy" @click="submit(true)">跳过本题</button>
        </div>
        <template v-else>
          <div class="feedback" role="status">
            <strong>{{ outcomeLabels[item.outcome] }}</strong>
            <template v-if="item.feedback">
              <p>你的选择：{{ optionText(item, item.feedback.selectedId) }}</p>
              <p v-if="item.feedback.correctId">正确答案：{{ optionText(item, item.feedback.correctId) }}</p>
              <p v-else>原题没有标准答案，你的选择已记录。</p>
              <p v-if="item.feedback.explanation">解析：{{ item.feedback.explanation }}</p>
            </template>
          </div>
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
          <button v-else-if="nextPending" class="button primary" @click="step(nextPending.position)">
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
      <p>剩余 {{ session?.score.pending }} 道未作答题将保留为空，不计入正确率。</p>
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
</style>
