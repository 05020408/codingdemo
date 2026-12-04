<script setup lang="ts">
import AppIcon from "./AppIcon.vue";

export type FocusCreationOrigin = "MANUAL" | "SUMMARY" | null;
defineProps<{ origin: FocusCreationOrigin; labelled?: boolean }>();
const origins = {
  MANUAL: { icon: "edit", label: "我添加的" },
  SUMMARY: { icon: "file", label: "摘要提炼" },
} as const;
</script>

<template>
  <span v-if="origin && origins[origin]" class="focus-origin" :data-origin="origin"
    :class="{ labelled }" :title="origins[origin].label">
    <AppIcon :name="origins[origin].icon" :size="15" />
    <span class="origin-caption" :class="{ 'sr-only': !labelled }">{{ origins[origin].label }}</span>
  </span>
</template>

<style scoped>
.focus-origin {
  display: inline-flex; align-items: center; justify-content: center; gap: .3rem;
  flex: none; box-sizing: border-box; min-width: 1.5rem; height: 1.5rem;
  border-radius: .35rem; background: #eaf0f5; color: #475e73;
  font: 600 .75rem/1.2 system-ui, sans-serif; white-space: nowrap;
}
.focus-origin[data-origin="SUMMARY"] { background: #f1ebfa; color: #67438e; }
.focus-origin.labelled { padding-inline: .4rem; }
.focus-name:focus-visible .origin-caption.sr-only,
.focus-item:focus-visible .origin-caption.sr-only {
  position: static; width: auto; height: auto; margin: 0; clip: auto; clip-path: none;
  overflow: visible; padding-right: .35rem;
}
</style>
