import {Directory,File,Paths} from 'expo-file-system';
import type {PtGrantStorage} from './pendingPtGrant';
const directory=()=>new Directory(Paths.document,'pt-registration');
function readAll():Record<string,string>{
 const file=new File(directory(),'pending.json');if(!file.exists)return {};
 const value=JSON.parse(file.textSync());
 if(!value||typeof value!=='object'||Array.isArray(value)||Object.values(value).some(item=>typeof item!=='string'))throw new Error('PT 등록 기록을 확인할 수 없습니다.');
 return value;
}
function writeAll(value:Record<string,string>){
 const dir=directory();dir.create({idempotent:true,intermediates:true});
 const file=new File(dir,'pending.json');if(!file.exists)file.create();file.writeSync(JSON.stringify(value));
}
// 대상: ptGrantStorage
// 앱 강제 종료 후에도 미확정 PT 등록을 같은 요청으로 확인할 수 있게 보관합니다.
export const ptGrantStorage:PtGrantStorage={
 read:key=>readAll()[key]??null,
 write:(key,value)=>{const all=readAll();all[key]=value;writeAll(all);},
 remove:key=>{const all=readAll();delete all[key];writeAll(all);},
};
