import {createAssignmentLoader} from '../utils/assignmentLoader';
import { filterPeople, personPhone } from '../utils/personSearch';
import { useCallback, useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Alert, Platform, Pressable, ScrollView, Text, TextInput, View } from 'react-native';
import { authApi,apiBaseUrl } from '../api/client';
import {ApiError} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
import {canReleasePtGrant,configurePtGrantStorage,readPtGrant,beginPtGrant,markPtGrantUncertain,finishPtGrant,type PtGrantAttempt,type PtGrantBody} from '../utils/pendingPtGrant';
import type { PtSettings, TrainerAssignment } from '../api/authApi';
import { TrainerScheduleEditor } from '../components/TrainerScheduleEditor';
import { memberStyles as ui } from '../components/memberStyles';
import { colors, fonts } from '../theme/warmWellness';
import { useDebouncedAdminSearch } from '../hooks/useDebouncedAdminSearch';
import {useSearchParams} from '../navigation/router';
import {ptGrantStorage} from '../utils/ptGrantStorage';
configurePtGrantStorage(ptGrantStorage);

// 대상: AdminPtScreen()
// 회원 검색·현재 담당 조회·트레이너 변경·PT 등록·시간표 편집을 연결합니다.
export function AdminPtScreen() {
  const [params]=useSearchParams();
  const initialMemberQuery=params.get('q')??'';
  const [settings, setSettings] = useState<PtSettings | null>(null);
  const [mode, setMode] = useState<'pass' | 'trainer' | 'slot'>('pass');
  const [member, setMember] = useState(''), [trainer, setTrainer] = useState(''), [account, setAccount] = useState('');
  const [credits, setCredits] = useState('');
  const [assignment,setAssignment]=useState<TrainerAssignment|null>(null),[assignmentLoading,setAssignmentLoading]=useState(false);
  const [searchVersion, setSearchVersion] = useState(0);
  const [busy, setBusy] = useState(false), [message, setMessage] = useState(''), [error, setError] = useState('');
  const {account:operatorAccount,expireSession}=useAuth();
  const grantOwner=apiBaseUrl+':'+(operatorAccount?.accountId??'');
  const [attempt,setAttempt]=useState<PtGrantAttempt|null>(null),[storageReady,setStorageReady]=useState(false),[storageError,setStorageError]=useState('');
  const mounted=useRef(false),memberRef=useRef(member),settingsRun=useRef(0),commandBusy=useRef(false);
  memberRef.current=member;
  const assignmentLoader=useRef<ReturnType<typeof createAssignmentLoader>|null>(null);
  if(!assignmentLoader.current)assignmentLoader.current=createAssignmentLoader({fetch:id=>authApi.trainerAssignment(id),isCurrent:id=>mounted.current&&memberRef.current===id,data:setAssignment,loading:setAssignmentLoading,error:e=>setError(e instanceof Error?e.message:'담당 정보를 불러오지 못했습니다.')});
  useEffect(()=>{mounted.current=true;return()=>{mounted.current=false;assignmentLoader.current?.invalidate();++settingsRun.current;};},[]);
  useEffect(()=>{setStorageReady(false);setStorageError('');try{setAttempt(readPtGrant(grantOwner));setStorageReady(true);}catch(e){setStorageError(e instanceof Error?e.message:'이전 PT 등록 정보를 확인할 수 없습니다.');}},[grantOwner]);
  // 대상: loadAssignment()
  // [처리 흐름] 회원 선택·새로고침·등록 후 조회가 동일한 세대와 현재 회원 검사로 결과를 반영합니다.
  async function loadAssignment(target:string){await assignmentLoader.current!.load(target);}
  async function refresh(){
    const run=++settingsRun.current;
    try{const value=await authApi.ptSettings();if(!mounted.current||run!==settingsRun.current)return;setSettings(value);setError('');await loadAssignment(memberRef.current);}
    catch(e){if(mounted.current&&run===settingsRun.current)setError(e instanceof Error?e.message:'목록을 불러오지 못했습니다.');}
  }
  useEffect(()=>{void refresh();},[]);
  useEffect(()=>{setTrainer('');setAssignment(null);setMessage('');setError('');void loadAssignment(member);return()=>{assignmentLoader.current?.invalidate();};},[member]);
  async function assign(){
    if(commandBusy.current||attempt||!storageReady||!member||!trainer||!assignment||assignmentLoading)return;
    commandBusy.current=true;setBusy(true);setError('');setMessage('');
    try{await authApi.assignTrainer(member,trainer,assignment.assignmentId);await loadAssignment(memberRef.current);if(mounted.current)setMessage('담당 트레이너를 연결했습니다. 기존 예약·수업 기록은 원래 트레이너에게 유지됩니다.');}
    catch(e){if(mounted.current)setError(e instanceof Error?e.message:'담당 트레이너를 변경하지 못했습니다.');}
    finally{commandBusy.current=false;if(mounted.current)setBusy(false);}
  }
  // 대상: registerPass()
  // [기능] 결과가 불명확하면 입력을 잠그고 보관한 내용·키만 재전송합니다. 확인 없이 새 충전을 만들지 않습니다.
  async function registerPass(body?:PtGrantBody){
    if(commandBusy.current||!storageReady)return;
    commandBusy.current=true;setBusy(true);setError('');setMessage('');let current:PtGrantAttempt|null=null;let fresh=false;
    try{
      fresh=!!body&&!readPtGrant(grantOwner);
      current=body?beginPtGrant(grantOwner,body):readPtGrant(grantOwner);
      if(!current)throw new Error('확인할 등록 요청이 없습니다.');
      setAttempt(current);
      await authApi.addPtPass(current.body,current.key);
      finishPtGrant(grantOwner,current.key);
      if(!mounted.current)return;
      setAttempt(null);setCredits('');setSearchVersion(value=>value+1);
      const notice=`${current.body.credits}회 등록했습니다.`;setMessage(notice);
      await loadAssignment(memberRef.current);
      if(mounted.current){if(Platform.OS==='web')globalThis.alert(notice);else Alert.alert('PT 등록 완료',notice);}
    }catch(e){
      if(current){
        // 최초 요청의 명확한 4xx만 새 입력을 허용합니다. 이전 응답이 불명확했다면 401/409도 확인 완료가 아닙니다.
        const rejected=canReleasePtGrant(fresh,e);
        try{if(rejected){finishPtGrant(grantOwner,current.key);if(mounted.current)setAttempt(null);}else{const retained=markPtGrantUncertain(grantOwner,current.key);if(mounted.current)setAttempt(retained);}}
        catch{if(mounted.current){setAttempt({...current,uncertain:true});setStorageError('PT 등록 결과를 보관하지 못했습니다. 등록 내역을 확인하십시오.');setStorageReady(false);}}
      }
      if(e instanceof ApiError&&e.status===401)expireSession();
      if(mounted.current)setError(e instanceof Error?e.message:'PT 등록 결과를 확인하지 못했습니다.');
    }finally{commandBusy.current=false;if(mounted.current)setBusy(false);}
  }
  async function save(){
    if(commandBusy.current||attempt||!storageReady)return;
    if(mode==='pass'){
      if(!member||!trainer){setError('회원과 담당 트레이너를 선택하십시오.');return;}
      if(assignmentLoading||!assignment){setError('현재 담당 정보를 먼저 확인하십시오.');return;}
      const value=Number(credits);if(!Number.isInteger(value)||value<1||value>1000){setError('PT 횟수는 1~1000회로 입력하십시오.');return;}
      await registerPass({accountId:member,trainerId:trainer,credits:value});return;
    }
    if(mode!=='trainer')return;
    commandBusy.current=true;setBusy(true);setError('');setMessage('');
    try{if(!account)throw new Error('트레이너로 등록할 계정을 선택하십시오.');await authApi.addTrainer(account);setMessage('트레이너로 등록했습니다.');setAccount('');await refresh();}
    catch(e){if(mounted.current)setError(e instanceof Error?e.message:'트레이너를 등록하지 못했습니다.');}
    finally{commandBusy.current=false;if(mounted.current)setBusy(false);}
  }
  const locked=busy||!!attempt||!storageReady;
  function choices(label: string, values: Person[], selected: string, select: (value: string) => void) {
    return <PersonPicker key={label} label={label} values={values} selected={selected} onSelect={select} disabled={locked} refreshVersion={searchVersion} initialQuery={label === 'PT 이용 회원' ? initialMemberQuery : ''} searchKind={label === 'PT 이용 회원' ? 'member' : label === '트레이너로 등록할 계정' ? 'account' : undefined} />;
  }
  return <ScrollView contentContainerStyle={{padding:22,gap:32,paddingBottom:32}} keyboardShouldPersistTaps="handled">
    <Text accessibilityRole="header" style={ui.title}>PT 이용권·시간표</Text>
    <View style={[ui.row,{flexWrap:'wrap',justifyContent:'flex-start',gap:8}]}>{([{key:'pass',label:'PT 이용권 등록'},{key:'trainer',label:'트레이너 등록'},{key:'slot',label:'시간표 설정'}] as const).map(item=><Pressable key={item.key} accessibilityRole="button" accessibilityState={{selected:mode===item.key}} disabled={locked} onPress={()=>{setMode(item.key);setMessage('');setError('');}} style={[ui.secondary,{borderColor:colors.readableMuted},mode===item.key&&{borderColor:colors.primary,backgroundColor:colors.congestion}]}><Text style={ui.secondaryText}>{item.label}</Text></Pressable>)}</View>
    {!settings && !error && <ActivityIndicator color={colors.primary} />}
    {mode==='trainer' && choices('트레이너로 등록할 계정',settings?.accounts??[],account,setAccount)}
    {mode==='pass' && choices('PT 이용 회원',[],member,setMember)}
    {mode!=='trainer' && choices('담당 트레이너',settings?.trainers??[],trainer,setTrainer)}
    {mode==='pass' && !!member && <View style={ui.card}><Text style={ui.title}>현재 담당 트레이너 · {assignmentLoading?'조회 중':assignment?.trainerName??'조회 필요'}</Text><Pressable accessibilityRole="button" disabled={locked||assignmentLoading||!assignment||!trainer} onPress={()=>void assign()} style={[ui.secondary,(locked||assignmentLoading||!assignment||!trainer)&&ui.disabled]}><Text style={ui.secondaryText}>담당 트레이너 연결·변경</Text></Pressable></View>}
    {mode==='pass' && <View style={ui.card}><Text style={ui.title}>PT 등록 횟수</Text><Text style={ui.caption}>PT 사용 기간은 회원에게 직접 안내해 주세요. 시스템에서는 횟수만 관리해요.</Text><TextInput accessibilityLabel="PT 등록 횟수" placeholder="등록 횟수" keyboardType="number-pad" value={credits} onChangeText={setCredits} editable={!locked} style={[ui.secondary,ui.body,{padding:12}]}/></View>}
    {mode==='slot' && <TrainerScheduleEditor trainerId={trainer} onBusyChange={value=>{commandBusy.current=value;setBusy(value);}} />}
    {!!attempt&&<View style={ui.info}><Text style={ui.body}>PT {attempt.body.credits}회 등록 결과를 확인해야 합니다. 확인 전에는 다른 등록을 할 수 없습니다.</Text><Pressable accessibilityRole="button" disabled={busy||!storageReady} onPress={()=>void registerPass()} style={[ui.secondary,(busy||!storageReady)&&ui.disabled]}><Text style={ui.secondaryText}>동일 등록 결과 다시 확인</Text></Pressable></View>}
    {!!storageError&&<Text accessibilityRole="alert" style={ui.link}>{storageError}</Text>}
    {!!error && <Text accessibilityRole="alert" style={ui.link}>{error}</Text>}{!!message && <Text accessibilityLiveRegion="polite" style={ui.body}>{message}</Text>}
    {mode!=='slot' && <Pressable accessibilityRole="button" disabled={locked||!settings||!storageReady} onPress={()=>void save()} style={[ui.button,(locked||!settings||!storageReady)&&ui.disabled]}><Text style={ui.buttonText}>{busy?'처리 중…':mode==='trainer'?'트레이너 등록':mode==='pass'?'PT 이용권 등록':'시간표 저장'}</Text></Pressable>}
    <Pressable accessibilityRole="button" disabled={busy} onPress={()=>void refresh()} style={ui.secondary}><Text style={ui.secondaryText}>목록 새로고침</Text></Pressable>
  </ScrollView>;
}


type Person = { id: string; name: string; phone?: string; ptRemaining?: number };
function PersonPicker({ label, values, selected, onSelect, disabled, searchKind, refreshVersion, initialQuery }: { label: string; values: Person[]; selected: string; onSelect: (id: string) => void; disabled: boolean; searchKind?: 'member' | 'account'; refreshVersion: number; initialQuery: string }) {
  const [query, setQuery] = useState(initialQuery);
  useEffect(()=>{setQuery(initialQuery);},[initialQuery]);
  const search = useCallback((keyword: string, signal: AbortSignal) =>
    authApi.searchPtPeople(searchKind!, keyword, signal), [searchKind]);
  const { data, searching, error: searchError } = useDebouncedAdminSearch(searchKind ? query : '', search, refreshVersion);
  const hasMore = data?.hasMore;
  const awaitingSearch = !!searchKind && !query.trim();
  const visible = searchKind ? data?.people ?? [] : filterPeople(values, query);
  return <View style={[ui.card, {minHeight: 292, gap: 18, paddingVertical: 28, backgroundColor: '#EBDCCB', borderWidth: 1, borderColor: '#C7AD94'}]}>
    <Text style={ui.title}>{label}</Text>
    {!!searchKind && <TextInput accessibilityLabel={`${label} 이름 또는 전화번호 검색`} placeholder="이름 또는 전화번호 검색" value={query} onChangeText={setQuery} editable={!disabled} autoCapitalize="none" autoCorrect={false} clearButtonMode="while-editing" style={[ui.secondary, ui.body, { paddingHorizontal: 14 }]} />}
    {searching && <ActivityIndicator accessibilityLabel="검색 중" color={colors.primary} />}
    {!!searchError && <Text accessibilityRole="alert" style={ui.link}>{searchError}</Text>}
    {!awaitingSearch && !searching && !searchError && <Text style={ui.caption}>{visible.length}명 표시{hasMore ? ' · 결과가 많아요. 검색어를 더 입력해 주세요.' : ''}</Text>}
    {!awaitingSearch && !searching && !searchError && !visible.length && <Text style={ui.caption}>{query.trim() ? '검색 결과가 없어요. 이름이나 전화번호를 다시 확인해 주세요.' : '선택할 항목이 없어요.'}</Text>}
    {!!visible.length && <View style={{flexDirection: 'row', flexWrap: 'wrap', gap: 14}}>
    {visible.map(value => <Pressable key={value.id} accessibilityRole="button" accessibilityLabel={`${value.name || '닉네임 설정 전'} ${personPhone(value.phone)}`} accessibilityState={{ selected: selected === value.id, disabled }} disabled={disabled} onPress={() => onSelect(value.id)} style={[ui.secondary, { width: 156, minHeight: 88, borderRadius: 12, borderWidth: 2, borderColor: '#A58C79', backgroundColor: '#F6EBDD', paddingHorizontal: 10, paddingVertical: 14, gap: 8, justifyContent: 'center' }, selected === value.id && { borderColor: colors.primary, backgroundColor: colors.congestion }]}>
      <Text numberOfLines={1} style={[ui.secondaryText, {fontSize: 14, color: colors.ink, fontFamily: fonts.bold}]}>{value.name || '닉네임 설정 전'}</Text>
      {!!value.phone && <Text numberOfLines={1} style={[ui.caption, {fontSize: 12, lineHeight: 20, color: colors.ink, fontFamily: fonts.medium}]}>{personPhone(value.phone)}</Text>}
      {searchKind === 'member' && <Text style={[ui.badge, {fontFamily: fonts.bold}]}>잔여 PT {value.ptRemaining ?? 0}회</Text>}
    </Pressable>)}
    </View>}
  </View>;
}
