import {test} from 'node:test';
import assert from 'node:assert/strict';
import {applyWorkingHours, applyBulkSchedule, normalizeScheduleDay, scheduleForDate} from '../src/utils/trainerSchedule.ts';

const day=(weekday, off=false)=>({weekday,off,startsAt:'09:00',endsAt:'18:00',durationMinutes:weekday===1?30:60,breakEnabled:true,breakStartsAt:'12:00',breakEndsAt:'13:00'});
test('bulk hours apply to working days while preserving days off, breaks and lesson durations',()=>{
  const original=[day(1),day(2),day(7,true)];
  const updated=applyWorkingHours(original,'10:00','20:00');
  for(let i=0;i<2;i++) assert.deepEqual(updated[i],{...original[i],startsAt:'10:00',endsAt:'20:00'});
  assert.deepEqual(updated[2],original[2]);assert.equal(original[0].startsAt,'09:00');
});
test('newly enabled working days receive common hours and an all-off week stays off',()=>{
  const original=[day(1,true),day(2,true)];
  assert.deepEqual(applyWorkingHours(original,'10:00','20:00'),original);
  const enabled=original.map(d=>d.weekday===2?{...d,off:false}:d);
  const updated=applyWorkingHours(enabled,'10:00','20:00');
  assert.equal(updated[1].startsAt,'10:00');assert.equal(updated[1].endsAt,'20:00');assert.equal(updated[0].off,true);
});

test('bulk schedule copies lesson units and multiple breaks without aliasing weekdays',()=>{
  const common={...day(1),durationMinutes:30,breaks:[{startsAt:'12:00',endsAt:'13:00'},{startsAt:'15:00',endsAt:'15:30'}]};
  const updated=applyBulkSchedule([day(1),day(2),day(7,true)],common);
  assert.equal(updated[1].durationMinutes,30);assert.equal(updated[1].breaks.length,2);assert.equal(updated[2].off,true);
  updated[0].breaks[0].startsAt='11:30';assert.equal(updated[1].breaks[0].startsAt,'12:00');assert.equal(common.breaks[0].startsAt,'12:00');
});
test('legacy breaks normalize and calendar dates inherit the correct weekday',()=>{
  assert.deepEqual(normalizeScheduleDay(day(1)).breaks,[{startsAt:'12:00',endsAt:'13:00'}]);
  const week=Array.from({length:7},(_,index)=>day(index+1,index===6));
  assert.equal(scheduleForDate(week,'2026-11-29').weekday,7);assert.equal(scheduleForDate(week,'2026-11-29').off,true);
  assert.equal(scheduleForDate(week,'2026-11-30').weekday,1);
});
