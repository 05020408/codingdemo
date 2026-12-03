<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from "vue";
import { useRoute } from "vue-router";
import { message, request } from "../api";
import ChapterRecommendations from "./ChapterRecommendations.vue";
import AppIcon from "./AppIcon.vue";

interface Source { material: string; name: string; page: number; readable: boolean; chapter: string }
interface Focus { id: string; content: string; mastery: string; version: number; pages: Source[]; sources: {material:string;name:string;version:string;number:number;text:string}[] }
interface Chapter { id: string; title: string; materials: { id: string; name: string }[]; focuses: Focus[] }
interface Tree { chapters: Chapter[]; unassigned: Focus[] }
const props = defineProps<{ courseId: string }>();
const route=useRoute();
const base = "/api/courses/" + props.courseId;
const path = base + "/chapters";
const storageKey = "chapter-tree:" + props.courseId;
const data = ref<Tree>(), error = ref(""), busy = ref(false), managing = ref(false);
const picking = ref("");
const open = ref<string[]>([]), adding = ref(""), text = ref(""), editing = ref(""), title = ref("");
type ReferencePanel = "pages" | "summary";
const referencePanels = ref<Record<string, ReferencePanel | undefined>>({});
function toggleReference(id: string, panel: ReferencePanel) {
  referencePanels.value[id] = referencePanels.value[id] === panel ? undefined : panel;
}
let focusRequest = {chapter:"", content:"", key:""};
let newChapterId = "";
const labels: Record<string,string> = { NOT_STARTED:"未开始", IN_PROGRESS:"复习中", UNFAMILIAR:"不熟悉", MASTERED:"已掌握" };
const groups = computed<Chapter[]>(() => {
  if (!data.value) return [];
  const { chapters, unassigned } = data.value;
  return unassigned.length ? [...chapters, { id:"pending", title:"待归章的重点", materials:[], focuses:unassigned }] : chapters;
});
function masteredCount(chapter: Chapter) {
  return chapter.focuses.filter(focus => focus.mastery === "MASTERED").length;
}
function remember() {
  try { localStorage.setItem(storageKey, JSON.stringify(open.value)); } catch { /* optional storage */ }
}
function toggle(id: string) {
  open.value = open.value.includes(id) ? open.value.filter(x=>x!==id) : [...open.value,id];
  remember();
}
async function load() {
  const initial = !data.value;
  const result = await request<Tree>(path);
  data.value = result;
  if (initial) {
    try {
      const saved: unknown = JSON.parse(localStorage.getItem(storageKey) ?? "null");
      if (Array.isArray(saved)) open.value = saved.filter(id=>groups.value.some(c=>c.id===id));
    } catch { /* use the initial chapter */ }
    const chapter=groups.value.find(c=>c.id===route.query.returnChapter);
    if(chapter){
      if(!open.value.includes(chapter.id)) open.value.push(chapter.id);
      const focus=chapter.focuses.find(f=>f.id===route.query.returnFocus);
      if (focus?.sources?.length) referencePanels.value[focus.id] = "summary";
      await nextTick();
      const row=document.getElementById(focus ? "focus-"+focus.id : "branch-"+chapter.id);
      row?.scrollIntoView({block:"center"});
    }
  }
}
async function run(action: ()=>Promise<unknown>, after?: ()=>void) {
  if (busy.value) return;
  error.value=""; busy.value=true;
  try { await action(); after?.(); await load(); }
  catch (e) { error.value=message(e); try { await load(); } catch { /* preserve the original error */ } }
  finally { busy.value=false; }
}
async function refresh() {
  try { error.value=""; await load(); } catch(e) { error.value=message(e); }
}
onMounted(refresh);
function value(event: Event) { return (event.target as HTMLSelectElement).value; }
function mastery(f: Focus, event: Event) {
  const select=event.target as HTMLSelectElement, next=select.value;
  select.value=f.mastery;
  void run(()=>request("/api/focuses/"+f.id,"PATCH",{masteryStatus:next,expectedVersion:f.version}));
}
function move(kind: "focuses"|"materials", id: string, from: string, event: Event, version?: number) {
  const select=event.target as HTMLSelectElement, to=value(event);
  select.value=from;
  if (to) void run(()=>request(path+"/"+to+"/"+kind+"/"+id,"PUT",{previousChapterId:from,expectedVersion:version}));
}
function enterFocus(id: string) { adding.value=id; text.value=""; focusRequest.key=""; }
function addFocus(id: string) {
  const content=text.value.trim();
  if (!content) return;
  if (!focusRequest.key || focusRequest.chapter!==id || focusRequest.content!==content)
    focusRequest={chapter:id,content,key:crypto.randomUUID()};
  void run(()=>request(base+"/focuses","POST",{content,chapterId:id},focusRequest.key),()=>{adding.value="";text.value="";});
}
function edit(id: string, name: string) {
  editing.value=id;
  title.value=name;
  if(id==="new") newChapterId=crypto.randomUUID();
}
function saveTitle() {
  const name=title.value.trim();
  if(!name) return;
  const existing=data.value?.chapters.find(c=>c.id===editing.value);
  const id=existing?.id ?? newChapterId;
  void run(()=>request(path+"/"+id+(existing?"/title":""),"PUT",{title:name,expectedTitle:existing?.title}),()=>{
    editing.value="";
    if(!existing && !open.value.includes(id)) toggle(id);
  });
}
function shift(index: number, step: number) {
  const previous=data.value!.chapters.map(c=>c.id), next=[...previous];
  next.splice(index+step,0,next.splice(index,1)[0]!);
  void run(()=>request(path+"/order","PUT",{previous,next}));
}
function manage() { managing.value=!managing.value; editing.value=""; adding.value=""; }
function reader(page: Source) { return {path:"/materials/"+page.material+"/read",query:{page:String(page.page),from:"chapters"}}; }
</script>

<template>
  <section class="chapter-tree" aria-labelledby="chapters-heading">
    <header class="tree-header"><h2 id="chapters-heading">章节复习树</h2>
      <button v-if="data" class="button secondary" :disabled="busy" @click="manage">{{ managing ? '完成管理' : '管理章节' }}</button>
    </header>
    <p v-if="error" class="error" role="alert">{{ error }} <button class="text-button" @click="refresh">刷新</button></p>
    <p v-if="!data && !error" role="status">正在读取章节…</p>
    <template v-if="data">
      <div v-if="managing" class="chapter-tools">
        <button class="text-button" :disabled="busy" @click="edit('new','')">＋ 新建章节</button>
      </div>
      <form v-if="editing" class="edit-form" @submit.prevent="saveTitle">
        <label>章节名称 <input v-model="title" required maxlength="200" autofocus /></label>
        <button class="button primary" :disabled="busy || !title.trim()">保存</button>
        <button type="button" class="text-button" @click="editing=''">取消</button>
      </form>
      <div v-if="!groups.length" class="state-panel">
        <p>上传课件后，可在这里按章复习。</p>
        <RouterLink class="button secondary" :to="{query:{tab:'materials'}}">去上传课件</RouterLink>
      </div>
      <div v-for="(chapter,index) in groups" :key="chapter.id" class="branch">
        <div class="chapter-line">
          <button class="chapter-toggle" :aria-expanded="open.includes(chapter.id)" :aria-controls="'branch-'+chapter.id" @click="toggle(chapter.id)">
            <span class="chevron" aria-hidden="true">{{ open.includes(chapter.id) ? '▾' : '▸' }}</span>
            <strong>{{ chapter.title }}</strong>
            <span class="chapter-count">
              <span>{{ chapter.id==='pending' ? chapter.focuses.length+' 项' : chapter.focuses.length ? '已掌握 '+masteredCount(chapter)+' / '+chapter.focuses.length : '暂无重点' }}</span>
              <meter v-if="chapter.id !== 'pending' && chapter.focuses.length" aria-hidden="true" min="0"
                :max="chapter.focuses.length" :value="masteredCount(chapter)" />
            </span>
          </button>
          <div v-if="managing && chapter.id!=='pending'" class="row-actions">
            <button class="text-button" :disabled="busy" @click="edit(chapter.id,chapter.title)">改名</button>
            <button class="text-button" :disabled="busy || index===0" @click="shift(index,-1)">上移</button>
            <button class="text-button" :disabled="busy || index===data.chapters.length-1" @click="shift(index,1)">下移</button>
          </div>
        </div>
        <div v-show="open.includes(chapter.id)" :id="'branch-'+chapter.id" class="leaves">
          <div v-if="managing" v-for="m in chapter.materials" :key="m.id" class="leaf material">
            <span>{{ m.name }}</span><label>所属章节 <select :value="chapter.id" :disabled="busy" @change="move('materials',m.id,chapter.id,$event)">
              <option v-for="c in data.chapters" :key="c.id" :value="c.id">{{ c.title }}</option>
            </select></label>
          </div>
          <div v-if="chapter.focuses.length" class="focus-columns" aria-hidden="true">
            <span>重点内容</span><span>掌握状态</span><span>课件定位</span><span>摘要依据</span>
          </div>
          <div v-for="f in chapter.focuses" :id="'focus-'+f.id" :key="f.id" class="leaf focus-row">
            <RouterLink class="focus-name" :to="{query:{tab:'focus',focus:f.id}}">{{ f.content }}</RouterLink>
            <select class="mastery-select" :data-status="f.mastery" :aria-label="f.content+' 掌握状态'" :value="f.mastery" :disabled="busy" @change="mastery(f,$event)">
              <option v-for="(name,key) in labels" :key="key" :value="key">{{ name }}</option>
            </select>
            <template v-if="f.pages.length===1 && f.pages[0]">
              <RouterLink v-if="f.pages[0].readable" class="page-reference reference-action" :title="f.pages[0].name" :to="reader(f.pages[0])"><AppIcon name="file" :size="15" />第 {{ f.pages[0].page }} 页</RouterLink>
              <span v-else class="page-reference muted">第 {{ f.pages[0].page }} 页 · 预览未就绪</span>
            </template>
            <button v-else-if="f.pages.length" type="button" class="page-reference reference-action"
              :aria-expanded="referencePanels[f.id] === 'pages'" :aria-controls="'pages-'+f.id" @click="toggleReference(f.id,'pages')">
              已确认 {{ f.pages.length }} 页<AppIcon class="disclosure-arrow" name="chevron" :size="13" />
            </button>
            <button v-if="f.sources?.length" type="button" class="summary-reference reference-action"
              :aria-expanded="referencePanels[f.id] === 'summary'" :aria-controls="'sources-'+f.id" @click="toggleReference(f.id,'summary')">
              摘要依据<AppIcon class="disclosure-arrow" name="chevron" :size="13" />
            </button>
            <div v-if="f.pages.length > 1" v-show="referencePanels[f.id] === 'pages'" class="reference-panel" :id="'pages-'+f.id">
              <div v-for="page in f.pages" :key="page.material+':'+page.page">
                <RouterLink v-if="page.readable" :to="reader(page)">{{ page.name }} · 第 {{ page.page }} 页 ↗</RouterLink>
                <span v-else>{{ page.name }} · 第 {{ page.page }} 页 · 预览未就绪</span>
              </div>
            </div>
            <div v-if="f.sources?.length" v-show="referencePanels[f.id] === 'summary'" class="reference-panel evidence" :id="'sources-'+f.id">
              <div v-for="(source,index) in f.sources" :key="index">
                <RouterLink :to="{path:'/materials/'+source.material+'/summary',query:{version:source.version,from:'chapters',returnChapter:chapter.id,returnFocus:f.id}}">{{ source.name }} · v{{ source.number }}</RouterLink>
                <p>{{ source.text }}</p>
              </div>
            </div>
            <label v-if="managing || chapter.id==='pending'" class="assign">归入章节
              <select :value="chapter.id" :disabled="busy" @change="move('focuses',f.id,chapter.id,$event,f.version)">
                <option v-if="chapter.id==='pending'" disabled value="pending">选择章节</option>
                <option v-for="c in data.chapters" :key="c.id" :value="c.id">{{ c.title }}</option>
              </select>
            </label>
          </div>
          <template v-if="chapter.id!=='pending'">
            <form v-if="adding===chapter.id" class="edit-form" @submit.prevent="addFocus(chapter.id)">
              <input v-model="text" aria-label="重点内容" required maxlength="2000" placeholder="输入本章复习重点" autofocus />
              <button class="button primary" :disabled="busy || !text.trim()">添加</button>
              <button type="button" class="text-button" @click="adding=''">取消</button>
            </form>
            <button v-else class="text-button add-focus" @click="enterFocus(chapter.id)">＋ 添加重点</button>
            <button v-if="picking!==chapter.id" class="text-button" @click="picking=chapter.id">从摘要提炼重点</button>
            <ChapterRecommendations v-if="picking===chapter.id" :course="courseId" :chapter="chapter.id" @close="picking=''" @applied="refresh" />
          </template>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.chapter-tree {max-width:76rem;margin:1rem auto 2rem;padding:clamp(1rem,2vw,1.8rem);background:white;border:1px solid var(--line);border-radius:12px}
.tree-header,.chapter-line,.row-actions,.edit-form,.leaf {display:flex;align-items:center;gap:.8rem}
.tree-header {justify-content:space-between;margin-bottom:1rem}
.tree-header h2 {margin:0;font-size:1.35rem}
.chapter-tools,.edit-form {margin:.65rem 0}
.branch {border-top:1px solid var(--line)}
.chapter-toggle {background:transparent;border:0;color:inherit;display:flex;align-items:center;gap:.7rem;min-width:0;flex:1;padding:1rem .25rem;text-align:left;cursor:pointer}
.chapter-toggle strong,.focus-name {overflow-wrap:anywhere}
.chapter-count {margin-left:auto;white-space:nowrap;color:var(--muted);font-size:.85rem;font-variant-numeric:tabular-nums}
.chapter-count { display: grid; justify-items: end; gap: 5px; }
.chapter-count meter { appearance: none; width: 6rem; height: 5px; border: 0; border-radius: 4px; background: var(--line); overflow: hidden; }
.chapter-count meter::-webkit-meter-bar { height: 5px; border: 0; background: var(--line); }
.chapter-count meter::-webkit-meter-optimum-value { background: var(--teal); }
.chapter-count meter::-moz-meter-bar { background: var(--teal); }
.chapter-toggle .chevron { display: grid; place-items: center; flex: 0 0 1.65rem; height: 1.65rem; border-radius: 6px; background: var(--accent-soft); color: var(--accent); }
.chapter-toggle[aria-expanded="true"] .chevron { background: var(--accent); color: white; }
.chapter-toggle:hover strong { color: var(--accent); }
.leaves {margin:0 0 .85rem .65rem;padding-left:1.25rem;border-left:2px solid var(--line)}
.leaf,.edit-form {flex-wrap:wrap;padding:.45rem 0}
.leaf {font-size:.9rem}
.focus-name,.material>span {flex:1 1 16rem;color:inherit}
select,input {max-width:100%;font:inherit}
.edit-form input {min-width:14rem}
.leaf select {border:1px solid var(--line);border-radius:.35rem;padding:.25rem;background:white}
.add-focus {cursor:pointer;color:var(--accent)}
.focus-columns, .leaf.focus-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 6rem 7.25rem 6.25rem;
  align-items: center;
  gap: .5rem 1rem;
  padding: .6rem .5rem;
}
.focus-columns { font-size: .75rem; color: var(--muted); background: #f6f7fa; border-radius: 5px; }
.focus-row + .focus-row { border-top: 1px solid #edf0f5; }
.focus-name { grid-column: 1; line-height: 1.65; }
.focus-name:hover { color: var(--accent); text-decoration: underline; }
.leaf .mastery-select {
  grid-column: 2; grid-row: 1; width: 100%; min-height: 32px; padding: .25rem .45rem;
  font-size: .82rem; font-weight: 600; background: #f1f3f6; color: #526076;
}
.mastery-select[data-status="IN_PROGRESS"] { background: var(--accent-soft); color: var(--accent); border-color: #c8d3eb; }
.mastery-select[data-status="MASTERED"] { background: #e9f5ef; color: #256853; border-color: #c3ddd1; }
.mastery-select[data-status="UNFAMILIAR"] { background: #fff3df; color: #855716; border-color: #e7d3b5; }
.page-reference { grid-column: 3; grid-row: 1; }
.summary-reference { grid-column: 4; grid-row: 1; }
.reference-action {
  justify-self: start; display: inline-flex; align-items: center; gap: .3rem; min-height: 32px;
  border: 0; border-radius: 5px; padding: .25rem .4rem; background: transparent;
  color: var(--accent); font: inherit; font-size: .82rem; cursor: pointer;
}
.reference-action:hover, .reference-action[aria-expanded="true"] { background: var(--accent-soft); }
.disclosure-arrow { transform: rotate(90deg); }
.reference-action[aria-expanded="true"] .disclosure-arrow { transform: rotate(-90deg); }
.reference-panel, .focus-row .assign { grid-column: 1 / -1; }
.reference-panel { min-width: 0; border-inline-start: 3px solid #b3bed6; padding: .65rem 1rem; background: #f6f7fb; overflow-wrap: anywhere; }
.reference-panel > div + div { margin-top: .55rem; }
.reference-panel a { color: var(--accent); text-decoration: underline; text-underline-offset: .17em; }
.reference-panel p { margin: .25rem 0 0; max-width: 78ch; }
@media (max-width: 760px) {
  .focus-columns { display: none; }
  .leaf.focus-row { grid-template-columns: minmax(0, 5.5rem) minmax(0, 7rem) minmax(0, 6rem); gap: .4rem; }
  .focus-row .focus-name { grid-column: 1 / -1; }
  .focus-row .mastery-select, .page-reference, .summary-reference { grid-row: 2; }
  .focus-row .mastery-select { grid-column: 1; }
  .page-reference { grid-column: 2; }
  .summary-reference { grid-column: 3; }
}
.assign,.material label {font-size:.8rem;color:var(--muted)}
</style>
