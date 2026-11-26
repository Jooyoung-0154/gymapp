// [목적] 카메라가 반복 인식하거나 응답이 유실돼도 다른 회원 처리와 중복 등록이 생기지 않는지 검증합니다.
import test from 'node:test';
import assert from 'node:assert/strict';
import * as scanning from '../src/utils/qrCheckinSession.ts';

const token = 'gymqr:' + 'A'.repeat(43);
const otherToken = 'gymqr:' + 'B'.repeat(43);
const accepted = {accepted: true, memberName: '회원'};
const retryable = error => error.status === 0 || error.status >= 500;
const factory = send => scanning.createQrCheckinSession('device', send, () => 'same-command', retryable);

test('concurrent camera frames and the last completed QR produce only one request', async () => {
  let resolve, requests = 0;
  const session = factory(() => {requests++;return new Promise(done => {resolve = done;});});
  const first = session.scan(token);
  assert.equal((await session.scan(token)).kind, 'ignored');
  assert.equal((await session.scan(otherToken)).kind, 'ignored');
  resolve(accepted);
  assert.equal((await first).kind, 'accepted');
  assert.equal((await session.scan(token)).kind, 'ignored');
  assert.equal(requests, 1);
});

test('an unknown result locks the original QR and retry keeps the same device, token and key', async () => {
  const requests = [];
  const session = factory(async request => {requests.push({...request});if(requests.length === 1)throw {status: 0};return accepted;});
  assert.equal((await session.scan(token)).kind, 'uncertain');
  assert.equal((await session.scan(otherToken)).kind, 'blocked');
  assert.equal((await session.retry()).kind, 'accepted');
  assert.deepEqual(requests[0], {deviceId: 'device', qrToken: token, key: 'same-command'});
  assert.deepEqual(requests[1], requests[0]);
});

test('server failures keep the command for retry while business rejection allows a new member', async () => {
  let requests = 0;
  const session = factory(async () => {requests++;if(requests === 1)throw {status: 503};if(requests === 2)throw {status: 409};return accepted;});
  assert.equal((await session.scan(token)).kind, 'uncertain');
  assert.equal((await session.retry()).kind, 'rejected');
  assert.equal((await session.scan(otherToken)).kind, 'accepted');
});

test('unrelated QR and malformed data never reach the attendance API', async () => {
  let requests = 0;
  const session = factory(async () => {requests++;return accepted;});
  for(const value of ['https://example.com', '', 'gymqr:short', 'gymqr:' + 'A'.repeat(44)]) assert.equal((await session.scan(value)).kind, 'invalid');
  assert.equal(requests, 0);
  assert.equal((await session.retry()).kind, 'ignored');
});

test('a response without confirmed acceptance is never displayed as success', async () => {
  const session = factory(async () => ({accepted: false}));
  assert.equal((await session.scan(token)).kind, 'uncertain');
});
