// 대상: consumeNotificationStream()
// 웹·네이티브 공통 SSE 전송을 읽고 분할된 UTF-8/줄바꿈을 완전한 사건으로 조립합니다.
export async function consumeNotificationStream(url:string,signal:AbortSignal,onEvent:(event:string)=>void,transport:typeof fetch=fetch):Promise<void>{
 if(signal.aborted)return;
 const controller=new AbortController();
 const abort=()=>controller.abort();signal.addEventListener('abort',abort,{once:true});
 let watchdog:ReturnType<typeof setTimeout>|undefined;
 const touch=()=>{clearTimeout(watchdog);watchdog=setTimeout(abort,45000);};
 let reader:ReadableStreamDefaultReader<Uint8Array>|undefined;
 try{
  touch();
  const response=await transport(url,{credentials:'include',headers:{Accept:'text/event-stream'},signal:controller.signal});
  if(!response.ok)throw Object.assign(new Error('실시간 알림 연결을 확인해 주세요.'),{status:response.status});
  if(!response.headers.get('content-type')?.includes('text/event-stream')||!response.body)throw new Error('알림 스트림을 열지 못했어요.');
  reader=response.body.getReader();const decoder=new TextDecoder();let buffer='',event='message',hasData=false,frameSize=0;
  // 대상: while (!signal.aborted)
  // 응답 조각을 줄 단위로 모아 빈 줄에서 이벤트를 확정합니다. heartbeat에는 data가 없어 새 알림 조회를 시작하지 않습니다.
  while(!signal.aborted){
   const chunk=await reader.read();if(chunk.done)throw new Error('실시간 알림 연결이 종료됐어요.');touch();buffer+=decoder.decode(chunk.value,{stream:true});
   if(buffer.length>65536)throw new Error('알림 스트림 크기를 초과했어요.');
   while(!signal.aborted){
    const separator=/\r\n|\r|\n/.exec(buffer);if(!separator||(separator[0]==='\r'&&separator.index===buffer.length-1))break;
    const line=buffer.slice(0,separator.index);buffer=buffer.slice(separator.index+separator[0].length);frameSize+=line.length;
    if(frameSize>65536)throw new Error('알림 스트림 크기를 초과했어요.');
    if(!line){if(hasData)onEvent(event);event='message';hasData=false;frameSize=0;}
    else if(line.startsWith('event:'))event=line.slice(6).replace(/^ /,'');
    else if(line.startsWith('data:'))hasData=true;
   }
  }
 }finally{clearTimeout(watchdog);signal.removeEventListener('abort',abort);controller.abort();await reader?.cancel().catch(()=>{});}
}
// 대상: createInvalidationQueue()
// [기능] 조회 중 도착한 새 사건은 다음 조회에 반영합니다. 같은 순간의 여러 사건은 합칩니다.
export function createInvalidationQueue(refresh:()=>Promise<void>){
 let stopped=false,busy=false,dirty=false;
 async function request(){dirty=true;if(busy||stopped)return;busy=true;try{while(dirty&&!stopped){dirty=false;await refresh();}}finally{busy=false;}}
 return {request,stop(){stopped=true;dirty=false;}};
}
// 대상: reconnectDelay()
// [기능] 연결 실패에만 재연결 대기 시간을 사용하며, 화면 이탈 시 대기도 즉시 취소합니다.
export function reconnectDelay(milliseconds:number,signal:AbortSignal){return new Promise<void>(resolve=>{
 if(signal.aborted){resolve();return;}
 const done=()=>{clearTimeout(timer);signal.removeEventListener('abort',done);resolve();};
 const timer=setTimeout(done,milliseconds);signal.addEventListener('abort',done,{once:true});
});}
