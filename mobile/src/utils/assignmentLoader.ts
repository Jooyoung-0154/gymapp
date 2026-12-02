import type {TrainerAssignment} from '../api/authApi';
// 대상: createAssignmentLoader()
// 담당 조회의 모든 호출 경로가 늦은 응답/이전 회원 결과를 버리도록 공통 처리합니다.
export function createAssignmentLoader(options:{fetch:(id:string)=>Promise<TrainerAssignment>;isCurrent:(id:string)=>boolean;data:(value:TrainerAssignment|null)=>void;loading:(value:boolean)=>void;error:(error:unknown)=>void}){
 let generation=0;
 return {
  invalidate(){++generation;},
  async load(id:string){
   const run=++generation,current=()=>run===generation&&options.isCurrent(id);
   if(!current())return;
   if(!id){options.data(null);options.loading(false);return;}
   options.loading(true);
   try{const value=await options.fetch(id);if(current())options.data(value);}
   catch(error){if(current()){options.data(null);options.error(error);}}
   finally{if(current())options.loading(false);}
  },
 };
}
