// [목적] auth-api.test.mjs 파일: 가짜 HTTP 전송 함수로 인증 API의 요청·응답·오류 처리를 확인하는 Node 테스트입니다.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createAuthApi, ApiError } from '../src/api/authApi.ts';
const json = (data, status = 200) => new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } });

test('real PT booking sends slot identity, booking version and the preserved retry key', async () => {
  const calls=[];
  const api=createAuthApi('http://localhost:8080',async(url,options)=>{
    calls.push({url,options});
    return url.endsWith('/csrf')?json({data:{token:'csrf',headerName:'X-XSRF-TOKEN'}}):json({data:{booking:{id:'42'}}});
  });
  const key='pt-stable-request-key-000001';
  await api.moveBooking('42','123',2,key);
  await api.moveBooking('42','123',2,key);
  const writes=calls.filter(c=>c.url.endsWith('/42/move'));
  assert.equal(writes.length,2);
  for(const call of writes){ assert.deepEqual(JSON.parse(call.options.body),{slotId:'123',version:2});assert.equal(call.options.headers['Idempotency-Key'],key);assert.equal(call.options.credentials,'include'); }
});

test('streak returns server progress and preserves failure instead of showing sample rewards', async () => {
  const summary = { streakDays: 0, daysUntilReward: 10, cumulativeRewardDays: 2, rewardedToday: true, status: 'ready', today: '2026-11-17' };
  const api = createAuthApi('http://localhost:8080', async (url, options) => {
    assert.equal(url, 'http://localhost:8080/api/v1/me/streak');
    assert.equal(options.method, 'GET');
    assert.equal(options.credentials, 'include');
    return json({data:summary});
  });
  assert.deepEqual(await api.streak(),summary);
  const failing = createAuthApi('http://localhost:8080', async () => json({error:{code:'UNAUTHENTICATED',message:'expired'}},401));
  await assert.rejects(failing.streak(),e => e instanceof ApiError && e.status === 401);
});

test('login sends cookie credentials, CSRF and a different command key each time', async () => {
  const calls = [];
  const api = createAuthApi('http://localhost:8080/', async (url, options) => {
    calls.push({ url, options });
    return url.endsWith('/csrf') ? json({ data: { token: 'test-csrf', headerName: 'X-XSRF-TOKEN' } }) : json({ data: {} });
  });
  await api.login('01000000000', 'test-password');
  await api.logout();
  assert.equal(calls.length, 4);
  for (const { options } of calls) assert.equal(options.credentials, 'include');
  assert.equal(calls[1].url, 'http://localhost:8080/api/v1/auth/login');
  assert.equal(calls[1].options.headers['X-XSRF-TOKEN'], 'test-csrf');
  assert.deepEqual(JSON.parse(calls[1].options.body), { phone: '01000000000', password: 'test-password' });
  const key = calls[1].options.headers['Idempotency-Key'];
  assert.ok(key.length >= 20 && key.length <= 100);
  assert.notEqual(key, calls[3].options.headers['Idempotency-Key']);
});
test('unauthorized me preserves server error and performs no login retry', async () => {
  let calls = 0;
  const api = createAuthApi('http://localhost:8080', async () => {
    calls++;
    return json({ error: { code: 'UNAUTHENTICATED', message: '다시 로그인해 주세요.' } }, 401);
  });
  await assert.rejects(api.me(), e => e instanceof ApiError && e.status === 401 && e.code === 'UNAUTHENTICATED');
  assert.equal(calls, 1);
});
test('failed CSRF request never submits password', async () => {
  const urls = [];
  const api = createAuthApi('http://localhost:8080', async url => { urls.push(url); throw new Error('offline'); });
  await assert.rejects(api.login('01000000000', 'secret'), e => e.code === 'CONNECTION_FAILED');
  assert.deepEqual(urls, ['http://localhost:8080/api/v1/auth/csrf']);
});
test('invalid server response becomes a connection error', async () => {
  const api = createAuthApi('http://localhost:8080', async () => new Response('<html>error</html>'));
  await assert.rejects(api.me(), e => e.code === 'CONNECTION_FAILED');
});

test('attendance requests the selected month with the existing cookie and no command', async () => {
  let called;
  const result = { month: '2026-11', attendanceDates: [], attendanceCount: 0, memberId: '42', today: '2026-11-15', earliestMonth: '2026-11' };
  const api = createAuthApi('http://localhost:8080', async (url, options) => { called = { url, options }; return json({ data: result }); });
  assert.deepEqual(await api.attendance('2026-11'), result);
  assert.equal(called.url, 'http://localhost:8080/api/v1/me/attendance?month=2026-11');
  assert.equal(called.options.credentials, 'include');
  assert.equal(called.options.method, 'GET');
  assert.equal(called.options.body, undefined);
});
test('attendance failure is reported rather than converted into empty history', async () => {
  const api = createAuthApi('http://localhost:8080', async () => json({ error: { code: 'SERVICE_UNAVAILABLE', message: '잠시 후 다시 시도해 주세요.' } }, 503));
  await assert.rejects(api.attendance('2026-11'), e => e.status === 503 && e.code === 'SERVICE_UNAVAILABLE');
});

// 가입·승인·닉네임 설정이 같은 API와 계정 상태로 연결되는지 검증합니다.
test('registration, approval, MFA and nickname use the common API', async () => {
  const commands = [];
  const api = createAuthApi('http://localhost:8080', async (url, options) => {
    if (url.endsWith('/csrf')) return json({ data: { token: 'csrf', headerName: 'X-XSRF-TOKEN' } });
    commands.push({ path: new URL(url).pathname, body: JSON.parse(options.body) });
    return json({ data: { approvalPending: true } });
  });
  assert.equal((await api.register('01000000000', 'TestPassword123')).approvalPending, true);
  await api.approve({ accountId: '42', version: 3 });
  await api.verifyMfa('challenge', '123456');
  await api.nickname('운동회원');
  assert.deepEqual(commands, [
    { path: '/api/v1/auth/register', body: { phone: '01000000000', password: 'TestPassword123' } },
    { path: '/api/v1/admin/accounts/42/status', body: { status: 'ACTIVE', expectedVersion: 3 } },
    { path: '/api/v1/auth/mfa/verify', body: { challengeId: 'challenge', totp: '123456' } },
    { path: '/api/v1/me/nickname', body: { nickname: '운동회원' } },
  ]);
});

test('common app routes members through nickname setup and retains operator separation', async () => {
  const { accountDestination } = await import('../src/utils/authDestination.ts');
  const account = { accountId: '42', name: '', phone: '01000000000', roles: ['MEMBER'], status: 'ACTIVE', nicknameRequired: true };
  assert.equal(accountDestination(null), 'login');
  assert.equal(accountDestination(account), 'nickname');
  assert.equal(accountDestination({ ...account, nicknameRequired: false, name: '운동회원' }), 'member');
  assert.equal(accountDestination({ ...account, roles: ['OPERATOR'] }), 'operator');
  assert.equal(accountDestination({ ...account, roles: ['OPERATOR', 'MEMBER'] }), 'operator');
  assert.equal(accountDestination({ ...account, roles: ['TRAINER'] }), 'trainer');
});


test('PT people search sends the target and encoded query to the backend', async () => {
  const calls=[];
  const result={people:[{id:'7',name:'홍길동',phone:'01012345678'}],hasMore:false};
  const api=createAuthApi('http://localhost:8080',async(url,options)=>{calls.push({url,options});return json({data:result});});
  assert.deepEqual(await api.searchPtPeople('member','홍 010-1234'),result);
  const url=new URL(calls[0].url);
  assert.equal(url.pathname,'/api/v1/admin/pt/people');
  assert.equal(url.searchParams.get('kind'),'member');assert.equal(url.searchParams.get('q'),'홍 010-1234');
  assert.equal(calls[0].options.credentials,'include');assert.equal(calls.length,1);
});


test('weekly trainer schedule uses the selected trainer and submits all weekday settings', async () => {
  const calls=[];const days=[{weekday:1,off:false,startsAt:'09:00',endsAt:'18:00',durationMinutes:30,breakEnabled:true,breakStartsAt:'12:00',breakEndsAt:'13:00'}];
  const api=createAuthApi('http://localhost:8080',async(url,options)=>{
    calls.push({url,options});return url.endsWith('/csrf') ? json({data:{token:'csrf',headerName:'X-XSRF-TOKEN'}}) : json({data:{days,published:10}});
  });
  await api.trainerSchedule('17');await api.saveTrainerSchedule('17',days);
  assert.equal(new URL(calls[0].url).searchParams.get('trainerId'),'17');
  const write=calls.find(call=>call.options.method==='POST');
  assert.deepEqual(JSON.parse(write.options.body),{trainerId:'17',days});
  assert.equal(write.options.credentials,'include');
});


test('date schedule APIs load monthly overrides and send a date-specific update or reset', async()=>{
  const calls=[];const api=createAuthApi('http://localhost:8080',async(url,options)=>{calls.push({url,options});return url.endsWith('/csrf')?json({data:{token:'csrf',headerName:'X-XSRF-TOKEN'}}):json({data:{overrides:[],published:1}});});
  const day={weekday:4,off:false,startsAt:'09:00',endsAt:'18:00',durationMinutes:30,breaks:[{startsAt:'12:00',endsAt:'13:00'},{startsAt:'15:00',endsAt:'15:30'}]};
  await api.trainerScheduleDates('17','2026-11');await api.saveTrainerScheduleDate('17','2026-11-26',day);await api.resetTrainerScheduleDate('17','2026-11-26');
  assert.equal(new URL(calls[0].url).searchParams.get('month'),'2026-11');
  const writes=calls.filter(call=>call.options.method==='POST');
  assert.deepEqual(JSON.parse(writes[0].options.body),{trainerId:'17',date:'2026-11-26',day});
  assert.deepEqual(JSON.parse(writes[1].options.body),{trainerId:'17',date:'2026-11-26',reset:true});
});


test('member holiday status is fetched from its authenticated endpoint',async()=>{
  const calls=[];const status={date:'2026-11-26',name:'TEST 시설',closed:true,configured:true,kind:'REGULAR',serverTime:'2026-11-25T15:30:00Z'};
  const api=createAuthApi('http://localhost:8080',async(url,options)=>{calls.push({url,options});return json({data:status});});
  assert.deepEqual(await api.facilityStatus(),status);assert.equal(new URL(calls[0].url).pathname,'/api/v1/me/facility-status');assert.equal(calls[0].options.credentials,'include');
});


test('member deletion sends reviewed identities and versions with explicit confirmation',async()=>{
  const calls=[];const api=createAuthApi('http://localhost:8080',async(url,options)=>{calls.push({url,options});return url.endsWith('/csrf')?json({data:{token:'csrf',headerName:'X-XSRF-TOKEN'}}):json({data:{deletedIds:['17'],deletedCount:1}});});
  await api.deleteMembers([{accountId:'17',version:2}],true,'member-delete-stable-key-123');
  const write=calls.find(call=>call.options.method==='POST');assert.equal(new URL(write.url).pathname,'/api/v1/admin/members/delete');assert.equal(write.options.headers['Idempotency-Key'],'member-delete-stable-key-123');
  assert.deepEqual(JSON.parse(write.options.body),{targets:[{accountId:'17',version:2}],inactiveOnly:true,confirmed:true});
});


test('pause requests and decisions preserve identity, version and the request retry key',async()=>{
  const calls=[];const api=createAuthApi('http://localhost:8080',async(url,options)=>{calls.push({url,options});return url.endsWith('/csrf')?json({data:{token:'csrf',headerName:'X-XSRF-TOKEN'}}):json({data:{id:'7'}});});
  await api.requestPause('2027-01-01','2027-01-30','pause-request-stable-key-123');
  await api.decidePause('7',1,'APPROVE','확인');await api.cancelPause('8',2);
  const writes=calls.filter(call=>call.options.method==='POST');
  assert.deepEqual(JSON.parse(writes[0].options.body),{from:'2027-01-01',until:'2027-01-30'});assert.equal(writes[0].options.headers['Idempotency-Key'],'pause-request-stable-key-123');
  assert.deepEqual(JSON.parse(writes[1].options.body),{version:1,decision:'APPROVE',reason:'확인'});
  assert.equal(new URL(writes[2].url).pathname,'/api/v1/me/pauses/8/cancel');
});


test('pause bulk approval submits reviewed versions without a processing reason',async()=>{
  const calls=[];const api=createAuthApi('http://localhost:8080',async(url,options)=>{calls.push({url,options});return url.endsWith('/csrf')?json({data:{token:'csrf',headerName:'X-XSRF-TOKEN'}}):json({data:{approvedCount:2}});});
  const targets=[{id:'1',version:1},{id:'2',version:3}];await api.approvePauses(targets,'pause-batch-stable-key-123');
  const write=calls.find(call=>call.options.method==='POST');assert.deepEqual(JSON.parse(write.options.body),{targets});assert.equal(write.options.headers['Idempotency-Key'],'pause-batch-stable-key-123');
  assert.equal(new URL(write.url).pathname,'/api/v1/admin/pauses/approve-batch');
});


test('pause rejection sends the reason for the member history',async()=>{
  const calls=[];const api=createAuthApi('http://localhost:8080',async(url,options)=>{calls.push({url,options});return url.endsWith('/csrf')?json({data:{token:'csrf',headerName:'X-XSRF-TOKEN'}}):json({data:{id:'7',status:'REJECTED'}});});
  await api.decidePause('7',3,'REJECT','기간을 다시 선택해 주세요.');
  const write=calls.find(call=>call.options.method==='POST');assert.deepEqual(JSON.parse(write.options.body),{version:3,decision:'REJECT',reason:'기간을 다시 선택해 주세요.'});
});


test('trainer journal and reassignment commands include ownership-safe identities and versions',async()=>{
 const calls=[];const api=createAuthApi('http://localhost:8080',async(url,options)=>{calls.push({url,options});return url.endsWith('/csrf')?json({data:{token:'csrf',headerName:'X-XSRF-TOKEN'}}):json({data:{version:1}});});
 await api.saveTrainerJournal('7','수업 내용',0,true,'trainer-journal-stable-key-123');await api.assignTrainer('9','3','12');
 const writes=calls.filter(call=>call.options.method==='POST');assert.deepEqual(JSON.parse(writes[0].options.body),{body:'수업 내용',version:0,attended:true});assert.equal(writes[0].options.headers['Idempotency-Key'],'trainer-journal-stable-key-123');assert.deepEqual(JSON.parse(writes[1].options.body),{accountId:'9',trainerId:'3',expectedAssignmentId:'12'});
});
