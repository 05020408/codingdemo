<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref } from "vue";
import { onBeforeRouteLeave, onBeforeRouteUpdate } from "vue-router";
import { message, request } from "../api";
import type { QuestionBody, QuestionItem } from "../questions";

const props = defineProps<{ courseId: string }>();
const emit = defineEmits<{ close: []; imported: [count: number] }>();
interface Fragment {
  position: string; original: string; recognized: boolean; warning: string;
  kind: QuestionItem["kind"]; body: QuestionBody;
}
interface Preview { fileName: string; digest: string; fragments: Fragment[]; warnings: string[] }
interface Row { fragment: number; selected: boolean; kind: Fragment["kind"]; body: QuestionBody }
const dialog = ref<HTMLDialogElement>();
const file = ref<File>();
const preview = ref<Preview>();
const rows = ref<Row[]>([]);
const current = ref(0), busy = ref(false), error = ref("");
const row = computed(() => rows.value[current.value]);
const source = computed(() => row.value && preview.value?.fragments[row.value.fragment]);
const selected = computed(() => rows.value.filter(r => r.selected));
const base = "/api/courses/" + encodeURIComponent(props.courseId) + "/question-imports";
let batch = crypto.randomUUID();
function selectFile(event: Event) {
  file.value = (event.target as HTMLInputElement).files?.[0];
  error.value = "";
}
function canClose() {
  return !busy.value && (!preview.value || window.confirm("放弃本次导入预览和修改？"));
}
function close() { if (canClose()) emit("close"); }
function beforeUnload(e: BeforeUnloadEvent) {
  if (preview.value || busy.value) { e.preventDefault(); e.returnValue = ""; }
}
onMounted(() => { dialog.value?.showModal(); window.addEventListener("beforeunload",beforeUnload); });
onBeforeUnmount(() => window.removeEventListener("beforeunload",beforeUnload));
onBeforeRouteLeave(canClose);
onBeforeRouteUpdate(canClose);
async function read() {
  if (!file.value || busy.value) return;
  if (!/\.(pdf|docx)$/i.test(file.value.name) || file.value.size > 20 * 1024 * 1024) {
    error.value = "请选择 20 MiB 以内的 PDF 或 DOCX 文件。"; return;
  }
  busy.value = true; error.value = "";
  try {
    const form = new FormData(); form.append("file",file.value);
    const data = await request<Preview>(base + "/preview","POST",form);
    preview.value = data;
    rows.value = data.fragments.map((f,i) => ({
      fragment: i, selected: f.recognized, kind: f.kind,
      body: { ...f.body, options: f.body.options.map((o,n) => ({ id: "option"+n, text:o.text })),
        answer: f.kind === "SHORT" ? f.body.answer : f.body.options.some(o=>o.id===f.body.answer) ? "option"+f.body.options.findIndex(o=>o.id===f.body.answer) : "" }
    }));
    current.value = Math.max(0,rows.value.findIndex(r=>r.selected));
    batch = crypto.randomUUID();
  } catch (e) { error.value = message(e); }
  finally { busy.value = false; }
}
function changeKind() {
  const r = row.value;
  if (!r) return;
  r.body.answer = "";
  r.body.options = r.kind === "SHORT" ? [] : [{ id:"a",text:"" },{ id:"b",text:"" }];
}
function addOption() { row.value?.body.options.push({id:crypto.randomUUID(),text:""}); }
function removeOption(id: string) {
  const body = row.value?.body;
  if (!body) return;
  body.options = body.options.filter(o=>o.id!==id);
  if (body.answer===id) body.answer="";
}
function insert() {
  if (!row.value) return;
  rows.value.splice(current.value+1,0,{ fragment:row.value.fragment,selected:true,kind:"SHORT",body:{stem:"",options:[],answer:"",explanation:""} });
  current.value++;
}
function issue(r: Row) {
  if (!r.body.stem.trim()) return "请填写题干";
  if (r.kind === "SINGLE") {
    const options = r.body.options.map(o=>o.text.trim());
    if (options.length<2 || options.length>10 || options.some(t=>!t) || new Set(options).size!==options.length)
      return "请填写 2 至 10 个内容不同的选项";
  }
  return "";
}
async function confirmImport() {
  if (!preview.value || !file.value || busy.value || !selected.value.length) return;
  for (const r of selected.value) {
    const why = issue(r);
    if (why) { current.value=rows.value.indexOf(r); error.value=why; return; }
  }
  busy.value=true; error.value="";
  try {
    const form = new FormData(); form.append("file",file.value);
    form.append("confirmation", new Blob([JSON.stringify({
      digest:preview.value.digest, items:selected.value.map(({fragment,kind,body})=>({fragment,kind,body}))
    })],{type:"application/json"}));
    const result=await request<{count:number}>(base+"/"+batch+"/confirm","POST",form);
    preview.value=undefined;
    emit("imported",result.count);
  } catch (e) { error.value=message(e); }
  finally {busy.value=false;}
}
</script>
<template>
  <dialog ref="dialog" class="dialog import-dialog" aria-labelledby="import-title" @cancel.prevent="close">
    <header><h2 id="import-title">{{ preview ? "核对导入预览" : "导入习题" }}</h2>
      <button type="button" class="text-button" :disabled="busy" @click="close">取消</button></header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <fieldset :disabled="busy">
      <template v-if="!preview">
        <label for="exercise-file">习题文件</label>
        <input id="exercise-file" type="file" accept=".pdf,.docx" @change="selectFile" />
        <p class="muted">支持含文字的 PDF、DOCX，最大 20 MiB。确认后加入本课程题库。</p>
        <button class="button primary" :disabled="!file" @click="read">{{busy?"正在提取…":"预览习题"}}</button>
      </template>
      <template v-else-if="row && source">
        <p class="file-label">{{preview.fileName}}</p>
        <details v-if="preview.warnings.length"><summary>文件提示（{{preview.warnings.length}}）</summary>
          <ul><li v-for="w in preview.warnings" :key="w">{{w}}</li></ul></details>
        <div class="import-nav"><button class="button secondary" :disabled="current===0" @click="current--">上一项</button>
          <select v-model="current" aria-label="选择预览项">
            <option v-for="(r,i) in rows" :key="i" :value="i">{{i+1}} / {{rows.length}} · {{r.selected?"已选":"未选"}} · {{r.body.stem.slice(0,28) || "待补录"}}</option>
          </select><button class="button secondary" :disabled="current===rows.length-1" @click="current++">下一项</button></div>
        <div class="review-grid">
          <section><h3>文件原文</h3><p class="muted">{{source.position}}</p>
            <pre>{{source.original}}</pre><p v-if="source.warning" class="muted">{{source.warning}}</p>
            <button class="text-button" :disabled="rows.length>=300" @click="insert">从这段原文补录一题</button>
          </section>
          <section class="edit-fields">
            <label class="include"><input type="checkbox" v-model="row.selected"> 导入此题</label>
            <label>题型<select v-model="row.kind" @change="changeKind"><option value="SINGLE">单选题</option><option value="SHORT">简答题</option></select></label>
            <label>题干<textarea v-model="row.body.stem" maxlength="8000" rows="3"></textarea></label>
            <template v-if="row.kind==='SINGLE'">
              <div class="choice" v-for="(o,n) in row.body.options" :key="o.id">
                <label>选项 {{n+1}}<input v-model="o.text" maxlength="2000"></label>
                <button class="text-button" :aria-label="'移除选项 '+(n+1)" @click="removeOption(o.id)">移除</button>
              </div>
              <button class="text-button" :disabled="row.body.options.length>=10" @click="addOption">添加选项</button>
              <label>正确选项<select v-model="row.body.answer"><option value="">原题未提供答案</option>
                <option v-for="(o,n) in row.body.options" :key="o.id" :value="o.id">{{n+1}} · {{o.text}}</option></select></label>
            </template>
            <label v-else>参考答案<textarea v-model="row.body.answer" maxlength="8000" rows="2" placeholder="原题未提供答案时留空"></textarea></label>
            <label>解析<textarea v-model="row.body.explanation" maxlength="8000" rows="2"></textarea></label>
          </section>
        </div>
        <footer><span>已选 {{selected.length}} 道</span><button class="button primary" :disabled="!selected.length" @click="confirmImport">{{busy?"正在入库…":"确认导入"}}</button></footer>
      </template>
    </fieldset>
  </dialog>
</template>
<style scoped>
.import-dialog { width: min(54rem, 94vw); max-height: 88dvh; overflow: auto; }
.import-dialog header,.import-dialog footer,.import-nav,.choice {display:flex;gap:.6rem;align-items:center}
.import-dialog header,.import-dialog footer {justify-content:space-between}
.import-dialog h2,.import-dialog h3 {margin:.25rem 0}
fieldset {border:0;padding:0;margin:1rem 0 0;min-width:0}
.file-label,pre {overflow-wrap:anywhere}
.import-nav {margin:1rem 0}.import-nav select {flex:1;width:0}.import-nav button {white-space:nowrap}
.review-grid {display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1.2fr);gap:1.1rem}
.review-grid section:first-child {background:var(--surface-alt,#f5f7fb);padding:1rem;border-radius:.5rem;align-self:start}
pre {white-space:pre-wrap;font:inherit;max-height:40vh;overflow:auto}
.edit-fields {display:grid;gap:.6rem}.edit-fields label {display:grid;gap:.2rem;margin:0}
.edit-fields .include {display:flex;align-items:center}.include input {width:auto}
.choice label {flex:1;min-width:0}.edit-fields :is(input:not([type=checkbox]),textarea,select) {width:100%;min-width:0}
.import-dialog footer {border-top:1px solid var(--line);padding-top:.8rem;margin-top:1rem}
@media (max-width:650px) {.review-grid {grid-template-columns:1fr}.import-dialog {padding:1rem}}
</style>
