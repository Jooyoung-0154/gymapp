import {test} from 'node:test';
import assert from 'node:assert/strict';
import {bulkFacilityHours,validFacilityHours,commonFacilityHours} from '../src/utils/facilityHours.ts';
test('common hours apply to all working days while weekly holidays stay closed',()=>{
  const hours=Array.from({length:7},(_,i)=>({weekday:i+1,closed:i>=5,opensAt:'08:00',closesAt:'17:00',overnight:false}));
  const changed=bulkFacilityHours(hours,{opensAt:'09:00',closesAt:'22:00',overnight:false});
  assert.equal(changed.length,7);assert.ok(changed.slice(0,5).every(day=>day.opensAt==='09:00'&&day.closesAt==='22:00'));
  assert.ok(changed.slice(5).every(day=>day.closed&&day.opensAt===''&&day.closesAt===''));
  assert.equal(hours[0].opensAt,'08:00');
});
test('common hours validate normal, overnight and 24-hour operation',()=>{
  assert.equal(validFacilityHours('09:00','22:00',false),true);assert.equal(validFacilityHours('22:00','02:00',true),true);
  assert.equal(validFacilityHours('00:00','00:00',true),true);assert.equal(validFacilityHours('22:00','02:00',false),false);
  assert.equal(validFacilityHours('09:00','22:00',true),false);assert.equal(validFacilityHours('24:00','22:00',false),false);
});

test('24-hour mode and overnight detection need no separate next-day checkbox',()=>{
  assert.deepEqual(commonFacilityHours('','',true),{opensAt:'00:00',closesAt:'00:00',overnight:true});
  assert.deepEqual(commonFacilityHours('22:00','02:00',false),{opensAt:'22:00',closesAt:'02:00',overnight:true});
  assert.equal(commonFacilityHours('09:00','22:00',false).overnight,false);
  const equal=commonFacilityHours('09:00','09:00',false);
  assert.equal(validFacilityHours(equal.opensAt,equal.closesAt,equal.overnight),false);
  const closed=bulkFacilityHours([{weekday:7,closed:true,opensAt:'',closesAt:'',overnight:false}],commonFacilityHours('','',true));
  assert.equal(closed[0].closed,true);assert.equal(closed[0].overnight,false);
});
