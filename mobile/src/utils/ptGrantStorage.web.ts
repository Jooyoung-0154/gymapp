import type {PtGrantStorage} from './pendingPtGrant';
// 대상: ptGrantStorage
// 웹 새로고침/탭 종료 후에도 미확정 PT 등록 식별자를 보관합니다.
export const ptGrantStorage:PtGrantStorage={
 read:key=>window.localStorage.getItem(key),
 write:(key,value)=>window.localStorage.setItem(key,value),
 remove:key=>window.localStorage.removeItem(key),
};
