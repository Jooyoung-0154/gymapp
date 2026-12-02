import { useEffect, useState, type ReactNode } from 'react';
import { Modal, Pressable, ScrollView, Text, View } from 'react-native';
import type { MemberSummary } from '../api/authApi';
import { useNavigate } from '../navigation/router';
import { useAdmin } from '../state/AdminContext';
import { selectAdminMembers, type AdminMemberSection } from '../utils/adminNavigation';
import { memberStyles as ui } from '../components/memberStyles';
import { colors } from '../theme/warmWellness';
import { authApi } from '../api/client';
import { loadMemberPages } from '../utils/memberPages';
import { useDebouncedAdminSearch } from './useDebouncedAdminSearch';

function searchMembers(query: string, signal: AbortSignal) {
  return loadMemberPages(before => authApi.members(before, query, signal));
}

// 대상: useMemberDeletion()
// 관리자 회원 필터·선택·개인정보 삭제 확인을 웹과 앱에서 공유합니다.
export function useMemberDeletion(section: AdminMemberSection, query: string) {
  const {members,busy,loading,error,deleteMembers}=useAdmin();
  const navigate=useNavigate();
  const pendingCount=selectAdminMembers(members,'approvals','').length;
  const [filter,setFilter]=useState<'all'|'approved'|'inactive'>('all');
  const inactiveOnly=filter==='inactive';
  const [selected,setSelected]=useState<string[]>([]);
  const [confirmation,setConfirmation]=useState<{targets: MemberSummary[]; inactive: boolean}|null>(null);
  const keyword = query.trim();
  const search = useDebouncedAdminSearch(query, searchMembers, members);
  const awaitingSearch=section==='members'&&filter==='all'&&!keyword;
  const source = keyword ? search.data ?? [] : members;
  const visible=awaitingSearch?[]:selectAdminMembers(source,section==='members'&&filter==='approved'?'memberships':section,'').filter(member=>section!=='members'||!inactiveOnly||member.inactiveYear);
  const eligible=visible.filter(member=>!member.deletionBlockedReason);
  useEffect(()=>{setSelected([]);},[query,filter]);
  useEffect(()=>{setSelected(previous=>previous.filter(id=>members.some(member=>member.accountId===id&&!member.deletionBlockedReason)));},[members]);
  function open(targets: MemberSummary[], inactive: boolean) {if(!busy&&targets.length)setConfirmation({targets, inactive});}
  async function confirm() {if(!confirmation||busy)return;if(await deleteMembers(confirmation.targets,confirmation.inactive)){setConfirmation(null);setSelected([]);}}
  const tools=section==='members'?<View style={{gap:12}}>
    <View style={{flexDirection:'row',flexWrap:'wrap',gap:8}}>{([{value:'approved',label:`승인 완료 (${loading?'—':selectAdminMembers(members,'memberships','').length})`},{value:'all',label:`전체 회원 (${loading?'—':members.length})`},{value:'pending',label:`승인 대기 (${loading?'—':pendingCount})`},{value:'inactive',label:`1년 이상 미등록 (${loading?'—':members.filter(member=>member.inactiveYear).length})`}] as const).map(item=><Pressable key={item.value} accessibilityRole="button" accessibilityState={{selected:filter===item.value}} disabled={busy} onPress={()=>{if(item.value==='pending')navigate('/admin/approvals');else setFilter(item.value);}} style={[ui.secondary,{borderColor:filter===item.value?colors.primary:colors.border,backgroundColor:filter===item.value?colors.congestion:colors.card}]}><Text style={ui.secondaryText}>{item.label}</Text></Pressable>)}</View>
    {inactiveOnly&&<><Text style={ui.caption}>시설 이용권 만료 후 1년 경과 · 이용권 이력이 없으면 가입 후 1년</Text><View style={{flexDirection:'row',flexWrap:'wrap',gap:8}}><Pressable accessibilityRole="button" disabled={busy||!eligible.length} onPress={()=>setSelected(eligible.slice(0,100).map(member=>member.accountId))} style={[ui.secondary,(busy||!eligible.length)&&ui.disabled]}><Text style={ui.secondaryText}>삭제 가능 회원 선택 (최대 100명)</Text></Pressable><Pressable accessibilityRole="button" disabled={busy||!selected.length} onPress={()=>setSelected([])} style={ui.secondary}><Text style={ui.secondaryText}>선택 해제</Text></Pressable><Pressable accessibilityRole="button" disabled={busy||!selected.length} onPress={()=>open(visible.filter(member=>selected.includes(member.accountId)),true)} style={[ui.button,{backgroundColor:'#C62828'},(busy||!selected.length)&&ui.disabled]}><Text style={ui.buttonText}>선택 {selected.length}명 일괄 삭제</Text></Pressable></View></>}
  </View>:section==='approvals'?<Pressable accessibilityRole="button" disabled={busy} onPress={()=>navigate('/admin/members')} style={[ui.secondary,{alignSelf:'flex-start'}]}><Text style={ui.secondaryText}>전체 회원으로 돌아가기</Text></Pressable>:null;
  function actions(member: MemberSummary, leading?: ReactNode) {
    if(section!=='members')return leading??null;
    const blocked=!!member.deletionBlockedReason;
    return <View style={{gap:8,alignItems:'flex-start'}}>
      <View style={{flexDirection:'row',alignItems:'center',gap:8}}>
        {inactiveOnly&&<Pressable accessibilityRole="checkbox" accessibilityLabel={`${member.name||member.phone} 삭제 대상 선택`} accessibilityState={{checked:selected.includes(member.accountId),disabled:busy||blocked}} disabled={busy||blocked} onPress={()=>setSelected(previous=>previous.includes(member.accountId)?previous.filter(id=>id!==member.accountId):previous.length<100?[...previous,member.accountId]:previous)} style={[ui.secondary,(busy||blocked)&&ui.disabled]}><Text style={ui.secondaryText}>{selected.includes(member.accountId)?'☑':'☐'}</Text></Pressable>}
        {leading}
        <Pressable accessibilityRole="button" accessibilityLabel={`${member.name||member.phone} 회원 삭제`} disabled={busy||blocked} onPress={()=>open([member],inactiveOnly)} style={[ui.secondary,{backgroundColor:colors.card,borderColor:'#C62828',borderRadius:6,minHeight:44,paddingVertical:10},(busy||blocked)&&ui.disabled]}><Text style={[ui.secondaryText,{color:'#C62828'}]}>삭제</Text></Pressable>
      </View>
      {!!member.deletionBlockedReason&&<Text style={[ui.caption,{maxWidth:280}]}>{member.deletionBlockedReason}</Text>}
    </View>;
  }
  function details(member: MemberSummary) {return section==='members'&&inactiveOnly?<Text style={ui.caption}>{member.membershipExpiresOn?`마지막 이용권 만료 ${member.membershipExpiresOn}`:`가입일 ${member.registeredOn||'확인 필요'}`}</Text>:null;}
  const modal=<Modal transparent animationType="fade" visible={!!confirmation} onRequestClose={()=>{if(!busy)setConfirmation(null);}}>
    <View style={{flex:1,justifyContent:'center',alignItems:'center',backgroundColor:colors.scrim,padding:24}}><View accessibilityViewIsModal style={[ui.card,{width:440,maxWidth:'100%',maxHeight:'90%',gap:16}]}>
      <Text style={[ui.title,{fontSize:18}]}>회원 {confirmation?.targets.length??0}명을 삭제할까요?</Text>
      <Text style={ui.body}>이름·전화번호와 로그인 정보를 삭제합니다. 복구할 수 없습니다. 기존 출석·이용 이력은 보존됩니다.</Text>
      <ScrollView style={{maxHeight:200}} contentContainerStyle={{gap:10}}>{confirmation?.targets.map(member=><View key={member.accountId}><Text style={ui.title}>{member.name||'닉네임 설정 전'}</Text><Text style={ui.caption}>{member.phone}</Text></View>)}</ScrollView>
      {!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}
      <Pressable accessibilityRole="button" disabled={busy} onPress={()=>void confirm()} style={[ui.button,{backgroundColor:'#C62828'},busy&&ui.disabled]}><Text style={ui.buttonText}>{busy?'삭제 중…':`${confirmation?.targets.length??0}명 개인정보 삭제`}</Text></Pressable>
      <Pressable accessibilityRole="button" disabled={busy} onPress={()=>setConfirmation(null)} style={ui.secondary}><Text style={ui.secondaryText}>취소</Text></Pressable>
    </View></View>
  </Modal>;
  return {visible,awaitingSearch,tools,actions,details,modal,searching:search.searching,searchError:search.error};
}
