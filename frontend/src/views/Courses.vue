<script setup lang="ts">
import StudyResume from "../components/StudyResume.vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { message, request } from "../api";
import type { Course, Page } from "../api";
import { courseIcon, courseTheme, formatDate } from "../coursePresentation";
import AppIcon from "../components/AppIcon.vue";
import BookStack from "../components/BookStack.vue";
import CourseActions from "../components/CourseActions.vue";
import CourseForm from "../components/CourseForm.vue";

const route = useRoute(), router = useRouter();
const courses = ref<Course[]>([]), total = ref(0), loading = ref(true);
const error = ref(""), adding = ref(false), notice = ref("");
const searchText = ref("");
const query = computed(() => typeof route.query.q === "string" ? route.query.q.trim() : "");
const page = computed(() => {
  const value = typeof route.query.page === "string" ? Number(route.query.page) : 1;
  return Number.isInteger(value) && value >= 1 && value <= 1000000 ? value : 1;
});
let generation = 0, disposed = false;

async function load() {
  const current = ++generation;
  loading.value = true;
  error.value = "";
  try {
    const params = new URLSearchParams({ page: String(page.value), size: "12", q: query.value });
    const data = await request<Page<Course>>(`/api/courses?${params}`);
    if (disposed || current !== generation) return;
    if (page.value > 1 && !data.items.length) {
      await navigate(Math.max(1, Math.ceil(data.total / 12)), true);
      return;
    }
    courses.value = data.items;
    total.value = data.total;
  } catch (cause) {
    if (!disposed && current === generation) error.value = message(cause);
  } finally {
    if (!disposed && current === generation) loading.value = false;
  }
}
function navigate(target: number, replace = false, q = query.value) {
  const location = { path: "/", query: { ...(q ? { q } : {}), ...(target > 1 ? { page: String(target) } : {}) } };
  return replace ? router.replace(location) : router.push(location);
}
async function search() {
  const q = searchText.value.trim();
  if (q === query.value && page.value === 1) await load();
  else await navigate(1, false, q);
}
async function clearSearch() {
  searchText.value = "";
  if (!query.value && page.value === 1) await load();
  else await navigate(1, false, "");
}
async function added() {
  adding.value = false;
  notice.value = "课程已添加。";
  if (query.value || page.value !== 1) await navigate(1, false, "");
  else await load();
}
async function updated() {
  notice.value = "课程信息已保存。";
  await load();
}
async function deleted() {
  notice.value = "课程已移除，关联数据正在后台清理。";
  await load();
}
watch([query, page], () => {
  searchText.value = query.value;
  void load();
}, { immediate: true });
onBeforeUnmount(() => { disposed = true; generation++; });
</script>

<template>
  <section class="page-content collection-page">
    <div class="page-heading collection-heading">
      <div class="shelf-intro">
        <h1>我的课程</h1>
        <div class="shelf-actions">
          <button class="button primary" @click="adding = true"><AppIcon name="add" :size="18" />添加课程</button>
          <RouterLink v-if="!loading && !error && !query && page === 1 && total > 1 && courses[0]" class="recent-course" :to="`/courses/${courses[0].id}`">
            <span>最近更新</span><strong>{{ courses[0].name }}</strong><AppIcon name="arrow" :size="16" />
          </RouterLink>
        </div>
      </div>
      <BookStack />
    </div>
    <p v-if="notice" role="status" class="notice"><AppIcon name="check" :size="17" />{{ notice }}</p>
    <StudyResume v-if="!query && page === 1 && total" :revision="total" />
    <div class="collection-toolbar">
      <div class="collection-caption">
        <h2>{{ query ? "搜索结果" : "全部课程" }}<span v-if="!loading && !error" class="count">{{ total }} 门</span></h2>
        <span v-if="query" class="muted">“{{ query }}”</span>
      </div>
      <form class="course-search" role="search" @submit.prevent="search">
        <AppIcon name="search" :size="19" />
        <label for="course-search" class="sr-only">搜索课程名称或备注</label>
        <input id="course-search" v-model="searchText" type="search" maxlength="100" placeholder="搜索课程名称或备注" />
        <button v-if="searchText || query" type="button" class="search-clear" aria-label="清除搜索" @click="clearSearch"><AppIcon name="close" :size="16" /></button>
        <button class="search-submit" type="submit">搜索</button>
      </form>
      <span class="collection-sort"><AppIcon name="clock" :size="15" />按最近更新排序</span>
    </div>
    <div v-if="loading" class="course-grid skeleton-grid" role="status" aria-label="正在加载课程">
      <span class="sr-only">正在加载全部课程…</span>
      <div v-for="n in 3" :key="n" class="course-skeleton" aria-hidden="true"><i></i><i></i><i></i><i></i></div>
    </div>
    <div v-else-if="error" class="state-panel">
      <h2>全部课程暂时无法加载</h2>
      <p role="alert" class="error">{{ error }}</p>
      <button class="button secondary" @click="load"><AppIcon name="refresh" :size="17" />重新加载</button>
    </div>
    <div v-else-if="!total && query" class="empty-state search-empty">
      <span class="empty-symbol" aria-hidden="true"><AppIcon name="search" :size="28" /></span>
      <h2>没有找到相关课程</h2>
      <p>试试其他名称或备注。</p>
      <button class="button secondary" @click="clearSearch">查看全部课程</button>
    </div>
    <div v-else-if="!total" class="empty-state">
      <div class="empty-book" aria-hidden="true"><span>知笺</span><i></i><i></i><i></i></div>
      <h2>添加你的第一门课程</h2>
      <p>添加课程后，即可上传课件。</p>
      <button class="button primary" @click="adding = true"><AppIcon name="add" />添加课程</button>
    </div>
    <div v-else class="course-grid">
      <article v-for="course in courses" :key="course.id" class="course-card" :style="courseTheme(course.id)">
        <RouterLink :to="`/courses/${course.id}`" class="course-card-link">
          <div class="card-top" aria-hidden="true"><span class="course-bookmark"><AppIcon class="course-subject-icon" :name="courseIcon(course.name)" :size="30" /></span><AppIcon class="course-imprint" :name="courseIcon(course.name)" :size="96" /></div>
          <h3>{{ course.name }}</h3>
          <p v-if="course.remark" class="course-card-remark">{{ course.remark }}</p>
          <div class="card-footer"><span>{{ formatDate(course.updatedAt) }} 更新</span><strong>进入课程<AppIcon name="arrow" :size="16" /></strong></div>
        </RouterLink>
        <CourseActions class="course-card-manage" :course="course" @saved="updated" @deleted="deleted" />
      </article>
    </div>
    <nav v-if="total > 12 && !error" class="pagination" aria-label="课程分页">
      <button class="button secondary" :disabled="page === 1 || loading" @click="navigate(page - 1)">上一页</button>
      <span>{{ page }} / {{ Math.ceil(total / 12) }}</span>
      <button class="button secondary" :disabled="page * 12 >= total || loading" @click="navigate(page + 1)">下一页</button>
    </nav>
    <CourseForm v-if="adding" @close="adding = false" @saved="added" />
  </section>
</template>
