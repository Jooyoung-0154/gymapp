import {useCallback,useEffect,useRef,useState} from 'react';
import {AppState,Platform} from 'react-native';
import {fetch as streamFetch} from 'expo/fetch';
import {authApi,apiBaseUrl} from '../api/client';
import {consumeNotificationStream,createInvalidationQueue,reconnectDelay} from '../utils/notificationStream';
import {ApiError,type Inbox} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
// 대상: useNotifications()
// 본인 알림함·미읽음 수와 읽음 상태를 서버와 동기화합니다.
export function useNotifications(active=true){
 const {account,expireSession}=useAuth();const [data,setData]=useState<Inbox|null>(null),[error,setError]=useState(''),[loading,setLoading]=useState(true);const run=useRef(0);
 const refresh=useCallback(async()=>{const current=++run.current;setLoading(true);try{const value=await authApi.notifications();if(current===run.current){setData(value);setError('');}}catch(e){if(current!==run.current)return;if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'알림을 불러오지 못했어요.');}finally{if(current===run.current)setLoading(false);}},[account?.accountId,expireSession]);
 // [처리 흐름] connected/changed 때만 목록을 조회합니다. 재연결 시 전체 최신 목록을 읽어 놓친 신호를 복구합니다.
 useEffect(()=>{
  setData(null);if(!active)return;
  const queue=createInvalidationQueue(refresh);let subscription:AbortController|null=null;
  let appActive=!AppState.currentState||AppState.currentState==='active';
  async function follow(controller:AbortController){
   let failures=0;
   while(!controller.signal.aborted){
    try{await consumeNotificationStream(apiBaseUrl+'/api/v1/me/notifications/stream',controller.signal,event=>{
     if(controller.signal.aborted)return;
     if(event==='auth-expired'){controller.abort();expireSession();}
     else if(event==='connected'||event==='changed'){failures=0;void queue.request();}
    },streamFetch);
    }catch(e){
     if(controller.signal.aborted)return;
     if(typeof e==='object'&&e!==null&&'status' in e&&e.status===401){controller.abort();expireSession();return;}
     setError('실시간 알림에 다시 연결하고 있어요.');
    }
    if(!controller.signal.aborted)await reconnectDelay(Math.min(30000,2000*2**Math.min(failures++,4)),controller.signal);
   }
  }
  function reconcile(){
   const visible=appActive&&(Platform.OS!=='web'||typeof document==='undefined'||document.visibilityState==='visible');
   if(!visible){subscription?.abort();subscription=null;run.current++;return;}
   if(subscription)return;
   subscription=new AbortController();void queue.request();void follow(subscription);
  }
  const listener=AppState.addEventListener('change',state=>{appActive=state==='active';reconcile();});
  if(Platform.OS==='web'&&typeof document!=='undefined')document.addEventListener('visibilitychange',reconcile);
  reconcile();
  return()=>{subscription?.abort();queue.stop();run.current++;listener.remove();if(Platform.OS==='web'&&typeof document!=='undefined')document.removeEventListener('visibilitychange',reconcile);};
 },[active,refresh,expireSession]);
 async function read(id:string){const current=run.current;try{await authApi.readNotification(id);if(current!==run.current)return;setData(value=>value?{...value,unread:Math.max(0,value.unread-(value.items.find(n=>n.id===id)?.read?0:1)),items:value.items.map(n=>n.id===id?{...n,read:true}:n)}:value);}catch(e){if(current!==run.current)return;if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'읽음 상태를 저장하지 못했어요.');}}
 async function more(){if(!data?.nextCursor||loading)return;const current=run.current;setLoading(true);try{const value=await authApi.notifications(data.nextCursor);if(current===run.current)setData(old=>old?{...value,items:[...new Map([...old.items,...value.items].map(n=>[n.id,n])).values()]}:value);}catch(e){if(current!==run.current)return;if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'알림을 불러오지 못했어요.');}finally{if(current===run.current)setLoading(false);}}
 return {data,error,loading,refresh,read,more};
}
