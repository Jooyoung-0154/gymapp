import { useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import type { MemberSummary } from '../api/authApi';
import { useAdmin } from '../state/AdminContext';
import { fonts } from '../theme/warmWellness';

// 대상: RegistrationActions()
// 가입 승인·거절을 실행하고 상태별 테두리와 마우스 반응을 구분합니다.
export function RegistrationActions({ member }: { member: MemberSummary }) {
  const { approve, reject, busy } = useAdmin();
  const [hovered, setHovered] = useState<'approve' | 'reject' | null>(null);
  return <View style={styles.row}>
    <Pressable accessibilityRole="button" disabled={busy} onHoverIn={() => setHovered('approve')} onHoverOut={() => setHovered(null)} onPress={() => void approve(member)} style={({ pressed }) => [styles.button, styles.approve, !busy && (hovered === 'approve' || pressed) && { backgroundColor: '#E8F1FF' }, busy && styles.dimmed]}>
      <Text style={[styles.label,{color:'#2463B5'}]}>회원 승인</Text>
    </Pressable>
    <Pressable accessibilityRole="button" disabled={busy} onHoverIn={() => setHovered('reject')} onHoverOut={() => setHovered(null)} onPress={() => void reject(member)} style={({ pressed }) => [styles.button, styles.reject, !busy && (hovered === 'reject' || pressed) && { backgroundColor: '#FDECEC' }, busy && styles.dimmed]}>
      <Text style={[styles.label,{color:'#B42318'}]}>승인 거절</Text>
    </Pressable>
  </View>;
}

const styles = StyleSheet.create({
  row: { flexDirection: 'row', gap: 8 },
  button: { minHeight: 44, paddingHorizontal: 12, paddingVertical: 10, alignItems: 'center', justifyContent: 'center', borderRadius: 4, borderWidth: 1, backgroundColor: '#FFFFFF' },
  approve: { borderColor: '#2463B5' },
  reject: { borderColor: '#B42318' },
  label: { color: '#FFFFFF', fontFamily: fonts.medium, fontSize: 13 },
  dimmed: { opacity: 0.6 },
});
