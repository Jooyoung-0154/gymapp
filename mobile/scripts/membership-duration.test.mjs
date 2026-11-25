import {test} from 'node:test';
import assert from 'node:assert/strict';
import {membershipExpiry,membershipTotalDays} from '../src/utils/adminNavigation.ts';
test('duration presets include the first day and handle month and year boundaries',()=>{
  assert.equal(membershipExpiry('2026-12-01',30),'2026-12-30');
  assert.equal(membershipExpiry('2026-12-01',90),'2027-02-28');
  assert.equal(membershipExpiry('2026-12-01',180),'2027-05-29');
  assert.equal(membershipExpiry('2026-12-01','year'),'2027-11-30');
});
test('annual memberships handle leap years and reject invalid or out-of-range dates',()=>{
  assert.equal(membershipExpiry('2024-01-01','year'),'2024-12-31');
  assert.equal(membershipExpiry('2024-02-29','year'),'2025-02-28');
  assert.equal(membershipExpiry('',30),null);assert.equal(membershipExpiry('2026-02-30',30),null);
  assert.equal(membershipExpiry('2100-12-31','year'),null);
});

test('repeated shortcuts accumulate from the current expiry without losing inclusive days',()=>{
  let expiry=membershipExpiry('2026-12-01',30);
  expiry=membershipExpiry('2026-12-01',30,expiry);
  assert.equal(expiry,'2027-01-29');
  assert.equal(membershipExpiry('2026-12-01','year',expiry),'2028-01-29');
  assert.equal(membershipExpiry('2026-12-01',30,''),'2026-12-30');
  assert.equal(membershipExpiry('2026-12-01',30,'2026-11-30'),null);
});

test('registration total includes both dates and updates across accumulated durations and leap days',()=>{
  assert.equal(membershipTotalDays('2026-12-01','2026-12-30'),30);
  assert.equal(membershipTotalDays('2026-12-01','2027-01-29'),60);
  assert.equal(membershipTotalDays('2024-02-28','2024-03-01'),3);
  assert.equal(membershipTotalDays('2026-12-01','2026-12-01'),1);
  assert.equal(membershipTotalDays('',''),null);assert.equal(membershipTotalDays('2026-12-01','2026-11-30'),null);
});
