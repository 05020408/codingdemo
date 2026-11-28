<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { ApiError, message, request } from "../api";
import type { PracticeItem } from "../practices";

const props = defineProps<{
  written: NonNullable<PracticeItem["written"]>;
  endpoint: string;
  disabled: boolean;
}>();
const emit = defineEmits<{ submit: [skip: boolean]; reload: [] }>();
const text = ref(props.written.text);
const saved = ref(text.value);
const revision = ref(props.written.draftVersion);
const dirty = computed(() => text.value !== saved.value);
const saving = ref(false),
  error = ref(""),
  conflict = ref(false);
let timer: ReturnType<typeof setTimeout> | undefined;
let flight: Promise<boolean> | undefined;

function showConflict(cause: unknown) {
  conflict.value = true;
  error.value = message(cause);
}
async function persist(): Promise<boolean> {
  saving.value = true;
  error.value = "";
  try {
    while (dirty.value) {
      const body = { text: text.value, expectedVersion: revision.value };
      const receipt = await request<{ draftVersion: number }>(props.endpoint + "/draft", "PUT", body);
      revision.value = receipt.draftVersion;
      saved.value = body.text;
    }
    return true;
  } catch (cause) {
    conflict.value = cause instanceof ApiError && cause.status === 409;
    error.value = message(cause);
    return false;
  } finally {
    saving.value = false;
  }
}
async function flush() {
  clearTimeout(timer);
  if (conflict.value) return false;
  if (flight) return flight;
  if (!dirty.value) return true;
  flight = persist().finally(() => {
    flight = undefined;
  });
  return flight;
}
function changed() {
  clearTimeout(timer);
  if (!conflict.value) timer = setTimeout(flush, 550);
}
function beforeUnload(event: BeforeUnloadEvent) {
  if (dirty.value || conflict.value) {
    event.preventDefault();
    event.returnValue = "";
  }
}
onMounted(() => window.addEventListener("beforeunload", beforeUnload));
onBeforeUnmount(() => {
  clearTimeout(timer);
  window.removeEventListener("beforeunload", beforeUnload);
});
defineExpose({ flush, showConflict, answer: () => ({ text: text.value, expectedVersion: revision.value }) });
</script>
<template>
  <div class="editor">
    <label for="written-answer">我的回答</label>
    <textarea
      id="written-answer"
      v-model="text"
      rows="6"
      maxlength="16000"
      :disabled="disabled"
      @input="changed"
    />
    <small role="status" class="muted">{{
      saving ? "保存中…" : dirty ? "尚未保存" : revision ? "草稿已保存" : ""
    }}</small>
    <p v-if="error" role="alert" class="error">
      {{ error }}
      <button v-if="conflict" class="text-button" @click="emit('reload')">放弃本地修改，读取最新记录</button>
      <button v-else class="text-button" @click="flush">重试保存</button>
    </p>
    <div class="actions">
      <button
        class="button primary"
        :disabled="disabled || conflict || !text.trim()"
        @click="emit('submit', false)"
      >
        {{ written.hasReference ? "提交回答并查看参考答案" : "提交回答并自评" }}
      </button>
      <button class="text-button" :disabled="disabled || conflict" @click="emit('submit', true)">
        跳过本题
      </button>
    </div>
  </div>
</template>
<style scoped>
.editor {
  margin-block: 1rem;
}
label,
small {
  display: block;
}
textarea {
  width: 100%;
  min-height: 8rem;
  resize: vertical;
  line-height: 1.6;
}
small {
  min-height: 1.5em;
}
.actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}
</style>
