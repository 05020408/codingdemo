<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import { message, request } from "../api";
import AppIcon from "./AppIcon.vue";

import StudyResume from "./StudyResume.vue";

interface Progress {
  focus: { total: number; mastered: number; inProgress: number; notStarted: number };
  practice: { graded: number; correct: number; toReview: number };
}
const props = defineProps<{ courseId: string }>();
const data = ref<Progress>(), loading = ref(true), error = ref("");
const revision = ref(0);
let active = true;
async function load() {
  loading.value = true;
  error.value = "";
  try {
    const result = await request<Progress>("/api/courses/" + encodeURIComponent(props.courseId) + "/progress");
    if (active) data.value = result;
  } catch (cause) {
    if (active) error.value = message(cause);
  } finally {
    if (active) loading.value = false;
  }
}
onMounted(load);
onBeforeUnmount(() => { active = false; });
</script>

<template>
  <section class="course-progress" aria-labelledby="progress-title">
    <header>
      <h2 id="progress-title">复习进展</h2>
      <button class="button secondary" :disabled="loading" @click="revision++; load()"><AppIcon name="refresh" :size="16" />刷新</button>
    </header>
    <StudyResume :course-id="courseId" draft-only :revision="revision" />
    <p v-if="loading" class="state-panel" role="status">正在读取复习记录…</p>
    <p v-else-if="error" class="state-panel error" role="alert">{{ error }}</p>
    <div v-else-if="data" class="sheets">
      <section class="sheet" aria-labelledby="focus-progress-title">
        <h3 id="focus-progress-title">重点掌握</h3>
        <template v-if="data.focus.total">
          <p class="metric">已掌握 <strong>{{ data.focus.mastered }} / {{ data.focus.total }}</strong> 项</p>
          <progress aria-label="已掌握重点" :value="data.focus.mastered" :max="data.focus.total" />
          <p>复习中 {{ data.focus.inProgress }} 项 · 未开始 {{ data.focus.notStarted }} 项</p>
        </template>
        <p v-else>还没有复习重点</p>
        <RouterLink :to="{query: {tab: 'focus'}}">查看重点 →</RouterLink>
      </section>
      <section class="sheet" aria-labelledby="practice-progress-title">
        <h3 id="practice-progress-title">练习情况</h3>
        <p v-if="data.practice.graded" class="metric">单选答对 <strong>{{ data.practice.correct }} / {{ data.practice.graded }}</strong> 次</p>
        <p v-else>暂无已判分的单选记录</p>
        <progress v-if="data.practice.graded" aria-label="单选答对占比" :max="data.practice.graded" :value="data.practice.correct" />
        <p>{{ data.practice.toReview ? '待巩固 ' + data.practice.toReview + ' 道错题' : '暂无待巩固错题' }}</p>
        <RouterLink v-if="data.practice.toReview" :to="{query: {tab: 'questions', book: 'mistakes'}}">复习错题 →</RouterLink>
        <RouterLink v-else :to="{query: {tab: 'questions'}}">进入习题 →</RouterLink>
      </section>
    </div>
  </section>
</template>

<style scoped>
.course-progress header { display: flex; justify-content: space-between; align-items: center; gap: .75rem; }
.course-progress h2, .course-progress h3 { margin: 0; }
.sheets { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 1rem; margin-top: 1rem; }
.sheet { display: flex; flex-direction: column; align-items: flex-start; padding: clamp(1rem, 2vw, 2rem); border: 1px solid var(--line); border-radius: .7rem; background: white; }
.sheet h3 { font-family: SimSun, serif; font-size: 1.25rem; }
.sheet a, .sheet p { font-size: .875rem; }
.sheet p { color: var(--muted); margin: .55rem 0 0; }
.sheet .metric { color: inherit; margin-top: 1rem; }
.metric strong { font-size: 1.35rem; font-variant-numeric: tabular-nums; }
.sheet a { margin-top: auto; padding-top: 1rem; }
progress { appearance: none; display: block; margin-top: .55rem; width: 100%; height: .4rem; border: 0; border-radius: 1rem; overflow: hidden; background: var(--line); }
progress::-webkit-progress-bar { background: var(--line); }
progress::-webkit-progress-value { background: var(--teal); }
progress::-moz-progress-bar { background: var(--teal); }
@media (max-width: 760px) { .sheets { grid-template-columns: 1fr; } }
</style>
