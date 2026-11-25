import { Pressable, StyleSheet, Text, View } from 'react-native';
import type { MemberSummary } from '../api/authApi';
import { useAdmin } from '../state/AdminContext';
import { fonts } from '../theme/warmWellness';

export function RegistrationActions({ member }: { member: MemberSummary }) {
  const { approve, reject, busy } = useAdmin();
  return <View style={styles.row}>
    <Pressable accessibilityRole="button" disabled={busy} onPress={() => void approve(member)} style={({ pressed }) => [styles.button, styles.approve, (busy || pressed) && styles.dimmed]}>
      <Text style={styles.label}>회원 승인</Text>
    </Pressable>
    <Pressable accessibilityRole="button" disabled={busy} onPress={() => void reject(member)} style={({ pressed }) => [styles.button, styles.reject, (busy || pressed) && styles.dimmed]}>
      <Text style={styles.label}>승인 거절</Text>
    </Pressable>
  </View>;
}

const styles = StyleSheet.create({
  row: { flexDirection: 'row', gap: 8 },
  button: { minHeight: 44, paddingHorizontal: 12, paddingVertical: 10, alignItems: 'center', justifyContent: 'center', borderRadius: 9 },
  approve: { backgroundColor: '#2463B5' },
  reject: { backgroundColor: '#B42318' },
  label: { color: '#FFFFFF', fontFamily: fonts.medium, fontSize: 13 },
  dimmed: { opacity: 0.6 },
});
