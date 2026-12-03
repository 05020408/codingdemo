<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { RouteLocationRaw } from "vue-router";
import { message, request } from "../api";
import AppIcon from "./AppIcon.vue";
const props = defineProps<{courseId?:string; practiceOnly?:boolean; draftOnly?:boolean; origin?:string; material?:string; focus?:string; revision?:number}>();
interface Activity {courseId:string;courseName:string;time:string}
interface Reading extends Activity {id:string;title:string;page:number;total:number}
interface Practice extends Activity {id:string;kind:string;book:string;origin:string;material:string;focus:string;completed:number;total:number;draftPage:number|null;worked:boolean}
interface Review extends Activity {count:number}
interface Resume {reading:Reading|null;practice:Practice|null;finished:Practice|null;review:Review|null}
interface Action {label:string;detail:string;to:RouteLocationRaw;time:number;course:string;icon:"file"|"outline"|"bookmark"}
const data=ref<Resume>(), error=ref("");
let generation=0;
async function load(){
  const run=++generation;
  data.value=undefined; error.value="";
  try {
    const endpoint = props.courseId ? "/api/courses/"+props.courseId+"/study-resume" : "/api/study-resume";
    const filters = new URLSearchParams();
    if (props.practiceOnly) {
      filters.set("bank", "true");
      filters.set("origin", props.origin || "");
      filters.set("material", props.material || "");
      filters.set("focus", props.focus || "");
    }
    if (props.draftOnly) filters.set("draftOnly", "true");
    const result = await request<Resume>(filters.size ? endpoint + "?" + filters : endpoint);
    if(run===generation)data.value=result;
  } catch(e){ if(run===generation)error.value=message(e); }
}
watch([()=>props.courseId,()=>props.revision,()=>props.origin,()=>props.material,()=>props.focus],load,{immediate:true});
function session(p:Practice,done=false):Action {
  const kind=p.kind==="SHORT" ? "简答" : "单选";
  return {label:done?"查看上次练习结果":"继续上次"+kind+"练习",icon:"outline",course:p.courseName,
    detail:done?kind+"练习":`已完成 ${p.completed} / ${p.total} 题`+(p.draftPage?` · 第 ${p.draftPage} 题有草稿`:""),
    time:done||p.worked?Date.parse(p.time):0,
    to:{path:`/courses/${p.courseId}/${p.kind==="SHORT"?"short-practices":"practices"}/${p.id}`,
      query:{resumeFrom:props.draftOnly?"progress":undefined,step:!done && p.draftPage ? String(p.draftPage) : undefined,book:p.book||undefined,qOrigin:p.origin||undefined,qMaterial:p.material||undefined,qFocus:p.focus||undefined}}};
}
const actions=computed(()=>{
  const d=data.value;
  if(!d)return [];
  if(props.draftOnly)return d.practice?.draftPage ? [session(d.practice)] : [];
  if(props.practiceOnly)return d.practice?[session(d.practice)]:[];
  const available:Action[]=[];
  if(d.reading){const r=d.reading;
    available.push({label:"继续阅读",detail:`${r.title} · 第 ${r.page} / ${r.total} 页`,course:r.courseName,
      time:Date.parse(r.time),icon:"file",to:{path:"/materials/"+r.id+"/read",query:{page:String(r.page)}}});}
  if(d.practice)available.push(session(d.practice));
  const review=d.review;
  if(review)available.push({label:`复习 ${review.count} 道错题`,course:review.courseName,detail:"待巩固",
    time:Math.max(Date.parse(review.time),d.finished?.courseId===review.courseId?Date.parse(d.finished.time):0),
    icon:"bookmark",to:{path:"/courses/"+review.courseId,query:{tab:"questions",book:"mistakes"}}});
  available.sort((a,b)=>b.time-a.time);
  if(d.finished)available.push(session(d.finished,true));
  return available.slice(0,props.courseId?2:1);
});
</script>
<template>
  <section v-if="actions[0]" class="study-resume" aria-label="继续学习">
    <AppIcon :name="actions[0].icon" :size="22"/>
    <div v-if="draftOnly" class="resume-detail"><strong>上次简答题有草稿</strong></div>
    <div v-else class="resume-detail"><strong>{{practiceOnly?'未完成的练习':courseId?'继续学习':actions[0].course}}</strong>
      <span>{{actions[0].detail}}</span></div>
    <RouterLink class="button primary" :to="actions[0].to">{{draftOnly ? "继续作答" : actions[0].label}} →</RouterLink>
    <RouterLink v-if="actions[1]" class="text-button" :to="actions[1].to">{{actions[1].label}}</RouterLink>
  </section>
  <p v-else-if="error" class="muted" role="status">续学记录暂时无法加载 <button class="text-button" :title="error" @click="load">重试</button></p>
</template>
<style scoped>
.study-resume {display:flex;align-items:center;flex-wrap:wrap;gap:.75rem 1rem;padding:1rem 1.25rem;margin:1rem 0;border:1px solid #cbded7;border-radius:10px;background:#f0f7f3;color:#245848}
.resume-detail {display:grid;gap:.2rem;flex:1 1 16rem;min-width:0}
.resume-detail span {overflow-wrap:anywhere;color:#405e53;font-size:.9rem}
</style>
