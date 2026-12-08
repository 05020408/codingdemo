<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { ApiError, message, request } from "../api";
interface Evidence {material:string; name:string; version:string; number:number; text:string; pages:number[]}
interface Option {key:string; text:string; sources:Evidence[]; added:boolean; similar:string|null}
interface Preview {
  completed:number; total:number; snapshot:string; checklist:Option[]; recommendations:Option[]; cached:boolean; updated:boolean;
  materials:{id:string;name:string;ready:boolean}[];
}
const props=defineProps<{course:string;chapter:string}>();
const emit=defineEmits<{applied:[];close:[]}>();
const path="/api/courses/"+props.course+"/chapters/"+props.chapter+"/recommendations";
const data=ref<Preview>(), busy=ref(false), error=ref(""), notice=ref(""), raw=ref(false), selected=ref<string[]>([]);
const ready=computed(()=>data.value?.materials.filter(m=>m.ready).length ?? 0);
const items=computed(()=>raw.value?data.value?.checklist:data.value?.recommendations);
async function load() {
  const next=await request<Preview>(path);
  data.value=next; raw.value=!next.cached; selected.value=[];
}
async function open() {
  busy.value=true; error.value="";
  try {await load();} catch(e){error.value=message(e);} finally{busy.value=false;}
}
onMounted(open);
async function generate() {
  busy.value=true; error.value=""; notice.value="";
  try {
    do {data.value=await request<Preview>(path+"/generate?step=true","POST");} while(!data.value.cached);
    raw.value=false;selected.value=[];notice.value="提炼完成，重点已同步到章节树";emit("applied");}
  catch(e){error.value=message(e);raw.value=true;} finally{busy.value=false;}
}
function switchMode(){raw.value=!raw.value;selected.value=[];notice.value="";}
async function apply() {
  if(!data.value||!selected.value.length)return;
  busy.value=true;error.value="";
  try {
    const count=await request<number>(path+"/apply","POST",{snapshot:data.value.snapshot,refined:!raw.value,keys:selected.value});
    notice.value=count?"已加入 "+count+" 条重点":"选中的重点已在清单中";
    selected.value=[]; emit("applied");
    const previous=raw.value;await load();if(data.value.cached)raw.value=previous;
  } catch(e){
    error.value=message(e);
    if(e instanceof ApiError && e.status===409) {try{await load();}catch(reload){error.value=message(reload);}}
  } finally{busy.value=false;}
}
</script>
<template>
  <section class="review-picker" aria-label="从摘要提炼重点">
    <header><strong>{{ raw ? '摘要复习清单' : '本章推荐重点' }}</strong>
      <button type="button" class="text-button" :disabled="busy" @click="emit('close')">收起</button></header>
    <p v-if="busy" role="status">{{ data && data.total ? "正在提炼 "+data.completed+" / "+data.total+" 组材料…" : "正在读取…" }}</p>
    <p v-if="error" role="alert" class="error">{{ error }} <button v-if="!data" @click="open">重试</button></p>
    <template v-if="data">
      <p v-if="data.updated" class="muted">可根据当前课件和摘要补充重点。</p>
      <p v-if="ready < data.materials.length || !data.materials.length">本次可用摘要 {{ ready }} / {{ data.materials.length }} 份
        <template v-for="m in data.materials" :key="m.id"><RouterLink v-if="!m.ready" :to="{path:'/materials/'+m.id+'/summary',query:{from:'chapters',returnChapter:chapter}}">{{ m.name }} · 去生成摘要</RouterLink></template>
        <RouterLink v-if="!data.materials.length" :to="{query:{tab:'materials'}}">去上传课件</RouterLink>
      </p>
      <div v-if="ready" class="controls">
        <button v-if="!data.cached" class="button secondary" :disabled="busy" @click="generate">用 DeepSeek 提炼并加入</button>
        <button v-else class="text-button" :disabled="busy" @click="switchMode">{{ raw ? '查看章节重点' : '查看原始清单' }}</button>
        <span class="muted">{{ items?.length ?? 0 }} 条</span>
      </div>
      <p v-if="ready && !items?.length && raw" class="muted">当前摘要没有复习清单，可从正文提炼。</p>
      <div class="choices">
        <div v-for="item in items" :key="item.key" class="choice">
          <label v-if="raw"><input type="checkbox" v-model="selected" :value="item.key" :disabled="busy || item.added" /> {{ item.text }}</label>
          <span v-else>{{ item.text }}</span>
          <span v-if="item.added" class="muted">已加入</span>
          <small v-else-if="item.similar">相近重点：{{ item.similar }}</small>
          <details><summary>查看依据</summary>
            <div v-for="(src,index) in item.sources" :key="index" class="source">
              <RouterLink :to="{path:'/materials/'+src.material+'/summary',query:{version:src.version,from:'chapters',returnChapter:chapter}}">{{ src.name }} · 摘要 v{{src.number}}</RouterLink>
              <p>{{src.text}}</p><RouterLink v-for="page in src.pages" :key="page" :to="{path:'/materials/'+src.material+'/read',query:{page,from:'chapters'}}">第 {{page}} 页 ↗ </RouterLink>
            </div>
          </details>
        </div>
      </div>
      <footer v-if="raw && items?.length"><button class="button primary" :disabled="busy || !selected.length" @click="apply">加入选中的重点{{selected.length?'（'+selected.length+'）':''}}</button></footer>
    </template>
    <p v-if="notice" role="status">{{notice}}</p>
  </section>
</template>
<style scoped>
.review-picker{margin:.6rem 0;padding:1rem;border:1px solid var(--line);border-radius:.6rem;background:white}
header,.controls,footer{display:flex;align-items:center;gap:.8rem}
header{justify-content:space-between}.controls,footer{padding:.65rem 0}
.choices{max-height:26rem;overflow:auto}.choice{border-top:1px solid var(--line);padding:.6rem 0;overflow-wrap:anywhere}
.choice label{cursor:pointer}.choice small,.choice details{display:block;margin:.2rem 0 0 1.5rem}
.choice summary{cursor:pointer;color:var(--accent)}.source{padding:.5rem}.source p{white-space:pre-line;margin:.35rem 0}
.review-picker>p a{display:block}
</style>
