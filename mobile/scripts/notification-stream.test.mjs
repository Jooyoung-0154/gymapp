// [목적] 분할 전송·한글·연결 오류·인증 실패가 알림 누락이나 잘못된 읽기로 이어지지 않도록 검증합니다.
import test from 'node:test';
import assert from 'node:assert/strict';
import {consumeNotificationStream,createInvalidationQueue,reconnectDelay} from '../src/utils/notificationStream.ts';
const enc=new TextEncoder();
const response=(chunks)=>new Response(new ReadableStream({start(c){chunks.forEach(x=>c.enqueue(x));c.close();}}),{headers:{'Content-Type':'text/event-stream;charset=UTF-8'}});
test('fragmented UTF8 and CRLF dispatch complete events only and comments are ignored',async()=>{
 const bytes=enc.encode(': heartbeat\r\nevent: connected\r\ndata: 한글\r\n\r\nevent: changed\ndata: {}\n\n');
 const seen=[];let request;
 await assert.rejects(()=>consumeNotificationStream('http://test/stream',new AbortController().signal,(event)=>seen.push(event),async(url,options)=>{request=options;return response([...bytes].map(b=>new Uint8Array([b])));}),/연결/);
 assert.deepEqual(seen,['connected','changed']);assert.equal(request.credentials,'include');assert.equal(request.headers.Accept,'text/event-stream');
});
test('unauthenticated streams report status before reading any event',async()=>{
 await assert.rejects(()=>consumeNotificationStream('http://test',new AbortController().signal,()=>assert.fail(),async()=>new Response('{}',{status:401})),e=>e.status===401);
});
test('unexpected content and oversized unfinished frames are rejected',async()=>{
 await assert.rejects(()=>consumeNotificationStream('http://test',new AbortController().signal,()=>assert.fail(),async()=>new Response('<html>')),/스트림/);
 await assert.rejects(()=>consumeNotificationStream('http://test',new AbortController().signal,()=>assert.fail(),async()=>response([enc.encode('x'.repeat(65537))])),/크기/);
});
test('aborted subscriptions never dispatch buffered events',async()=>{
 const abort=new AbortController();abort.abort();const seen=[];
 await consumeNotificationStream('http://test',abort.signal,e=>seen.push(e),async()=>response([enc.encode('event: changed\ndata: {}\n\n')]));assert.deepEqual(seen,[]);
});

test('events during an unfinished refresh cause one follow-up without overlapping requests',async()=>{
 let calls=0,done;const queue=createInvalidationQueue(async()=>{calls++;if(calls===1)await new Promise(resolve=>{done=resolve;});});
 const first=queue.request();await queue.request();await queue.request();assert.equal(calls,1);done();await first;assert.equal(calls,2);queue.stop();await queue.request();assert.equal(calls,2);
});
test('closing a screen cancels a pending reconnect wait',async()=>{
 const controller=new AbortController();const waiting=reconnectDelay(30000,controller.signal);controller.abort();await waiting;
});
