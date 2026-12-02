import { useRef, useState, type ComponentRef } from 'react';
import { Pressable, Text, View, useWindowDimensions } from 'react-native';
import { colors, fonts } from '../theme/warmWellness';

// 대상: InfoTip()
// 작은 안내 버튼을 누르거나 가리키면 설명을 표시합니다.
export function InfoTip({text}: {text: string}) {
  const [open, setOpen] = useState(false);
  const [left, setLeft] = useState(0);
  const anchor = useRef<ComponentRef<typeof View>>(null);
  const {width} = useWindowDimensions();
  function show() {
    anchor.current?.measureInWindow(x => setLeft(Math.max(12 - x, Math.min(0, width - x - 232))));
    setOpen(true);
  }
  return <View ref={anchor} style={{zIndex: open ? 20 : 0}}>
    <Pressable accessibilityRole="button" accessibilityLabel={`안내: ${text}`} accessibilityState={{expanded: open}} onHoverIn={show} onHoverOut={() => setOpen(false)} onFocus={show} onBlur={() => setOpen(false)} onPress={() => open ? setOpen(false) : show()} style={{width: 12, height: 12, borderRadius: 6, backgroundColor: '#2463B5', alignItems: 'center', justifyContent: 'center'}}><Text style={{color: '#FFFFFF', fontFamily: fonts.bold, fontSize: 10, lineHeight: 12}}>𝑖</Text></Pressable>
    {open && <View style={{position: 'absolute', top: 18, left, width: 220, padding: 12, borderRadius: 10, borderWidth: 1, borderColor: '#91ADD0', backgroundColor: '#EDF4FF', zIndex: 30}}><Text style={{color: colors.ink, fontFamily: fonts.regular, fontSize: 12, lineHeight: 20}}>{text}</Text></View>}
  </View>;
}
