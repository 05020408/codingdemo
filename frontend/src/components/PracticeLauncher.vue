<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { message, request } from "../api";
import { practiceEndpoint, type PracticeHistory } from "../practices";
const props = defineProps<{
  courseId: string;
  origin: string;
  material: string;
  focus: string;
  singleCount: number;
}>();
const router = useRouter(),
  route = useRoute();
const size = ref(10),
  busy = ref(false),
  error = ref("");
const limit = computed(() => Math.min(100, props.singleCount));
let retryId = "",
  retryBody = "",
  alive = true;
watch(
  [() => props.origin, () => props.material, () => props.focus, limit],
  () => {
    size.value = Math.min(10, limit.value) || 1;
    error.value = "";
  },
  { immediate: true },
);
function location(id: string) {
  const { qOrigin, qFocus, qMaterial, qPage } = route.query;
  return {
    path: "/courses/" + props.courseId + "/practices/" + id,
    query: { qOrigin, qFocus, qMaterial, qPage },
  };
}
async function start() {
  if (busy.value) return;
  const body = {
    origin: props.origin || null,
    material: props.material,
    focus: props.focus,
    count: size.value,
  };
  const key = JSON.stringify(body);
  if (key !== retryBody || !retryId) {
    retryId = crypto.randomUUID();
    retryBody = key;
  }
  const target = location(retryId);
  busy.value = true;
  error.value = "";
  try {
    await request(practiceEndpoint(props.courseId, retryId), "PUT", body);
    if (alive) await router.push(target);
  } catch (cause) {
    if (alive) error.value = message(cause);
  } finally {
    busy.value = false;
  }
}
const history = ref<PracticeHistory[]>([]),
  historyBusy = ref(false),
  historyError = ref(""),
  historyPage = ref(0),
  more = ref(false);
async function loadHistory(page: number) {
  if (historyBusy.value) return;
  historyBusy.value = true;
  historyError.value = "";
  try {
    const rows = await request<PracticeHistory[]>(practiceEndpoint(props.courseId) + "?page=" + page);
    history.value = page === 1 ? rows : [...history.value, ...rows];
    historyPage.value = page;
    more.value = rows.length === 10;
  } catch (cause) {
    historyError.value = message(cause);
  } finally {
    historyBusy.value = false;
  }
}
function toggle(event: Event) {
  if ((event.target as HTMLDetailsElement).open && !historyPage.value) void loadHistory(1);
}
onBeforeUnmount(() => {
  alive = false;
});
</script>
<template>
  <div class="practice-launcher">
    <form @submit.prevent="start">
      <label for="single-count">练习题数</label>
      <input
        id="single-count"
        v-model.number="size"
        type="number"
        min="1"
        :max="limit || 1"
        required
        :disabled="!limit || busy"
      />
      <button class="button primary" :disabled="!limit || busy">
        {{ busy ? "准备中…" : "开始单选练习" }}
      </button>
      <small class="muted"
        >当前范围有 {{ singleCount }} 道单选题<span v-if="singleCount > limit"
          >，每次最多 {{ limit }} 道</span
        ></small
      >
    </form>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <details @toggle="toggle">
      <summary>练习记录</summary>
      <p role="status" v-if="historyBusy">正在加载…</p>
      <p v-if="historyError" class="error" role="alert">
        {{ historyError }} <button class="text-button" @click="loadHistory(historyPage + 1)">重试</button>
      </p>
      <p v-else-if="!historyBusy && !history.length" class="muted">还没有单选练习记录。</p>
      <ul v-if="history.length">
        <li v-for="h in history" :key="h.id">
          <span
            >{{ new Date(h.createdAt).toLocaleString("zh-CN") }} · 已处理 {{ h.completed }} /
            {{ h.total }} 题</span
          >
          <RouterLink :to="location(h.id)">{{ h.finished ? "查看结果" : "继续练习" }}</RouterLink>
        </li>
      </ul>
      <button
        v-if="more && !historyError"
        class="text-button"
        :disabled="historyBusy"
        @click="loadHistory(historyPage + 1)"
      >
        更多记录
      </button>
    </details>
  </div>
</template>
<style scoped>
.practice-launcher {
  margin: 12px 0 20px;
}
form,
li {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
}
form label {
  margin: 0;
}
form input {
  width: 5rem;
}
details {
  margin-top: 12px;
}
summary {
  cursor: pointer;
  font-weight: 600;
}
ul {
  list-style: none;
  padding: 0;
}
li {
  padding: 7px 0;
  border-bottom: 1px solid var(--line);
}
</style>
