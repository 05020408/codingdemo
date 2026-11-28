import type { Router } from "vue-router";

export function loginDestination(router: Router, next: unknown): string {
  if (typeof next !== "string" || !next.startsWith("/") || next.startsWith("//") || next.includes("\\")) return "/";
  const route = router.resolve(next);
  if (!route.matched.length || route.matched.some(record => record.path === "/login" || record.redirect)) return "/";
  return route.fullPath;
}
