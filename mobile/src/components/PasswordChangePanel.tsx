import {useEffect,useRef,useState} from 'react';
import {Pressable,Text,TextInput,View} from 'react-native';
import {ApiError,makeCommandKey} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
import {memberStyles as ui} from './memberStyles';
import {colors} from '../theme/warmWellness';

// 대상: PasswordChangePanel()
// 회원 본인의 현재 비밀번호 확인과 새 비밀번호 저장을 연결합니다.
export function PasswordChangePanel({onBusyChange}:{onBusyChange:(busy:boolean)=>void}){
  const {changePassword,expireSession}=useAuth();
  const [current,setCurrent]=useState(''),[next,setNext]=useState(''),[confirm,setConfirm]=useState('');
  const [busy,setBusy]=useState(false),[error,setError]=useState('');
  const pending=useRef(false),mounted=useRef(true),key=useRef(makeCommandKey());
  useEffect(()=>{mounted.current=true;return()=>{mounted.current=false;};},[]);
  function edit(set:(value:string)=>void,value:string){set(value);key.current=makeCommandKey();setError('');}
  async function save(){
    if(pending.current)return;
    const length=Array.from(next).length;
    if(!current){setError('현재 비밀번호를 입력해 주세요.');return;}
    if(length<12||length>128){setError('새 비밀번호는 12~128자로 입력해 주세요.');return;}
    if(next!==confirm){setError('새 비밀번호와 확인 입력이 일치하지 않아요.');return;}
    if(current===next){setError('현재 비밀번호와 다른 새 비밀번호를 입력해 주세요.');return;}
    pending.current=true;setBusy(true);onBusyChange(true);setError('');
    // [처리 흐름] 연결 오류로 결과가 불확실하면 같은 요청 키로 재시도합니다. 비밀번호는 저장소에 보관하지 않습니다.
    try{await changePassword(current,next,key.current);}
    catch(e){
      if(!mounted.current)return;
      if(e instanceof ApiError&&e.status===401)expireSession();
      else{if(e instanceof ApiError&&e.status!==0)key.current=makeCommandKey();setError(e instanceof Error?e.message:'비밀번호를 변경하지 못했어요.');}
    }finally{pending.current=false;if(mounted.current){setBusy(false);onBusyChange(false);}}
  }
  const input=[ui.body,{borderWidth:1,borderColor:colors.border,borderRadius:8,padding:12,backgroundColor:colors.card}];
  return <View style={{gap:12}}>
    <Text style={ui.caption}>새 비밀번호는 12~128자로 입력해 주세요. 변경 후 모든 기기에서 로그아웃되며 새 비밀번호로 다시 로그인해야 해요.</Text>
    <Text style={ui.title}>현재 비밀번호</Text>
    <TextInput accessibilityLabel="현재 비밀번호" value={current} onChangeText={value=>edit(setCurrent,value)} secureTextEntry autoCapitalize="none" autoCorrect={false} autoComplete="current-password" maxLength={256} editable={!busy} style={input}/>
    <Text style={ui.title}>새 비밀번호</Text>
    <TextInput accessibilityLabel="새 비밀번호" value={next} onChangeText={value=>edit(setNext,value)} secureTextEntry autoCapitalize="none" autoCorrect={false} autoComplete="new-password" maxLength={256} editable={!busy} style={input}/>
    <Text style={ui.title}>새 비밀번호 확인</Text>
    <TextInput accessibilityLabel="새 비밀번호 확인" value={confirm} onChangeText={value=>edit(setConfirm,value)} secureTextEntry autoCapitalize="none" autoCorrect={false} autoComplete="new-password" maxLength={256} editable={!busy} style={input} onSubmitEditing={()=>void save()}/>
    {!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}
    <Pressable accessibilityRole="button" disabled={busy} accessibilityState={{disabled:busy}} onPress={()=>void save()} style={[ui.button,busy&&ui.disabled]}><Text style={ui.buttonText}>{busy?'변경 중…':'비밀번호 변경'}</Text></Pressable>
  </View>;
}
