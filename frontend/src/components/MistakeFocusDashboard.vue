<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { message, request } from "../api";
import { kinds } from "../questions";
import { outcomeLabels, ratingLabels, type PracticeKind, type Rating } from "../practices";

interface Focus { id: string; content: string }
interface Tree { chapters: { title: string; focuses: Focus[] }[]; unassigned: Focus[] }
interface Counts { focus: string | null; practiced: number; active: number; historical: number; lastWrongAt: string | null }
interface Row extends Focus, Counts { chapter: string }
interface Item {
  id: string; kind: PracticeKind; stem: string; wrongCount: number; active: boolean; deleted: boolean;
  recentResult: Rating | keyof typeof outcomeLabels | null; practiceId: string | null; position: number;
}
const props = defineProps<{ courseId: string; busy: boolean }>();
defineEmits<{ retry: [item: Item, group: string] }>();
const route = useRoute();
const base = "/api/courses/" + encodeURIComponent(props.courseId);
const groups = ref<Row[]>([]), loading = ref(true), error = ref("");
const expanded = ref(new Set<string>());
const details = ref<Record<string, Item[]>>({}), errors = ref<Record<string,string>>({});
const pending = new Set<string>();
const showAll = computed(() => route.query.wrongScope === "all");
const visible = computed(() => showAll.value ? groups.value : groups.value.filter(row => row.active).sort((a,b) =>
  Number(a.id === "unlinked") - Number(b.id === "unlinked") || b.active - a.active ||
  (b.lastWrongAt ?? "").localeCompare(a.lastWrongAt ?? "")));

async function load() {
  loading.value = true; error.value = "";
  try {
    const [tree, counts] = await Promise.all([
      request<Tree>(base + "/chapters"), request<Counts[]>(base + "/mistakes/focuses"),
    ]);
    const byFocus = new Map(counts.map(row => [row.focus, row]));
    const rows: Row[] = [];
    function append(focus: Focus, chapter: string, stats = byFocus.get(focus.id)) {
      rows.push({ ...focus, chapter, focus: focus.id, practiced: 0, active: 0, historical: 0, lastWrongAt: null, ...stats });
    }
    for (const chapter of tree.chapters) for (const focus of chapter.focuses) append(focus, chapter.title);
    for (const focus of tree.unassigned) append(focus,"待归章");
    const unlinked = byFocus.get(null);
    if (unlinked?.historical) append({ id: "unlinked", content: "未关联重点" }, "—", unlinked);
    groups.value = rows;
    await openInitial();
  } catch (cause) { error.value = message(cause); }
  finally { loading.value = false; }
}
async function readItems(row: Row) {
  if (!row.historical || details.value[row.id] || pending.has(row.id)) return;
  pending.add(row.id);
  delete errors.value[row.id];
  try { details.value[row.id] = await request<Item[]>(base + "/mistakes/focuses/" + row.id); }
  catch (cause) { errors.value[row.id] = message(cause); }
  finally { pending.delete(row.id); }
}
function toggle(row: Row) {
  if (expanded.value.has(row.id)) expanded.value.delete(row.id);
  else { expanded.value.add(row.id); void readItems(row); }
}
async function openInitial() {
  expanded.value.clear();
  const restored = visible.value.find(row => row.id === route.query.wrongGroup);
  const row = restored ?? visible.value[0];
  if (!row) return;
  expanded.value.add(row.id);
  void readItems(row);
  if (restored) {
    await nextTick();
    requestAnimationFrame(() => document.getElementById("mistake-group-" + row.id)?.scrollIntoView({block:"nearest"}));
  }
}
function reviewLink(item: Item, group: string) {
  const path = item.kind === "SHORT" ? "short-practices" : "practices";
  return { path: "/courses/" + props.courseId + "/" + path + "/" + item.practiceId,
    query: { ...route.query, wrongView: "focus", wrongGroup: group, step: String(item.position) } };
}
function recent(item: Item) {
  const result = item.recentResult;
  if (!result) return "";
  if (result in ratingLabels) return "最近自评：" + ratingLabels[result as Rating];
  return "最近作答：" + outcomeLabels[result as keyof typeof outcomeLabels];
}
watch([showAll, () => route.query.wrongGroup], openInitial);
onMounted(load);
</script>

<template>
  <section class="focus-dashboard" aria-label="按重点查看错题">
    <div class="scopes" role="group" aria-label="重点范围">
      <RouterLink v-for="scope in ['active','all']" :key="scope"
        :aria-current-value="showAll === (scope === 'all') ? 'page' : 'false'"
        :class="{selected:showAll === (scope === 'all')}"
        :to="{query:{tab:'questions',book:'mistakes',wrongView:'focus',wrongScope:scope === 'all' ? 'all' : undefined}}">
        {{ scope === 'all' ? '全部重点' : '待巩固重点' }}
      </RouterLink>
    </div>
    <p v-if="loading" class="state-panel" role="status">正在读取重点…</p>
    <p v-else-if="error" class="error" role="alert">{{ error }} <button class="text-button" @click="load">重试</button></p>
    <p v-else-if="!visible.length" class="state-panel">{{ showAll ? '这门课还没有复习重点或错题。' : '当前没有待巩固的错题。' }}</p>
    <div v-else class="table-wrap">
      <table>
        <thead><tr><th scope="col">复习重点</th><th scope="col">所属章节</th><th scope="col">待巩固</th><th scope="col">历史错过</th></tr></thead>
        <tbody v-for="row in visible" :key="row.id">
          <tr :id="'mistake-group-' + row.id" :class="{open:expanded.has(row.id)}">
            <th scope="row"><button class="row-toggle" :aria-expanded="expanded.has(row.id)" @click="toggle(row)">
              <span aria-hidden="true" class="chevron">{{ expanded.has(row.id) ? '▾' : '▸' }}</span>{{ row.content }}
            </button></th>
            <td>{{ row.chapter }}</td>
            <td><span :class="{count:row.active}">{{ row.active }} 道</span></td>
            <td>{{ row.historical ? row.historical + ' 道' : row.practiced ? '已练，暂无错题' : '尚未练习' }}</td>
          </tr>
          <tr v-if="expanded.has(row.id)" class="detail-row"><td colspan="4">
            <p v-if="!row.historical">{{ row.practiced ? '已做过这个重点的练习，暂无错题。' : '这个重点还没有已判分或已自评的作答。' }}</p>
            <p v-else-if="errors[row.id]" role="alert">{{ errors[row.id] }} <button class="text-button" @click="readItems(row)">重试</button></p>
            <p v-else-if="!details[row.id]" role="status">正在读取错题…</p>
            <ul v-else class="items">
              <li v-for="item in details[row.id]" :key="item.id">
                <div><small>{{ kinds[item.kind] }} · {{ item.active ? '待巩固' : '已移出待巩固' }}{{ item.deleted ? ' · 原题已删除' : '' }}</small>
                  <RouterLink v-if="item.practiceId" class="stem" :to="reviewLink(item,row.id)">{{ item.stem }}</RouterLink>
                  <strong v-else class="stem">{{ item.stem }}</strong>
                  <small>{{ item.kind === 'SHORT' ? '累计需巩固' : '累计答错' }} {{ item.wrongCount }} 次 · {{ recent(item) }}</small>
                </div>
                <button v-if="item.active && !item.deleted" class="button secondary" :disabled="busy" @click="$emit('retry',item,row.id)">重练此题</button>
              </li>
            </ul>
          </td></tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<style scoped>
.scopes {display:flex;gap:.3rem;margin:1rem 0;width:fit-content;background:var(--surface,#f2f5f8);padding:.25rem;border:1px solid var(--line);border-radius:.55rem}
.scopes a {padding:.4rem .85rem;border-radius:.35rem;text-decoration:none;color:var(--muted)}
.scopes .selected {background:white;color:var(--ink);font-weight:650;box-shadow:0 1px 4px #20365024}
.table-wrap {overflow-x:auto;border:1px solid var(--line);border-radius:.65rem;background:white}
table {width:100%;border-collapse:collapse;text-align:left;color:var(--ink)}
th,td {padding:.8rem 1rem;border-bottom:1px solid var(--line)}
thead th {background:#f4f7fa;font-size:.85rem;color:var(--muted)}
tbody:last-child tr:last-child>* {border-bottom:0}
tbody th {width:52%}
tbody td {color:var(--muted)}
td:nth-child(n+3),thead th:nth-child(n+3) {white-space:nowrap;text-align:center}
.row-toggle {display:flex;align-items:baseline;gap:.55rem;border:0;background:transparent;color:inherit;text-align:left;font:inherit;cursor:pointer;width:100%}
.chevron {color:#14766e}
.count {display:inline-block;border-radius:1rem;padding:.1rem .65rem;background:#fff0d8;color:#834a0b;font-weight:650}
.open {background:#f1f8f7}
.detail-row td {padding:.35rem 1rem .45rem 2.6rem}
.items {list-style:none;margin:0;padding:0}
.items li {display:flex;align-items:center;justify-content:space-between;gap:1rem;padding:.7rem 0}
.items li+li {border-top:1px solid var(--line)}
.stem {display:block;margin:.2rem 0;color:var(--ink);font-weight:600;overflow-wrap:anywhere;text-decoration:none}
a.stem:hover {text-decoration:underline}
.items .button {flex:none}
</style>
