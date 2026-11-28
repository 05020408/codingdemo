<script setup lang="ts">
import { ref } from "vue";
import { message, request } from "../api";
import { questionEndpoint } from "../questions";

const props = defineProps<{
  courseId: string;
  questionId: string;
  favorite: boolean;
  deleted: boolean;
  disabled?: boolean;
}>();
const emit = defineEmits<{ saved: [id: string, favorite: boolean]; pending: [state: boolean] }>();
const saving = ref(false), error = ref("");
async function save() {
  if (saving.value) return;
  const id = props.questionId;
  saving.value = true;
  emit("pending", true);
  error.value = "";
  try {
    const result = await request<{ favorite: boolean }>(
      questionEndpoint(props.courseId, id) + "/favorite", "PUT", { favorite: !props.favorite },
    );
    emit("saved", id, result.favorite);
  } catch (cause) {
    error.value = message(cause);
  } finally {
    saving.value = false;
    emit("pending", false);
  }
}
</script>
<template>
  <span v-if="!deleted || favorite" class="favorite-control">
    <button class="text-button" type="button" :aria-pressed="favorite" :disabled="saving || disabled" @click="save">
      <span aria-hidden="true">{{ favorite ? "★" : "☆" }}</span> {{ favorite ? "取消收藏" : "收藏此题" }}
    </button>
    <small v-if="error" class="error" role="alert">{{error}}</small>
  </span>
</template>
<style scoped>
.favorite-control { display: inline-flex; flex-wrap: wrap; align-items: center; gap: .4rem; }
</style>
