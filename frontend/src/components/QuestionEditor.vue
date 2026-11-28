<script setup lang="ts">
import { onMounted, ref } from "vue";
import { onBeforeRouteLeave, onBeforeRouteUpdate } from "vue-router";
import { ApiError, message, request } from "../api";
import { questionEndpoint, type QuestionBody, type QuestionDetail } from "../questions";

const props = defineProps<{ courseId: string; question: QuestionDetail }>();
const emit = defineEmits<{
  close: [];
  saved: [detail: QuestionDetail];
  refreshed: [detail: QuestionDetail];
}>();
const dialog = ref<HTMLDialogElement>();
const current = ref(props.question);
function copy(body: QuestionBody): QuestionBody {
  return { ...body, options: body.options.map((option) => ({ ...option })) };
}
const draft = ref(copy(current.value.body));
const busy = ref(false),
  error = ref(""),
  conflict = ref(false);
function canDiscard() {
  return (
    !busy.value &&
    (JSON.stringify(draft.value) === JSON.stringify(current.value.body) ||
      window.confirm("放弃这次题目修改？"))
  );
}
function close() {
  if (canDiscard()) emit("close");
}
function addOption() {
  draft.value.options.push({ id: crypto.randomUUID(), text: "" });
}
function removeOption(id: string) {
  draft.value.options = draft.value.options.filter((o) => o.id !== id);
  if (draft.value.answer === id) draft.value.answer = "";
}
async function refresh() {
  if (!canDiscard()) return;
  busy.value = true;
  try {
    current.value = await request<QuestionDetail>(questionEndpoint(props.courseId, current.value.item.id));
    draft.value = copy(current.value.body);
    emit("refreshed", current.value);
    conflict.value = false;
    error.value = "";
  } catch (cause) {
    error.value = message(cause);
  } finally {
    busy.value = false;
  }
}
async function save() {
  if (busy.value || conflict.value) return;
  busy.value = true;
  error.value = "";
  try {
    const detail = await request<QuestionDetail>(
      questionEndpoint(props.courseId, current.value.item.id),
      "PUT",
      { body: draft.value, expectedVersion: current.value.item.version },
    );
    emit("saved", detail);
  } catch (cause) {
    conflict.value = cause instanceof ApiError && cause.code === "VERSION_CONFLICT";
    error.value = conflict.value ? "另一窗口已修改这道题，你的输入仍保留。" : message(cause);
  } finally {
    busy.value = false;
  }
}
onMounted(() => dialog.value?.showModal());
onBeforeRouteLeave(canDiscard);
onBeforeRouteUpdate(canDiscard);
</script>
<template>
  <dialog
    ref="dialog"
    class="dialog question-editor"
    aria-labelledby="edit-question-heading"
    @cancel.prevent="close"
  >
    <form @submit.prevent="save">
      <h2 id="edit-question-heading">编辑题目</h2>
      <fieldset :disabled="busy">
        <label for="question-stem">题干</label>
        <textarea id="question-stem" v-model="draft.stem" required maxlength="8000" rows="3"></textarea>
        <template v-if="current.item.kind === 'SINGLE'">
          <div v-for="(option, index) in draft.options" :key="option.id" class="option-edit">
            <label :for="'choice-' + option.id">选项 {{ index + 1 }}</label>
            <input :id="'choice-' + option.id" v-model="option.text" required maxlength="2000" />
            <button
              type="button"
              class="text-button"
              :aria-label="'移除选项 ' + (index + 1)"
              :disabled="draft.options.length <= 2"
              @click="removeOption(option.id)"
            >
              移除
            </button>
          </div>
          <button type="button" class="text-button" :disabled="draft.options.length >= 10" @click="addOption">
            添加选项
          </button>
          <label for="question-answer">正确选项</label>
          <select id="question-answer" v-model="draft.answer" :required="current.item.origin !== 'UPLOAD'">
            <option value="">
              {{ current.item.origin === "UPLOAD" ? "原题未提供答案" : "选择正确选项" }}
            </option>
            <option v-for="(option, index) in draft.options" :key="option.id" :value="option.id">
              选项 {{ index + 1 }} · {{ option.text }}
            </option>
          </select>
        </template>
        <template v-else>
          <label for="short-answer">参考答案</label>
          <textarea
            id="short-answer"
            v-model="draft.answer"
            maxlength="8000"
            :required="current.item.origin !== 'UPLOAD'"
            rows="3"
          ></textarea>
        </template>
        <label for="question-explanation">解析</label>
        <textarea id="question-explanation" v-model="draft.explanation" maxlength="8000" rows="2"></textarea>
      </fieldset>
      <p v-if="error" class="error" role="alert">
        {{ error }}
        <button v-if="conflict" class="text-button" type="button" :disabled="busy" @click="refresh">
          载入最新版
        </button>
      </p>
      <div class="dialog-actions">
        <button class="button secondary" type="button" :disabled="busy" @click="close">取消</button>
        <button class="button primary" :disabled="busy || conflict">保存修改</button>
      </div>
    </form>
  </dialog>
</template>
<style scoped>
.question-editor {
  width: min(36rem, 94vw);
  max-height: 88dvh;
  overflow: auto;
}
fieldset {
  margin: 0;
  padding: 0;
  border: 0;
  min-width: 0;
}
fieldset > label {
  display: block;
  margin-top: 12px;
}
.option-edit {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  gap: 8px;
  align-items: center;
  margin: 8px 0;
}
.option-edit label {
  margin: 0;
}
</style>
