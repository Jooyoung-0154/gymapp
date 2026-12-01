// [목적] 실제 경로 도우미와 웹/앱 라우터의 연결 계약을 확인합니다. 화면 픽셀/카메라 시험은 아닙니다.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createElement as h} from 'react';
import {renderToString} from 'react-dom/server';
import {matchRoutes} from 'react-router';
import {MemoryRouter,Routes,Route,Outlet,useSearchParams} from '../src/navigation/router.ts';
import {adminTabs,adminSections} from '../src/utils/adminNavigation.ts';
import {adminHomeRedirect,dashboardMembershipPath,dashboardPtPath} from '../src/utils/adminDashboardNavigation.ts';

test('operator landing preserves explicit member preview and the existing five tabs',()=>{
 assert.equal(adminHomeRedirect(true,''),'/admin');
 assert.equal(adminHomeRedirect(true,'?view=member'),null);
 assert.equal(adminHomeRedirect(true,'?view=other'),'/admin');
 assert.equal(adminHomeRedirect(false,''),null);
 assert.equal(adminTabs.length,5);
 assert.deepEqual(adminTabs.map(item=>item.key),['members','memberships','pt','pauses','settings']);
});

test('native administrator index opens overview without mounting another management screen',()=>{
 const html=renderToString(h(MemoryRouter,{initialEntries:['/admin']},h(Routes,null,
  h(Route,{path:'/admin',element:h('section',null,'ADMIN HEADER',h(Outlet))},
   h(Route,{index:true,element:'DASHBOARD OVERVIEW'}),
   ...adminSections.map(section=>h(Route,{key:section.key,path:section.segment,element:section.label}))))));
 assert.ok(html.includes('DASHBOARD OVERVIEW'));
 for(const section of adminSections)assert.equal(html.includes(section.label),false);
});

test('member-specific dashboard links reach existing web/native routes with identifiers intact',()=>{
 const routes=[{path:'/admin',children:adminSections.map(section=>({path:section.segment}))}];
 for(const [path,segment,param,value] of [[dashboardMembershipPath('42'),'memberships','member','42'],[dashboardPtPath('01012345678'),'pt','q','01012345678']]){
  assert.equal(matchRoutes(routes,path).at(-1).route.path,segment);
  function Selected(){return h('span',null,useSearchParams()[0].get(param));}
  const html=renderToString(h(MemoryRouter,{initialEntries:[path]},h(Routes,null,h(Route,{path:'/admin',element:h(Outlet)},h(Route,{path:segment,element:h(Selected)})))));
  assert.equal(html,`<span>${value}</span>`);
 }
 assert.equal(new URLSearchParams(dashboardPtPath('010+1234&5678').split('?')[1]).get('q'),'010+1234&5678');
});
