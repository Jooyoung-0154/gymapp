import test from 'node:test';
import assert from 'node:assert/strict';
import { filterPeople, personPhone } from '../src/utils/personSearch.ts';

const people = [
  {id:'1',name:'김하늘',phone:'01012345678'},
  {id:'2',name:'이준호',phone:'010-9876-5432'},
  {id:'3',name:'',phone:'01055554444'},
];
test('name and partial phone searches work across both phone formats',()=>{
  assert.deepEqual(filterPeople(people,' 하늘 ').map(p=>p.id),['1']);
  assert.deepEqual(filterPeople(people,'010-1234-5678').map(p=>p.id),['1']);
  assert.deepEqual(filterPeople(people,'010 9876 5432').map(p=>p.id),['2']);
  assert.deepEqual(filterPeople(people,'4444').map(p=>p.id),['3']);
});
test('empty and unmatched searches preserve clear selection results',()=>{
  assert.deepEqual(filterPeople(people,'  '),people);
  assert.deepEqual(filterPeople(people,'없는이름'),[]);
  assert.deepEqual(filterPeople(people,'준호999'),[]);
  assert.deepEqual(filterPeople([{name:'김하늘'}],'010'),[]);
});
test('phone labels use a readable format',()=>{
  assert.equal(personPhone('01012345678'),'010-1234-5678');
  assert.equal(personPhone(), '');
});
