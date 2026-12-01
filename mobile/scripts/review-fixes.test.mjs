// [목적] 실제 화면이 사용하는 저장·재시도·조회 경합 로직을 제어한 실패 응답으로 확인합니다.
import {test,beforeEach} from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';
import {createAuthApi,ApiError} from '../src/api/authApi.ts';
import {saveAndRefreshBooking} from '../src/utils/bookingMutation.ts';
import {createAssignmentLoader} from '../src/utils/assignmentLoader.ts';
registerHooks({resolve(specifier,context,next){
 if(specifier==='expo-file-system')return {url:'test:filesystem',shortCircuit:true};
 try{return next(specifier,context);}catch(error){if(error.code==='ERR_MODULE_NOT_FOUND'&&specifier.startsWith('.')&&!/\.[a-z]+$/i.test(specifier))return next(specifier+'.ts',context);throw error;}
},load(url,context,next){if(url!=='test:filesystem')return next(url,context);return {format:'module',shortCircuit:true,source:`
 export const Paths={document:'app-documents'};
 export class Directory{constructor(...parts){this.uri=parts.map(p=>p.uri??p).join('/');}create(){}}
 export class File{constructor(...parts){this.uri=parts.map(p=>p.uri??p).join('/');}get exists(){return globalThis.__ptFiles.has(this.uri);}create(){globalThis.__ptFiles.set(this.uri,'');}textSync(){return globalThis.__ptFiles.get(this.uri);}writeSync(text){globalThis.__ptFiles.set(this.uri,text);}}
 `};}});
const {configurePtGrantStorage,readPtGrant,beginPtGrant,markPtGrantUncertain,finishPtGrant,canReleasePtGrant}=await import('../src/utils/pendingPtGrant.ts');
let records;
const body={accountId:'42',trainerId:'7',credits:10},owner='http://localhost:8080:9';
const driver=()=>({read:key=>records.get(key)??null,write:(key,value)=>records.set(key,value),remove:key=>records.delete(key)});
const response=data=>new Response(JSON.stringify({data}),{status:200,headers:{'Content-Type':'application/json'}});
beforeEach(()=>{records=new Map();configurePtGrantStorage(driver());});

test('lost PT response restores the same persisted body and API key; replay charges once',async()=>{
 let credits=0,lost=true;const receipts=new Map(),keys=[];
 const api=createAuthApi('http://localhost:8080',async(url,options)=>{
  if(url.endsWith('/csrf'))return response({token:'csrf',headerName:'X-XSRF-TOKEN'});
  const key=options.headers['Idempotency-Key'];keys.push(key);
  if(!receipts.has(key)){credits+=JSON.parse(options.body).credits;receipts.set(key,{passId:'99'});}
  if(lost){lost=false;throw new Error('TEST lost response after commit');}return response(receipts.get(key));
 });
 const first=beginPtGrant(owner,body);assert.equal(records.size,1);
 await assert.rejects(api.addPtPass(first.body,first.key));markPtGrantUncertain(owner,first.key);
 assert.throws(()=>beginPtGrant(owner,{...body,credits:20}),/이전 PT/);
 configurePtGrantStorage(driver());const restored=readPtGrant(owner);assert.deepEqual(restored,first);
 await api.addPtPass(restored.body,restored.key);assert.equal(credits,10);assert.deepEqual(keys,[first.key,first.key]);
 finishPtGrant(owner,restored.key);assert.equal(readPtGrant(owner),null);assert.notEqual(beginPtGrant(owner,body).key,first.key);
});
test('failed persistence sends no command and damaged records cannot create a fresh grant',async()=>{
 let sent=0;configurePtGrantStorage({read:()=>null,write:()=>{throw new Error('TEST storage unavailable');},remove:()=>{}});
 await assert.rejects(async()=>{beginPtGrant(owner,body);sent++;});assert.equal(sent,0);
 configurePtGrantStorage(driver());for(const corrupt of ['null','{}','broken-json']){records.set('gym.pt-grant.v1:'+owner,corrupt);assert.throws(()=>beginPtGrant(owner,body));}
});
test('different operators remain isolated and uncertain 401/409/500 never release the old request',()=>{
 const first=beginPtGrant(owner,body);beginPtGrant(owner+'-other',{...body,credits:3});
 finishPtGrant(owner+'-other',readPtGrant(owner+'-other').key);assert.equal(readPtGrant(owner).key,first.key);
 for(const code of [401,409,500])assert.equal(canReleasePtGrant(false,new ApiError(code,'TEST','TEST')),false);
 assert.equal(canReleasePtGrant(true,new ApiError(422,'TEST','TEST')),true);assert.equal(canReleasePtGrant(true,new Error('offline')),false);
});
test('web driver survives a fresh adapter and uses persistent local storage',async()=>{
 globalThis.window={localStorage:{getItem:key=>records.get(key)??null,setItem:(key,value)=>records.set(key,value),removeItem:key=>records.delete(key)}};
 try{const {ptGrantStorage}=await import('../src/utils/ptGrantStorage.web.ts');configurePtGrantStorage(ptGrantStorage);const first=beginPtGrant(owner,body);configurePtGrantStorage({...ptGrantStorage});assert.equal(readPtGrant(owner).key,first.key);finishPtGrant(owner,first.key);assert.equal(records.size,0);}
 finally{delete globalThis.window;}
});
test('native adapter serializes pending grants and restores them without JS record caching',async()=>{
 globalThis.__ptFiles=new Map();
 try{const {ptGrantStorage}=await import('../src/utils/ptGrantStorage.ts');configurePtGrantStorage(ptGrantStorage);const first=beginPtGrant(owner,body);configurePtGrantStorage({...ptGrantStorage});assert.equal(readPtGrant(owner).key,first.key);assert.equal(__ptFiles.size,1);assert.ok([...__ptFiles.keys()][0].endsWith('/pt-registration/pending.json'));finishPtGrant(owner,first.key);assert.equal(readPtGrant(owner),null);}
 finally{delete globalThis.__ptFiles;}
});
const deferred=()=>{let resolve,reject;const promise=new Promise((a,b)=>{resolve=a;reject=b;});return {promise,resolve,reject};};
test('late A assignment cannot overwrite B data or turn off the B loading state',async()=>{
 const a=deferred(),b=deferred(),events=[];let selected='A';
 const loader=createAssignmentLoader({fetch:id=>id==='A'?a.promise:b.promise,isCurrent:id=>id===selected,data:value=>events.push(['data',value]),loading:value=>events.push(['loading',value]),error:value=>events.push(['error',value])});
 const first=loader.load('A');selected='B';const second=loader.load('B');a.resolve({trainerName:'A'});await first;
 assert.deepEqual(events,[['loading',true],['loading',true]]);b.resolve({trainerName:'B'});await second;
 assert.deepEqual(events.slice(-2),[['data',{trainerName:'B'}],['loading',false]]);
});
test('old assignment errors and screen invalidation do not overwrite a current successful selection',async()=>{
 const a=deferred(),b=deferred(),events=[];let selected='A';
 const loader=createAssignmentLoader({fetch:id=>id==='A'?a.promise:b.promise,isCurrent:id=>id===selected,data:value=>events.push(value),loading:()=>{},error:()=>events.push('ERROR')});
 const first=loader.load('A');selected='B';const second=loader.load('B');b.resolve({trainerName:'B'});await second;a.reject(new Error('OLD A'));await first;assert.deepEqual(events,[{trainerName:'B'}]);
 const pending=deferred();const removed=createAssignmentLoader({fetch:()=>pending.promise,isCurrent:()=>true,data:()=>events.push('UNMOUNTED'),loading:()=>{},error:()=>{}});
 const work=removed.load('B');removed.invalidate();pending.resolve({});await work;assert.deepEqual(events,[{trainerName:'B'}]);
});
test('saved booking remains applied when the list query fails and recovery performs only another query',async()=>{
 let writes=0,queries=0,shown=null;const booking={id:'55',date:'2026-12-01',time:'10:00',status:'scheduled'};
 const refresh=async()=>{queries++;return queries>1;};
 const result=await saveAndRefreshBooking({save:async()=>{writes++;return {booking};},apply:value=>{shown=value;},refresh});
 assert.equal(result.ok,true);assert.equal(result.refreshed,false);assert.equal(shown.id,'55');assert.equal(await refresh(),true);assert.equal(writes,1);assert.equal(queries,2);
});
test('a thrown query failure still reports saved success, while a failed save never applies or queries',async()=>{
 let applied=0,queried=0;
 const saved=await saveAndRefreshBooking({save:async()=>({booking:{id:'55'}}),apply:()=>applied++,refresh:async()=>{queried++;throw new Error('GET failed');}});assert.equal(saved.refreshed,false);assert.equal(applied,1);
 await assert.rejects(saveAndRefreshBooking({save:async()=>{throw new Error('POST failed');},apply:()=>applied++,refresh:async()=>{queried++;return true;}}));assert.equal(applied,1);assert.equal(queried,1);
});
