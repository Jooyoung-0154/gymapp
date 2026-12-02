import {adminHomeRedirect} from './src/utils/adminDashboardNavigation';
import {AdminDashboardScreen} from './src/screens/AdminDashboardScreen';
import {WithdrawalReceiptScreen} from './src/components/WithdrawalPanel';
import {NotificationPage} from './src/components/NotificationInboxPanel';
import { PostPanel } from './src/components/PostPanel';
import { ScrollView as PostScroll } from 'react-native';
import { TrainerWorkspaceScreen } from './src/screens/TrainerWorkspaceScreen';
import { AdminPauseScreen } from './src/screens/AdminPauseScreen';
import { AdminPtScreen } from './src/screens/AdminPtScreen';
import { accountDestination } from './src/utils/authDestination';
import { useFonts } from 'expo-font';
import { StatusBar } from 'expo-status-bar';
import { ActivityIndicator, Platform, StyleSheet, Text, View, useWindowDimensions } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';
import { AuthProvider, useAuth } from './src/state/AuthContext';
import { AccountSetupScreen } from './src/screens/AccountSetupScreen';
import { LoginScreen } from './src/screens/LoginScreen';
import { MemberTabs } from './src/navigation/MemberTabs';
import { colors, layout } from './src/theme/warmWellness';
import { AppRouter } from './src/navigation/AppRouter';
import { Navigate, Route, Routes, useLocation } from './src/navigation/router';
import { OperatorGate } from './src/navigation/OperatorGate';
import { AdminLayout } from './src/screens/AdminLayout';
import { AdminMembersScreen } from './src/screens/AdminMembersScreen';
import { adminSections } from './src/utils/adminNavigation';
import { EntryQrScreen } from './src/screens/EntryQrScreen';
import { AdminFacilitySettingsScreen } from './src/screens/AdminFacilitySettingsScreen';

// 대상: App()
// 실행 환경에 맞는 라우터 안에서 앱 화면을 시작합니다.
export default function App() {
  return <AppRouter><ApplicationFrame /></AppRouter>;
}
// 대상: ApplicationFrame()
// 글꼴을 준비한 뒤 인증 제공자를 연결합니다. 넓은 웹 화면에서는 관리자와 트레이너 경로에 더 넓은 프레임을 사용합니다.
function ApplicationFrame() {
  const [loaded, error] = useFonts({
    NotoSansKR_400Regular: require('@expo-google-fonts/noto-sans-kr/400Regular/NotoSansKR_400Regular.ttf'),
    NotoSansKR_500Medium: require('@expo-google-fonts/noto-sans-kr/500Medium/NotoSansKR_500Medium.ttf'),
    NotoSansKR_700Bold: require('@expo-google-fonts/noto-sans-kr/700Bold/NotoSansKR_700Bold.ttf'),
    Inter_500Medium: require('@expo-google-fonts/inter/500Medium/Inter_500Medium.ttf'),
  });
  const window = useWindowDimensions();
  const desktop = Platform.OS === 'web' && window.width >= 600;
  const pathname = useLocation().pathname;
  const admin = pathname.startsWith('/admin') || pathname.startsWith('/trainer');
  return (
    <SafeAreaProvider>
      <StatusBar style="dark" />
      <View style={[styles.canvas, desktop && styles.desktopCanvas]}>
        <View style={[styles.frame, !desktop && styles.fullFrame, desktop && { width: admin ? Math.min(1120, window.width - 48) : layout.referenceWidth, height: admin ? window.height - 48 : Math.min(layout.referenceHeight, window.height - 48), flexShrink: 0, borderRadius: admin ? 18 : 28, borderWidth: 1, borderColor: colors.border }]}>
          {!loaded && !error ? <View style={styles.loading}><ActivityIndicator color={colors.primary} accessibilityLabel="화면 준비 중" /></View>
            : error ? <View style={styles.loading}><Text style={styles.error}>글꼴을 준비하지 못했어요.{'\n'}앱을 다시 열어 주세요.</Text></View>
            : <AuthProvider><AuthenticatedApp desktop={desktop} /></AuthProvider>}
        </View>
      </View>
    </SafeAreaProvider>
  );
}
// 대상: styles
// [구성] styles 변수: 화면 요소의 색상·크기·간격을 정의합니다. 컴포넌트의 style 속성에서 이름으로 참조합니다.
const styles = StyleSheet.create({
  canvas: { flex: 1, backgroundColor: colors.background },
  desktopCanvas: { alignItems: 'center', justifyContent: 'center', backgroundColor: colors.canvas },
  frame: { width: '100%', backgroundColor: colors.background, overflow: 'hidden' },
  fullFrame: { flex: 1 },
  loading: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  error: { fontSize: 14, lineHeight: 24, color: colors.ink, textAlign: 'center', padding: 24 },
});

// 대상: AuthenticatedApp()
// 세션과 역할에 따라 로그인, 닉네임 설정, 회원, 트레이너, 관리자 화면으로 연결합니다.
function AuthenticatedApp({ desktop }: { desktop: boolean }) {
  const { account, checking, withdrawalReceipt } = useAuth();
  const location = useLocation();
  if (checking) return <View style={styles.loading}><ActivityIndicator color={colors.primary} accessibilityLabel="로그인 확인 중" /></View>;
  if(!account&&withdrawalReceipt)return <WithdrawalReceiptScreen/>;
  const destination = accountDestination(account);
  const adminLanding = adminHomeRedirect(destination==='operator',location.search);
  if (destination === 'nickname') return <AccountSetupScreen />;
  if (destination === 'login') return <LoginScreen />;
  return <Routes>
    <Route path="/notifications" element={<PostScroll contentContainerStyle={{padding:24}}><NotificationPage /></PostScroll>} />
    <Route path="/notification-settings" element={<PostScroll contentContainerStyle={{padding:24}}><NotificationPage settings /></PostScroll>} />
    <Route path="/posts" element={<PostScroll contentContainerStyle={{padding:24}}><PostPanel standalone /></PostScroll>} />
    <Route path="/" element={adminLanding ? <Navigate to={adminLanding} replace /> : destination === 'trainer' ? <Navigate to="/trainer" replace /> : <MemberTabs desktopPreview={desktop} />} />
    <Route path="/trainer" element={account?.roles.includes('TRAINER') ? <TrainerWorkspaceScreen /> : <Navigate to="/" replace />} />
    <Route path="/entry-qr" element={account?.roles.includes('MEMBER') ? <EntryQrScreen /> : <Navigate to="/" replace />} />
    <Route path="/admin" element={<OperatorGate account={account} fallback={<Navigate to="/" replace />}><AdminLayout /></OperatorGate>}>
      <Route index element={<AdminDashboardScreen />} />
      {adminSections.map(section => <Route key={section.key} path={section.segment} element={section.key === 'posts' ? <Navigate to="/admin/settings" replace /> : section.key === 'checkin' ? <Navigate to="/admin/members" replace /> : section.key === 'pauses' ? <AdminPauseScreen /> : section.key === 'pt' ? <AdminPtScreen /> : section.key === 'settings' ? <AdminFacilitySettingsScreen /> : <AdminMembersScreen key={section.key} section={section.key} />} />)}
      <Route path="*" element={<Navigate to="/admin" replace />} />
    </Route>
    <Route path="*" element={<Navigate to="/" replace />} />
  </Routes>;
}
