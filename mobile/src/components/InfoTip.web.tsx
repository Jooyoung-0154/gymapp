import { useEffect, useLayoutEffect, useRef, useState, type ComponentRef } from 'react';
import { createPortal } from 'react-dom';
import { Pressable, Text, View, useWindowDimensions } from 'react-native';
import { colors, fonts } from '../theme/warmWellness';

// 대상: InfoTip()
// 웹 안내창을 화면 최상단에 표시해 카드에 가려지지 않게 합니다.
export function InfoTip({text}: {text: string}) {
  const [open,setOpen]=useState(false),[point,setPoint]=useState({x:0,y:0,height:12});
  const [tipHeight,setTipHeight]=useState(0);
  const anchor=useRef<ComponentRef<typeof View>>(null),tooltip=useRef<HTMLDivElement>(null);
  const {width,height}=useWindowDimensions();
  const tipWidth=Math.min(220,width-24);
  function show() {
    anchor.current?.measureInWindow((x,y,_width,h)=>{setPoint({x,y,height:h});setOpen(true);});
  }
  useLayoutEffect(()=>{if(open&&tooltip.current)setTipHeight(tooltip.current.getBoundingClientRect().height);},[open,text,tipWidth]);
  useEffect(()=>{
    if(!open)return;
    const hide=()=>setOpen(false);
    const key=(event: KeyboardEvent)=>{if(event.key==='Escape')hide();};
    window.addEventListener('scroll',hide,true);window.addEventListener('resize',hide);window.addEventListener('keydown',key);
    return ()=>{window.removeEventListener('scroll',hide,true);window.removeEventListener('resize',hide);window.removeEventListener('keydown',key);};
  },[open]);
  const left=Math.max(12,Math.min(point.x,width-tipWidth-12));
  const below=point.y+point.height+6;
  const top=Math.max(12,below+tipHeight<=height-12?below:point.y-tipHeight-6);
  return <View ref={anchor}>
    <Pressable accessibilityRole="button" accessibilityLabel={`안내: ${text}`} accessibilityState={{expanded:open}} onHoverIn={show} onHoverOut={()=>setOpen(false)} onFocus={show} onBlur={()=>setOpen(false)} onPress={()=>open?setOpen(false):show()} style={{width:12,height:12,borderRadius:6,backgroundColor:'#2463B5',alignItems:'center',justifyContent:'center'}}><Text style={{color:'#FFFFFF',fontFamily:fonts.bold,fontSize:10,lineHeight:12}}>𝑖</Text></Pressable>
    {open&&typeof document!=='undefined'&&createPortal(<div ref={tooltip} role="tooltip" style={{position:'fixed',top,left,width:tipWidth,boxSizing:'border-box',padding:12,borderRadius:10,border:'1px solid #91ADD0',backgroundColor:'#EDF4FF',zIndex:2147483647,pointerEvents:'none',color:colors.ink,fontFamily:fonts.regular,fontSize:12,lineHeight:'20px',boxShadow:'0 4px 16px rgba(62,48,42,0.16)'}}>{text}</div>,document.body)}
  </View>;
}
