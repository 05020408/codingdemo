import { createApp } from "vue";
import { createPinia } from "pinia";
import { createRouter, createWebHistory } from "vue-router";
import { loginDestination } from "./loginNavigation";
import App from "./App.vue";
import Login from "./views/Login.vue";
import Courses from "./views/Courses.vue";
import CourseDetail from "./views/CourseDetail.vue";
import MaterialReader from "./views/MaterialReader.vue";
import MaterialSummary from "./views/MaterialSummary.vue";
import { useAuth } from "./stores/auth";
import "./style.css";
import "./course-workspace.css";
import "./study-workspace.css";
import "./compact.css";
import "./reader-workspace.css";
import "./home-shelf.css";
import "./course-space.css";
import "./focus-desk.css";
import "./global-layout.css";

const app = createApp(App);
app.use(createPinia());
const router = createRouter({
  history: createWebHistory(),
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition;
    if (to.path !== from.path) return { top: 0 };
    return false;
  },
  routes: [
    { path: "/login", component: Login },
    { path: "/", component: Courses },
    { path: "/courses/:id", component: CourseDetail },
    { path: "/courses/:id/short-practices/:practice", props: { kind: "SHORT" }, component: () => import("./views/PracticeView.vue") },
    { path: "/courses/:id/practices/:practice", component: () => import("./views/PracticeView.vue") },
    { path: "/materials/:id/read", component: MaterialReader },
    { path: "/materials/:id/summary", component: MaterialSummary },
    { path: "/:pathMatch(.*)*", redirect: "/" },
  ],
});
router.beforeEach(async (to) => {
  const auth = useAuth();
  await auth.restore();
  if (!auth.user && to.path !== "/login") return { path: "/login", query: { next: to.fullPath } };
  if (auth.user && to.path === "/login") return loginDestination(router, to.query.next);
});
app.use(router);
window.addEventListener("review-session-expired", () => {
  useAuth().user = null;
  const current = router.currentRoute.value;
  if (current.path !== "/login") void router.replace({ path: "/login", query: { next: current.fullPath } });
});
app.mount("#app");
