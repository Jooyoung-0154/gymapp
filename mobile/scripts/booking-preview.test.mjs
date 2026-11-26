// [목적] 화면에서 실제 사용하는 횟수·취소 경계·수업 종료 시각을 검증합니다. 삭제한 예시 예약 엔진은 시험하지 않습니다.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {availableCredits,heldCredits,cancellationKind,canChange,endTime} from '../src/utils/bookingPreview.ts';
test('server credit totals override local estimates',()=>{
 const state={bookings:[],remaining:5,held:2,available:3};assert.equal(heldCredits(state),2);assert.equal(availableCredits(state),3);
});
test('exact 24 hour boundary and late cancellation match the server rules',()=>{
 const booking={id:'1',date:'2027-01-02',time:'12:00',status:'scheduled'};
 assert.equal(canChange(booking,'2027-01-01T12:00:00+09:00'),true);assert.equal(cancellationKind(booking,'2027-01-01T12:00:00.001+09:00'),'late');assert.equal(cancellationKind(booking,'2027-01-02T12:00:00+09:00'),'unavailable');
});
test('lesson end time supports half-hour, hour and midnight',()=>{
 assert.equal(endTime('09:30',30),'10:00');assert.equal(endTime('09:30',60),'10:30');assert.equal(endTime('23:30',30),'00:00');
});
