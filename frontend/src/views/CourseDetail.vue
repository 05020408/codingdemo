<script setup lang="ts">
import StudyResume from "../components/StudyResume.vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { message, request } from "../api";
import type { Course } from "../api";
import { courseIcon, courseTheme, formatDate } from "../coursePresentation";
import AppIcon from "../components/AppIcon.vue";
import CourseProgress from "../components/CourseProgress.vue";
import ChapterTree from "../components/ChapterTree.vue";
import CourseActions from "../components/CourseActions.vue";
import MaterialList from "../components/MaterialList.vue";
import FocusPanel from "../components/FocusPanel.vue";
import ChatHistory from "../components/ChatHistory.vue";
import CourseNotes from "../components/CourseNotes.vue";
import MistakeBook from "../components/MistakeBook.vue";
import CourseQuestions from "../components/CourseQuestions.vue";

const resumeRevision = ref(0);
const route = useRoute(), router = useRouter();
const course = ref<Course | null>(null), loading = ref(true), error = ref(""), notice = ref("");
const tab = computed(() => ["materials","focus", "chat", "notes", "questions", "progress"].includes(String(route.query.tab)) ? String(route.query.tab) : "chapters");
let generation = 0, disposed = false;
async function load() {
  const current = ++generation;
  loading.value = true;
  error.value = "";
  course.value = null;
  try {
    const value = await request<Course>(`/api/courses/${encodeURIComponent(String(route.params.id))}`);
    if (!disposed && current === generation) course.value = value;
  } catch (cause) {
    if (!disposed && current === generation) error.value = message(cause);
  } finally {
    if (!disposed && current === generation) loading.value = false;
  }
}
function saved(value: Course) {
  course.value = value;
  notice.value = "课程信息已保存。";
}
watch(() => route.params.id, () => { notice.value = ""; void load(); }, { immediate: true });
onBeforeUnmount(() => { disposed = true; generation++; });
</script>

<template>
  <section class="page-content course-detail-page" :style="course ? courseTheme(course.id) : undefined">
    <RouterLink class="button secondary page-back-button" to="/"><AppIcon name="previous" :size="17" />返回我的课程</RouterLink>
    <div v-if="loading" class="state-panel" role="status">正在加载课程空间…</div>
    <div v-else-if="error" class="state-panel">
      <h2>暂时无法打开这门课程</h2>
      <p role="alert" class="error">{{ error }}</p>
      <button class="button secondary" @click="load"><AppIcon name="refresh" :size="17" />重新加载</button>
    </div>
    <template v-else-if="course">
      <header class="course-overview" :style="courseTheme(course.id)">
        <div class="course-cover-mark" aria-hidden="true"><AppIcon class="course-subject-icon" :name="courseIcon(course.name)" :size="30" /></div>
        <div class="course-overview-content">
          <h1>{{ course.name }}</h1>
          <div class="course-overview-meta">
          <p v-if="course.remark" class="course-remark">{{ course.remark }}</p>
          <p class="course-dates">更新于 {{ formatDate(course.updatedAt) }}</p>
          </div>
        </div>
        <CourseActions :course="course" labelled @saved="saved" @deleted="router.replace('/')" />
      </header>
      <p v-if="notice" class="notice" role="status"><AppIcon name="check" :size="17" />{{ notice }}</p>
      <nav class="course-tabs" aria-label="课程功能">
        <RouterLink :to="{query:{tab:'chapters'}}" :class="{active:tab==='chapters'}" :aria-current="tab==='chapters'?'page':undefined"><AppIcon name="network" :size="18" />章节复习</RouterLink>
        <RouterLink :to="{ query: { ...route.query, tab: 'materials' } }" :class="{ active: tab === 'materials' }" :aria-current="tab === 'materials' ? 'page' : undefined"><AppIcon name="file" :size="18" />课程课件</RouterLink>
        <RouterLink :to="{ query: { ...route.query, tab: 'focus' } }" :class="{ active: tab === 'focus' }" :aria-current="tab === 'focus' ? 'page' : undefined"><AppIcon name="bookmark" :size="18" />复习重点</RouterLink>
        <RouterLink :to="{ query: { ...route.query, tab: 'chat' } }" :class="{ active: tab === 'chat' }" :aria-current="tab === 'chat' ? 'page' : undefined"><AppIcon name="chat" :size="18" />答疑记录</RouterLink>
        <RouterLink :to="{ query: { tab: 'notes', notePage: route.query.notePage, noteQ: route.query.noteQ } }" :class="{ active: tab === 'notes' }" :aria-current="tab === 'notes' ? 'page' : undefined"><AppIcon name="edit" :size="18" />笔记</RouterLink>
        <RouterLink :to="{ query: { tab: 'questions' } }" :class="{ active: tab === 'questions' }" :aria-current="tab === 'questions' ? 'page' : undefined"><AppIcon name="outline" :size="18" />习题</RouterLink>
        <RouterLink :to="{ query: { tab: 'progress' } }" :class="{ active: tab === 'progress' }" :aria-current="tab === 'progress' ? 'page' : undefined"><AppIcon name="chart" :size="18" />复习进展</RouterLink>
      </nav>
      <StudyResume v-if="tab === 'chapters' || tab === 'materials'" :course-id="course.id" :revision="resumeRevision" />
      <FocusPanel v-if="tab === 'focus'" :key="course.id" :course-id="course.id" />
      <CourseProgress v-else-if="tab === 'progress'" :key="course.id" :course-id="course.id" />
      <ChatHistory v-else-if="tab === 'chat'" :course-id="course.id" />
      <CourseNotes v-else-if="tab === 'notes'" :course-id="course.id" />
      <MistakeBook v-else-if="tab === 'questions' && route.query.book === 'mistakes'" :key="course.id" :course-id="course.id" />
      <CourseQuestions v-else-if="tab === 'questions'" :key="course.id" :course-id="course.id" />
      <MaterialList v-else-if="tab==='materials'" @removed="resumeRevision++" :course-id="course.id" />
      <ChapterTree v-else :key="course.id" :course-id="course.id" />
    </template>
  </section>
</template>
