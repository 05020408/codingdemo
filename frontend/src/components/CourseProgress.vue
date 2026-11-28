<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { message, request } from "../api";
import AppIcon from "./AppIcon.vue";

interface Progress {
  focus: { total: number; confirmed: number; candidateOnly: number; mastered: number };
  practice: { graded: number; correct: number; ungraded: number; shortSubmitted: number; shortRated: number; toReview: number; shortToReview: number };
}
const props = defineProps<{ courseId: string }>();
const data = ref<Progress>(), loading = ref(true), error = ref("");
const accuracy = computed(() => {
  const p = data.value?.practice;
  return p?.graded ? Math.round(100 * p.correct / p.graded) + "%" : "暂无正确率";
});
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
      <button class="button secondary" :disabled="loading" @click="load"><AppIcon name="refresh" :size="16" />刷新</button>
    </header>
    <p v-if="loading" class="state-panel" role="status">正在读取复习记录…</p>
    <p v-else-if="error" class="state-panel error" role="alert">{{ error }}</p>
    <div v-else-if="data" class="sheets">
      <section class="sheet" aria-labelledby="focus-progress-title">
        <header><h3 id="focus-progress-title">重点进展</h3><RouterLink :to="{query: {tab: 'focus'}}">查看重点 →</RouterLink></header>
        <template v-if="data.focus.total">
          <div class="measure"><span>已确认原页</span><strong>{{ data.focus.confirmed }} / {{ data.focus.total }} 项</strong></div>
          <progress aria-label="已确认原页" :value="data.focus.confirmed" :max="data.focus.total" />
          <p>仅有候选页 {{ data.focus.candidateOnly }} 项 · 暂无有效位置 {{ data.focus.total - data.focus.confirmed - data.focus.candidateOnly }} 项</p>
          <div class="measure"><span>手动标记已掌握</span><strong>{{ data.focus.mastered }} / {{ data.focus.total }} 项</strong></div>
          <progress aria-label="手动标记已掌握" :value="data.focus.mastered" :max="data.focus.total" />
        </template>
        <p v-else>还没有复习重点。添加后可查看定位和掌握情况。</p>
      </section>
      <section class="sheet practice" aria-labelledby="practice-progress-title">
        <header><h3 id="practice-progress-title">练习进展</h3><RouterLink v-if="data.practice.toReview" :to="{query: {tab: 'questions', book: 'mistakes'}}">去复习这 {{ data.practice.toReview }} 道错题 →</RouterLink>
          <RouterLink v-else :to="{query: {tab: 'questions'}}">进入习题 →</RouterLink></header>
        <div class="measure"><span>单选正确率</span><strong>{{ accuracy }}</strong></div>
        <progress v-if="data.practice.graded" aria-label="单选正确率" :value="data.practice.correct" :max="data.practice.graded" />
        <p>答对 {{ data.practice.correct }} 次 / 已判分 {{ data.practice.graded }} 次<span v-if="data.practice.ungraded"> · 无标准答案 {{ data.practice.ungraded }} 次</span></p>
        <div class="measure"><span>简答自评</span><strong>{{ data.practice.shortRated }} / {{ data.practice.shortSubmitted }} 次</strong></div>
        <p>已自评 / 已提交简答<span v-if="data.practice.shortToReview"> · 仍需巩固 {{ data.practice.shortToReview }} 道简答题</span></p>
      </section>
    </div>
  </section>
</template>

<style scoped>
.course-progress header, .measure { display: flex; justify-content: space-between; align-items: center; gap: .75rem; }
.course-progress h2, .course-progress h3 { margin: 0; }
.sheets { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 1rem; margin-top: 1rem; }
.sheet { padding: clamp(1rem, 2vw, 2rem); border: 1px solid var(--line); border-radius: .7rem; background: white; }
.sheet header { padding-bottom: 1rem; border-bottom: 1px solid var(--line); }
.sheet h3 { font-family: SimSun, serif; font-size: 1.25rem; }
.sheet a, .sheet p { font-size: .875rem; }
.sheet p { color: var(--muted); margin: .55rem 0 0; }
.measure { margin-top: 1.2rem; }
.measure strong { font-variant-numeric: tabular-nums; }
progress { appearance: none; display: block; margin-top: .55rem; width: 100%; height: .4rem; border: 0; border-radius: 1rem; overflow: hidden; background: var(--line); }
progress::-webkit-progress-bar { background: var(--line); }
progress::-webkit-progress-value { background: var(--bar, var(--teal)); }
progress::-moz-progress-bar { background: var(--bar, var(--teal)); }
.practice { --bar: var(--accent); }
@media (max-width: 760px) { .sheets { grid-template-columns: 1fr; } }
</style>
