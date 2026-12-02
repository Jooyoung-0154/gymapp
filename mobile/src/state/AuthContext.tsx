import { useCallback, createContext, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { ApiError, type Account, type WithdrawalReceipt } from '../api/authApi';
import { authApi } from '../api/client';

// 대상: AuthState
// [정의] AuthState는 인증 제공자가 화면에 공유하는 상태와 함수의 타입입니다.
// [구성] account는 Account 또는 null, checking은 세션 확인 중 여부, error는 오류 안내 문자열입니다.
// [목적] restore는 세션 복원, login은 전화번호·비밀번호 로그인, logout은 세션 종료를 요청하며 Promise<void>를 반환합니다.
type AuthState = {
  account: Account | null; checking: boolean; error: string; notice: string; expireSession: () => void;
  withdrawalReceipt: WithdrawalReceipt|null; clearWithdrawalReceipt:()=>void; requestWithdrawal:(password:string,version:number,key:string)=>Promise<void>;
  changePassword: (currentPassword: string, newPassword: string, key: string) => Promise<void>;
  restore: () => Promise<void>; login: (phone: string, password: string) => Promise<void>; logout: () => Promise<void>;
};
const AuthContext = createContext<AuthState | null>(null);
// 대상: AuthProvider()
// 현재 계정과 세션 확인 상태를 관리하고 로그인 상태의 변경을 하위 화면에 알립니다.
export function AuthProvider({ children }: { children: ReactNode }) {
  const [account, setAccount] = useState<Account | null>(null);
  const [checking, setChecking] = useState(true);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [withdrawalReceipt,setWithdrawalReceipt]=useState<WithdrawalReceipt|null>(null);
  // 대상: generation
  // [구성] generation 변수: 요청 순번을 ref에 보관합니다. 복원 요청 도중 로그아웃되면 늦게 도착한 응답이 계정을 되살리지 못하게 합니다.
  const generation = useRef(0);
  // 대상: expireSession
  // [기능] expireSession은 API가 401을 반환할 때 기기의 회원 상태와 화면을 정리합니다.
  const expireSession = useCallback(() => {
    ++generation.current; setAccount(null); setError('로그인이 만료됐어요. 다시 로그인해 주세요.');
  }, []);
  // 대상: restore()
  // [기능] restore 함수: 기존 쿠키로 내 정보를 조회합니다. 요청 순번이 오래된 응답은 무시하고 401은 로그아웃 상태로 처리합니다.
  async function restore() {
    const current = ++generation.current;
    setChecking(true); setError('');
    try {
      const me = await authApi.me();
      if (!me.roles.some(role => ['MEMBER', 'OPERATOR', 'TRAINER'].includes(role))) throw new Error('등록된 회원 계정으로 로그인해 주세요.');
      if (current === generation.current) setAccount(me);
    } catch (e) {
      if (current !== generation.current) return;
      setAccount(null);
      if (!(e instanceof ApiError && e.status === 401)) setError((e as Error).message);
    } finally { if (current === generation.current) setChecking(false); }
  }
  // 대상: login()
  // 승인 대기 계정에는 안내를 표시합니다. 로그인 후 계정 정보를 조회해 앱에서 사용할 수 있는 역할인지 확인합니다.
  async function login(phone: string, password: string) {
    const current = ++generation.current;
    const result = await authApi.login(phone, password);
    if (current !== generation.current) return;
    if (result.approvalPending) throw new Error('승인 대기 중입니다. 운영자 승인 후 다시 로그인해 주세요.');
    const me = await authApi.me();
    if (current !== generation.current) return;
    if (!me.roles.some(role => ['MEMBER', 'OPERATOR', 'TRAINER'].includes(role))) {
      await authApi.logout();
      throw new Error('회원 또는 운영자 계정으로 로그인해 주세요.');
    }
    setAccount(me); setError(''); setNotice('');
  }
  // 대상: changePassword()
  // [처리 흐름] 서버가 비밀번호와 모든 세션을 함께 변경한 뒤, 늦은 복원 응답을 무효화하고 로그인 화면에 완료 안내를 표시합니다.
  async function changePassword(currentPassword: string, newPassword: string, key: string) {
    await authApi.changePassword(currentPassword,newPassword,key);
    ++generation.current;setChecking(false);setAccount(null);setError('');
    setNotice('비밀번호를 변경했어요. 새 비밀번호로 로그인해 주세요.');
  }
  // 대상: requestWithdrawal()
  // [처리 흐름] 접수 성공 뒤 인증 상태를 없애고 개인정보 없는 접수증만 메모리에 남깁니다.
  async function requestWithdrawal(password:string,version:number,key:string){
    const receipt=await authApi.requestWithdrawal(password,version,key);
    ++generation.current;setChecking(false);setAccount(null);setError('');setNotice('');setWithdrawalReceipt(receipt);
  }
  function clearWithdrawalReceipt(){setWithdrawalReceipt(null);}
  // 대상: logout()
  // [기능] logout 함수: 서버 세션을 종료합니다. 이미 만료된 세션의 401도 로그아웃 완료로 처리합니다.
  async function logout() {
    ++generation.current;
    try { await authApi.logout(); }
    catch (e) { if (!(e instanceof ApiError && e.status === 401)) throw e; }
    setAccount(null); setError('');
  }
  // [목적] useEffect 콜백 처리: 처음 표시될 때 세션을 복원하고 제공자가 해제되면 진행 중인 복원 응답을 무효화합니다.
  useEffect(() => { void restore(); return () => { ++generation.current; }; }, []);
  return <AuthContext.Provider value={{ account, checking, error, notice, restore, login, logout, expireSession, changePassword, withdrawalReceipt, clearWithdrawalReceipt, requestWithdrawal }}>{children}</AuthContext.Provider>;
}
// 대상: useAuth()
// [기능] useAuth 함수: 공유 인증 상태를 읽습니다. 제공자 바깥에서 호출하면 구성 오류를 알립니다.
export function useAuth() {
  const value = useContext(AuthContext);
  if (!value) throw new Error('AuthProvider is required');
  return value;
}


