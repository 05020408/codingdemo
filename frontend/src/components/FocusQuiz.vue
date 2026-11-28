<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref } from "vue";
import { ApiError, request, message } from "../api";

const props = defineProps<{
  courseId: string;
  focusId: string;
  revision: number;
  hasPages: boolean;
  editing: boolean;
  loadingSources: boolean;
}>();
interface Batch {
  jobId: string;
  state: string;
  requested: number;
  added: number;
  message: string;
}
interface Overview {
  aiAvailable: boolean;
  questionCount: number;
  latest: Batch | null;
}
const endpoint = `/api/courses/${props.courseId}/focuses/${props.focusId}/question-generation`;
const overview = ref<Overview>(),
  preset = ref(0),
  submitting = ref(false),
  error = ref("");
const presets = [
  { label: "3 道单选 + 2 道简答", single: 3, shortCount: 2 },
  { label: "3 道单选", single: 3, shortCount: 0 },
  { label: "2 道简答", single: 0, shortCount: 2 },
];
const running = computed(() => ["RUNNING", "QUEUED"].includes(overview.value?.latest?.state ?? ""));
const reason = computed(() =>
  !overview.value
    ? "正在读取出题状态…"
    : !overview.value.aiAvailable
      ? "DeepSeek 尚未启用。"
      : props.editing
        ? "请先保存重点修改。"
        : props.loadingSources
          ? "正在读取关联页…"
          : !props.hasPages
            ? "先定位或手动关联含文字的课件页。"
            : "",
);
let alive = true,
  timer: ReturnType<typeof setTimeout> | undefined,
  sequence = 0;
let retryKey = "",
  retryBody = "";
async function refresh() {
  const current = ++sequence;
  clearTimeout(timer);
  try {
    const data = await request<Overview>(endpoint);
    if (!alive || current !== sequence) return;
    overview.value = data;
    error.value = "";
    if (running.value) timer = setTimeout(refresh, 1500);
  } catch (cause) {
    if (alive && current === sequence) error.value = message(cause);
  }
}
async function generate() {
  if (submitting.value || running.value || reason.value) return;
  const { single, shortCount } = presets[preset.value];
  const body = { contentRevision: props.revision, single, shortCount };
  const signature = JSON.stringify(body);
  if (!retryKey || retryBody !== signature) {
    retryKey = crypto.randomUUID();
    retryBody = signature;
  }
  submitting.value = true;
  error.value = "";
  try {
    const receipt = await request<{ jobId: string }>(endpoint, "POST", body, retryKey);
    if (!alive) return;
    retryKey = "";
    overview.value!.latest = {
      jobId: receipt.jobId,
      state: "QUEUED",
      requested: single + shortCount,
      added: 0,
      message: "",
    };
    await refresh();
  } catch (cause) {
    if (!alive) return;
    if (cause instanceof ApiError && cause.status < 500) retryKey = "";
    if (cause instanceof ApiError && cause.code === "GENERATION_ACTIVE") await refresh();
    else error.value = message(cause);
  } finally {
    submitting.value = false;
  }
}
onMounted(refresh);
onBeforeUnmount(() => {
  alive = false;
  clearTimeout(timer);
});
</script>
<template>
  <section class="focus-quiz" aria-label="重点习题">
    <div class="quiz-heading">
      <strong>重点习题</strong>
      <RouterLink class="text-button" :to="{ query: { tab: 'questions', qFocus: focusId } }">
        {{ overview?.questionCount ? "去练习 · " + overview.questionCount + " 题" : "查看题库" }}
      </RouterLink>
    </div>
    <div class="quiz-controls">
      <select v-model.number="preset" aria-label="出题组合" :disabled="submitting || running">
        <option v-for="(option, i) in presets" :key="i" :value="i">{{ option.label }}</option>
      </select>
      <button
        type="button"
        class="button secondary"
        :disabled="!!reason || submitting || running"
        @click="generate"
      >
        {{ submitting || running ? "正在生成…" : overview?.questionCount ? "补充生成" : "生成习题" }}
      </button>
    </div>
    <p v-if="error" role="alert" class="error">
      {{ error }} <button type="button" class="text-button" @click="refresh">刷新状态</button>
    </p>
    <p v-else-if="running" role="status">DeepSeek 正在根据关联页出题，可以离开后再回来。</p>
    <p v-else-if="overview?.latest" role="status">{{ overview.latest.message || "本次生成已取消。" }}</p>
    <small v-if="reason && !error" class="muted">{{ reason }}</small>
  </section>
</template>
<style scoped>
.focus-quiz {
  border-block-start: 1px solid var(--line);
  padding-block: 12px;
  margin-top: 10px;
}
.quiz-heading,
.quiz-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.quiz-heading {
  justify-content: space-between;
  margin-bottom: 8px;
}
.quiz-controls select {
  width: auto;
  max-width: 100%;
}
.focus-quiz p {
  margin: 8px 0 0;
}
</style>
