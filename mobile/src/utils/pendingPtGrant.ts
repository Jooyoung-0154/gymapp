// 대상: beginPtGrant(), markPtGrantUncertain(), finishPtGrant()
// 결과가 확인되지 않은 PT 등록은 동일 내용·동일 요청 키로만 재확인합니다.
import {ApiError,makeCommandKey} from '../api/authApi';
export type PtGrantBody={accountId:string;trainerId:string;credits:number};
export type PtGrantAttempt={key:string;body:PtGrantBody;uncertain:boolean};
export type PtGrantStorage={read:(key:string)=>string|null;write:(key:string,value:string)=>void;remove:(key:string)=>void};
let storage:PtGrantStorage|null=null;
export function configurePtGrantStorage(value:PtGrantStorage){storage=value;}
function store(){if(!storage)throw new Error('PT 등록 기록 저장소를 준비하지 못했습니다.');return storage;}
const storageKey=(owner:string)=>'gym.pt-grant.v1:'+owner;
// 대상: readPtGrant()
// [정의] 웹/앱의 영구 저장소에 요청 내용과 키를 보관하며 인증 비밀이나 회원 이름은 저장하지 않습니다.
export function readPtGrant(owner:string):PtGrantAttempt|null {
 if(!owner)throw new Error('로그인 계정을 확인하십시오.');
 const raw=store().read(storageKey(owner));
 if(raw===null)return null;
 const value=JSON.parse(raw);
 if(!value)throw new Error('이전 PT 등록 정보를 확인할 수 없습니다.');
 if(typeof value.key!=='string'||!/^[A-Za-z0-9_-]{20,100}$/.test(value.key)||typeof value.uncertain!=='boolean'||!value.body||typeof value.body.accountId!=='string'||typeof value.body.trainerId!=='string'||!/^\d+$/.test(value.body.accountId)||!/^\d+$/.test(value.body.trainerId)||!Number.isInteger(value.body.credits)||value.body.credits<1||value.body.credits>1000)throw new Error('이전 PT 등록 정보를 확인할 수 없습니다. 등록 내역을 확인하십시오.');
 return value;
}
function persist(owner:string,value:PtGrantAttempt){
 // 보관 실패 시 등록 요청을 보내지 않아 식별자 없는 재시도를 만들지 않습니다.
 store().write(storageKey(owner),JSON.stringify(value));
 return value;
}
export function beginPtGrant(owner:string,body:PtGrantBody):PtGrantAttempt {
 const current=readPtGrant(owner);
 if(current){if(current.body.accountId!==body.accountId||current.body.trainerId!==body.trainerId||current.body.credits!==body.credits)throw new Error('이전 PT 등록 결과부터 확인하십시오.');return current;}
 return persist(owner,{key:makeCommandKey(),body:{...body},uncertain:true});
}
export function markPtGrantUncertain(owner:string,key:string){const current=readPtGrant(owner);if(current?.key===key)return persist(owner,{...current,uncertain:true});return current;}
export function finishPtGrant(owner:string,key:string){
 const current=readPtGrant(owner);if(current?.key!==key)return;
 store().remove(storageKey(owner));
}

// 대상: canReleasePtGrant
// [기능] 이전 결과가 불명확한 재시도는 4xx만으로 해제하지 않습니다.
export const canReleasePtGrant=(fresh:boolean,error:unknown)=>fresh&&error instanceof ApiError&&error.status>=400&&error.status<500;
