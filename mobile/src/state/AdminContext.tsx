import { loadMemberPages } from '../utils/memberPages';
import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { authApi } from '../api/client';
import { ApiError, makeCommandKey, type MemberSummary, type PauseRequest } from '../api/authApi';
import { useAuth } from './AuthContext';

type AdminData = {
  pendingPauseCount: number | null; updatePauseCount: (requests: PauseRequest[]) => void;
  members: MemberSummary[]; busy: boolean; loading: boolean; error: string; notice: string;
  refresh: () => Promise<void>; approve: (member: MemberSummary) => Promise<boolean>;
  reject: (member: MemberSummary) => Promise<boolean>;
  deleteMembers: (members: MemberSummary[], inactiveOnly: boolean) => Promise<boolean>;
  registerMembership: (member: MemberSummary, startsOn: string, expiresOn: string) => Promise<boolean>;
};
const AdminContext = createContext<AdminData | null>(null);
// 대상: AdminProvider()
// 관리자 기능별 페이지가 회원 목록과 작업 결과를 공유합니다. 운영자 경로 내부에서만 사용합니다.
export function AdminProvider({ children }: { children: ReactNode }) {
  const { expireSession } = useAuth();
  const [members, setMembers] = useState<MemberSummary[]>([]);
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const pending = useRef(false);
  const deletionKeys=useRef(new Map<string,string>());
  const mounted = useRef(true);
  const [pendingPauseCount,setPendingPauseCount]=useState<number|null>(null);
  const pauseGeneration=useRef(0);
  const updatePauseCount=useCallback((requests: PauseRequest[])=>{pauseGeneration.current++;if(mounted.current)setPendingPauseCount(requests.filter(item=>item.status==='REQUESTED').length);},[]);
  useEffect(()=>{
    let active=true;
    async function refreshCount(){
      const generation=++pauseGeneration.current;
      try{const result=await authApi.adminPauses();if(active&&mounted.current&&generation===pauseGeneration.current)setPendingPauseCount(result.requests.filter(item=>item.status==='REQUESTED').length);}
      catch(e){if(active&&e instanceof ApiError&&e.status===401)expireSession();}
    }
    void refreshCount();const timer=setInterval(()=>void refreshCount(),60000);
    return()=>{active=false;pauseGeneration.current++;clearInterval(timer);};
  },[expireSession]);
  async function run(action: () => Promise<void>): Promise<boolean> {
    if (pending.current) return false;
    pending.current = true; setBusy(true); setError(''); setNotice('');
    try { await action(); return true; }
    catch (e) {
      if (e instanceof ApiError && e.status === 401) expireSession();
      if (mounted.current) setError((e as Error).message);
      return false;
    } finally {
      pending.current = false;
      if (mounted.current) { setBusy(false); setLoading(false); }
    }
  }
  async function refresh() {
    await run(async () => { const members = await loadMemberPages(authApi.members); if (mounted.current) setMembers(members); });
  }
  useEffect(() => {
    mounted.current = true; void refresh();
    return () => { mounted.current = false; };
  }, []);
  async function decideRegistration(member: MemberSummary, approved: boolean) {
    return run(async () => {
      const result=await (approved ? authApi.approve(member) : authApi.reject(member));
      if (mounted.current) {
        setMembers(current => current.map(item => item.accountId === member.accountId ? { ...item, status:result.status, accountStatus:result.accountStatus, version:result.version } : item));
        setNotice(!approved?'가입 신청을 거절했습니다.':result.accountStatus==='ACTIVE'?'회원을 승인했습니다. 회원이 로그인하면 닉네임을 설정할 수 있습니다.':'회원을 승인했습니다. 활성화 코드로 계정을 활성화한 후 로그인할 수 있습니다.');
      }
    });
  }
  async function deleteMembers(targets: MemberSummary[], inactiveOnly: boolean) {
    const request=targets.map(member=>({accountId:member.accountId,version:member.version}));
    const identity=JSON.stringify({targets:request,inactiveOnly});
    const key=deletionKeys.current.get(identity)??makeCommandKey();deletionKeys.current.set(identity,key);
    return run(async () => {
      try {
        const result=await authApi.deleteMembers(request,inactiveOnly,key);deletionKeys.current.delete(identity);
        if(mounted.current){const deleted=new Set(result.deletedIds);setMembers(previous=>previous.filter(member=>!deleted.has(member.accountId)));setNotice(`${result.deletedCount}명의 회원 이름·전화번호를 삭제했습니다.`);}
      } catch(e) {if(e instanceof ApiError&&e.status!==0)deletionKeys.current.delete(identity);throw e;}
    });
  }
  async function registerMembership(member: MemberSummary, startsOn: string, expiresOn: string) {
    return run(async () => {
      await authApi.registerMembership(member.accountId, startsOn, expiresOn);
      if (mounted.current) setNotice(`${member.name || member.phone}님의 시설 이용권을 등록했습니다. 회원 홈과 마이페이지에 반영됩니다.`);
    });
  }
  return <AdminContext.Provider value={{ pendingPauseCount, updatePauseCount, members, busy, loading, error, notice, refresh, approve: member => decideRegistration(member, true), reject: member => decideRegistration(member, false), registerMembership, deleteMembers }}>{children}</AdminContext.Provider>;
}
export function useAdmin() {
  const context = useContext(AdminContext);
  if (!context) throw new Error('관리자 경로 안에서 사용해야 합니다.');
  return context;
}
