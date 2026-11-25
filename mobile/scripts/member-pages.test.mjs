import test from 'node:test';
import assert from 'node:assert/strict';
import { loadMemberPages } from '../src/utils/memberPages.ts';

test('a member older than the first 100 remains searchable after loading all pages', async () => {
  const member = id => ({ accountId: String(id), name: `member-${id}`, phone: '01000000000', status: 'ACTIVE', accountStatus: 'ACTIVE', version: 1 });
  const calls = [];
  const result = await loadMemberPages(async cursor => {
    calls.push(cursor);
    return cursor ? { items: [member(5)], nextCursor: '' } : { items: Array.from({length:100},(_,i)=>member(105-i)), nextCursor:'6' };
  });
  assert.deepEqual(calls,[undefined,'6']);
  assert.equal(result.length,101);
  assert.equal(result.find(row=>row.accountId==='5').name,'member-5');
});
test('a failed later page is reported instead of accepting an incomplete list', async () => {
  await assert.rejects(loadMemberPages(async cursor => {
    if(cursor) throw new Error('offline');
    return {items:[],nextCursor:'1'};
  }),/offline/);
});
test('repeated cursors cannot cause an infinite refresh', async () => {
  await assert.rejects(loadMemberPages(async()=>({items:[],nextCursor:'1'})),/다음 페이지/);
});
