import type { PreviewBooking } from "../utils/bookingPreview";
export type DashboardPerson={accountId:string;name:string;phone:string};
// 대상: AdminDashboard
// 정의: 운영 현황은 서버 집계와 각 8건 이하의 미리보기로 구성됩니다.
export type AdminDashboard={
 today:string;asOf:string;expiryUntil:string;lowPtThreshold:number;previewLimit:number;
 counts:{attendance:number;lessons:number;upcomingLessons:number;approvals:number;pauses:number;expiring:number;lowPt:number};
 expiringMembers:(DashboardPerson&{expiresOn:string})[];
 lowPtMembers:(DashboardPerson&{remaining:number;held:number;available:number})[];
 lessons:(DashboardPerson&{id:string;startsAt:string;endsAt:string;trainerName:string;status:'UPCOMING'|'IN_PROGRESS'|'ENDED'})[];
};
// 대상: AdminDeletionRequest
// [정의] 관리자 현황은 접수번호·처리 단계·시각만 포함하며 개인정보 원문/키는 포함하지 않습니다.
export type AdminDeletionRequest = {
 id:string;stage:'RECEIVED'|'SETTLEMENT'|'REVIEW'|'FAILED'|'LIVE_PURGED'|'PURGING'|'VERIFY_REQUIRED'|'COMPLETED';
 requestedAt:string;targetCompleteAt:string;completedAt:string|null;serviceDeletedAt:string|null;overdue:boolean;attempts:number;
 reason:string;responsible:'DESK'|'WORKER'|'BACKUP'|'LOCAL'|'ADMIN';
 completionScope:''|'LOCAL_PRACTICE_NO_BACKUPS';localVerifiedAt:string|null;
 retention:{mode:string;status:string;until:string|null};
 resources:{kind:'ATTENDANCE'|'JOURNALS'|'CONTRACTS'|'PROFILE'|'AUTH_AND_NOTIFICATIONS';liveDone:boolean;backupDone:boolean}[];
};
export type AdminDeletionPage = {items:AdminDeletionRequest[];nextCursor:string;summary:{total:number;pending:number;completed:number}};
// 대상: WithdrawalPreview
// [정의] 탈퇴 전 이용 현황과 인증 회수 후 표시할 개인정보 없는 접수증입니다.
export type WithdrawalPreview = {version:number;facilityDays:number;ptRemaining:number;ptHeld:number;bookings:number;pendingPauses:number};
export type WithdrawalReceipt = {requestId:string;requestedAt:string;status:'BLOCKED_ACCESS'};
// 대상: GymPost
// [정의] 게시 상태와 조회 버전은 서버가 관리하며 회원은 게시된 공지사항을 받습니다.
export type GymPost = {id: string; type: 'NOTICE'|'TIP';title: string;body: string;status: 'DRAFT'|'PUBLISHED'|'UNPUBLISHED';pinned: boolean;version: number;date: string;videoLinks: string[];images: {id: string;position: number}[]};
export type InboxItem = {id:string;title:string;body:string;type:string;date:string;read:boolean};
export type Inbox = {items:InboxItem[];nextCursor:string;unread:number};
export type NotificationSettings = Record<'booking'|'membership'|'journal'|'reward'|'pause'|'trainer',boolean>;
export type NotificationPreferences = {settings:NotificationSettings;version:number};
export type PtSlot = {
  id: string;
  date: string;
  time: string;
  durationMinutes: number;
  status: "available" | "reserved" | "full" | "past" | "expired" | "closed";
};
// 대상: PtSummary
// 구성: remaining은 잔여 횟수, held는 예약으로 확보한 횟수, available은 새 예약에 쓸 수 있는 횟수입니다.
export type PtSummary = {
  bookings: PreviewBooking[];
  remaining: number;
  held: number;
  available: number;
  slots: PtSlot[];
  trainerName: string;
  registered: boolean;
  today: string;
  serverTime: string;
};
export type TrainerBreak = {startsAt: string; endsAt: string};
export type TrainerScheduleDay = { weekday: number; off: boolean; startsAt: string; endsAt: string; durationMinutes: 30 | 60; breaks?: TrainerBreak[]; breakEnabled?: boolean; breakStartsAt?: string; breakEndsAt?: string };
export type TrainerDateOverride = {date: string; day: TrainerScheduleDay};
export type PtSettings = {
  accounts: { id: string; name: string; phone: string }[];
  trainers: { id: string; name: string; phone: string }[];
};
export type StreakSummary = {
  streakDays: number;
  daysUntilReward: number;
  cumulativeRewardDays: number;
  rewardedToday: boolean;
  status: "ready" | "pending";
  today: string;
};
// 대상: AttendanceMonth
// [정의] AttendanceMonth는 서버가 조회한 본인의 월별 출석 결과입니다.
// [구성] attendanceDates는 유효 방문을 날짜별로 합친 목록, today는 한국 기준 서버 날짜입니다.
export type AttendanceMonth = {
  memberId: string;
  month: string;
  attendanceDates: string[];
  attendanceCount: number;
  today: string;
  earliestMonth: string;
};
export type PauseRequest = {id: string; memberId: string; membershipId: string; from: string; until: string; days: number; version: number; status: 'REQUESTED'|'APPROVED'|'ACTIVE'|'ENDED'|'REJECTED'|'CANCELLED'; reason: string; name?: string; phone?: string; annualUsage?: {year: number; usedDays: number; approvedDays: number; pendingDays: number; totalDays: number}[]; bulkEligible?: boolean};
export type PauseSummary = {today: string; annualLimit: number; usedDays: number; usageByYear: Record<string,number>; requests: PauseRequest[]};
export type TrainerLesson = {id: string; memberName: string; date: string; time: string; durationMinutes: number; journal: string; version: number; attended: boolean; editable: boolean};
export type TrainerAssignment = {assignmentId: string; trainerId: string; trainerName?: string};
// 대상: Account
// 정의: /me 응답의 계정 정보입니다. roles로 화면 경로를 정하고 nicknameRequired로 첫 닉네임 설정 여부를 확인합니다.
export type Account = {
  // [정의] Account.accountId는 서버가 부여한 계정 식별자이며 문자열로 전달됩니다.
  accountId: string;
  // [정의] Account.name은 화면에서 사용자에게 표시하는 계정 이름입니다.
  name: string;
  nicknameRequired?: boolean;
  // [정의] Account.phone은 서버에서 받은 사용자의 전화번호입니다. 화면의 마스킹 처리는 별도로 수행합니다.
  phone: string;
  // [구성] Account.roles는 MEMBER·OPERATOR 등 계정에 부여된 권한 이름의 배열입니다.
  roles: string[];
  // [정의] Account.status는 ACTIVE 등 서버에서 받은 계정 상태입니다. 현재 타입은 문자열 전체를 허용합니다.
  status: string;
};
// 대상: ApiError
// [정의] ApiError는 HTTP 상태 코드와 오류 식별자를 담는 API 요청 실패 클래스입니다. export는 다른 파일에서 ApiError를 가져올 수 있게 합니다.
// [정의] ApiError는 Error를 상속합니다. ApiError.message는 안내 문구, ApiError.stack은 호출 경로이며 instanceof ApiError는 오류 종류를 검사합니다.
// [목적] AuthContext는 ApiError.status가 401인지 확인해 만료된 세션을 처리하고, 화면은 ApiError.message를 표시합니다.
export class ApiError extends Error {
  // [정의] ApiError.status는 HTTP 응답 상태 코드를 저장하는 숫자 필드입니다. 401은 인증 실패, 403은 접근 거부입니다.
  // [해설] ApiError.status가 0이면 클라이언트가 요청 또는 응답 처리를 완료하지 못한 연결 오류를 의미합니다.
  status: number;
  // [정의] ApiError.code는 오류 종류를 구분하는 문자열 필드입니다.
  // [구성] ApiError.code는 서버 오류 코드나 클라이언트의 HTTP_ERROR·CONNECTION_FAILED 값을 저장합니다.
  code: string;
  // 대상: ApiError.constructor
  // [처리 흐름] ApiError.constructor 생성자: new ApiError(status, code, message)로 객체를 생성할 때 실행되는 생성자입니다.
  // [처리 흐름] ApiError 생성자의 매개변수: status·code는 이 오류 객체의 필드에 저장하고, 사용자 안내 문구 message는 부모 Error에 전달합니다.
  constructor(status: number, code: string, message: string) {
    // [처리 흐름] ApiError 생성자의 super(message) 호출: super(message)는 부모 생성자를 호출해 Error.message를 설정합니다.
    // [처리 흐름] ApiError 생성자의 this 참조: this는 지금 생성하는 오류 객체이며, 전달받은 상태 코드와 오류 코드를 각 필드에 보관합니다.
    super(message);
    this.status = status;
    this.code = code;
  }
}

/** 대상: createAuthApi() — 쿠키 기반 API 요청을 구성하며 테스트에서는 전송 함수를 주입할 수 있습니다. */
export function createAuthApi(
  baseUrl: string,
  transport: typeof fetch = fetch,
) {
  // 대상: request()
  // 변경 요청에 CSRF 토큰과 요청 키를 붙입니다. 인증 쿠키는 플랫폼의 쿠키 저장소를 통해 전송합니다.
  async function request<T>(
    path: string,
    body?: object,
    commandKey?: string,
    signal?: AbortSignal,
  ): Promise<T> {
    const controller = new AbortController();
    const abort = () => controller.abort();
    if (signal?.aborted) abort();
    signal?.addEventListener("abort", abort);
    // 대상: timer
    // [구성] timer 변수: 15초 후 이 요청을 중단합니다. 성공·실패와 관계없이 finally에서 타이머를 정리합니다.
    const timer = setTimeout(() => controller.abort(), 15000);
    try {
      const headers: Record<string, string> = { Accept: "application/json" };
      if (body !== undefined) {
        // Fetch a fresh token before each command, including logout.
        const csrf = await request<{ token: string; headerName: string }>(
          "/auth/csrf",
        );
        headers[csrf.headerName] = csrf.token;
        headers["Content-Type"] = "application/json";
        // [처리 흐름] request 함수의 headers['Idempotency-Key']: 변경 요청 식별자를 만들어 서버의 중복 처리 검사에 전달합니다. 이 코드는 자동 재시도를 수행하지 않습니다.
        headers["Idempotency-Key"] = commandKey ?? makeCommandKey();
      }
      const response = await transport(
        baseUrl.replace(/\/$/, "") + "/api/v1" + path,
        {
          method: body === undefined ? "GET" : "POST",
          credentials: "include",
          headers,
          body: body === undefined ? undefined : JSON.stringify(body),
          signal: controller.signal,
        },
      );
      const payload = await response.json();
      if (!response.ok)
        throw new ApiError(
          response.status,
          payload.error?.code ?? "HTTP_ERROR",
          payload.error?.message ?? "요청을 처리하지 못했어요.",
        );
      if (!payload.data) throw new Error("Invalid API response");
      return payload.data as T;
    } catch (error) {
      if (error instanceof ApiError) throw error;
      throw new ApiError(
        0,
        "CONNECTION_FAILED",
        "서버에 연결하지 못했어요. 네트워크와 서버 주소를 확인해 주세요.",
      );
    } finally {
      clearTimeout(timer);
      signal?.removeEventListener("abort", abort);
    }
  }
  return {
    adminDeletionRequests: (before='',openOnly=true,signal?:AbortSignal) => request<AdminDeletionPage>('/admin/deletion-requests?'+new URLSearchParams({before,openOnly:String(openOnly)}),undefined,undefined,signal),
    adminDeletionRequest: (id:string,signal?:AbortSignal) => request<AdminDeletionRequest>('/admin/deletion-requests/'+encodeURIComponent(id),undefined,undefined,signal),
    withdrawalPreview: () => request<WithdrawalPreview>('/me/deletion-requests/preview'),
    requestWithdrawal: (currentPassword:string, version:number, key?:string) => request<WithdrawalReceipt>('/me/deletion-requests',{currentPassword,version,confirmed:true,settlementAcknowledged:true},key),
    changePassword: (currentPassword: string, newPassword: string, key?: string) => request<{changed: boolean}>('/me/password',{currentPassword,newPassword},key),
    notifications: (before='') => request<Inbox>('/me/notifications?'+new URLSearchParams({before})),
    readNotification: (id:string) => request('/me/notifications/'+encodeURIComponent(id)+'/read',{}),
    notificationPreferences: () => request<NotificationPreferences>('/me/notification-preferences'),
    saveNotificationPreferences: (value:NotificationPreferences,key:string) => request<NotificationPreferences>('/me/notification-preferences',value,key),
    adminDashboard: (signal?:AbortSignal) => request<AdminDashboard>("/admin/dashboard",undefined,undefined,signal),
    pt: (month: string) =>
      request<PtSummary>("/me/pt?month=" + encodeURIComponent(month)),
    book: (slotId: string, key: string) =>
      request<{ booking: PreviewBooking }>("/me/bookings", { slotId }, key),
    moveBooking: (id: string, slotId: string, version: number, key: string) =>
      request<{ booking: PreviewBooking }>(
        "/me/bookings/" + id + "/move",
        { slotId, version },
        key,
      ),
    cancelBooking: (id: string, version: number, key: string) =>
      request<{ booking: PreviewBooking }>(
        "/me/bookings/" + id + "/cancel",
        { version },
        key,
      ),
    trainerLessons: () => request<{lessons: TrainerLesson[]}>("/trainer/lessons"),
    saveTrainerJournal: (id: string, body: string, version: number, attended: boolean, key?: string) => request<{journalId: string; version: number}>("/trainer/lessons/"+id+"/journal",{body,version,attended},key),
    posts: (admin: boolean,q = '',type = '',before = '',signal?: AbortSignal) => request<{items: GymPost[];nextCursor: string}>((admin?'/admin/posts':'/posts')+'?'+new URLSearchParams({q,type,before}),undefined,undefined,signal),
    post: (admin: boolean,id: string) => request<GymPost>((admin?'/admin/posts/':'/posts/')+encodeURIComponent(id)),
    changePostImage: (post: string,image: string|null,version: number,base64: string|undefined,key: string) => request<GymPost>('/admin/posts/'+encodeURIComponent(post)+'/images'+(image?'/'+encodeURIComponent(image):''),{version,base64},key),
    savePost: (id: string|null,body: object,key: string) => request<GymPost>('/admin/posts'+(id?'/'+encodeURIComponent(id):''),body,key),
    deletePost: (id:string,version:number,key:string) => request<{id:string;deleted:boolean}>('/admin/posts/'+encodeURIComponent(id),{publication:'DELETE',version,confirmed:true},key),
    trainerAssignment: (accountId: string) => request<TrainerAssignment>("/admin/pt/assignment?accountId="+encodeURIComponent(accountId)),
    assignTrainer: (accountId: string, trainerId: string, expectedAssignmentId: string) => request<TrainerAssignment>("/admin/pt/assignment",{accountId,trainerId,expectedAssignmentId}),
    ptSettings: () => request<PtSettings>("/admin/pt/settings"),
    trainerSchedule: (trainerId: string) => request<{days: TrainerScheduleDay[]; saved: boolean}>("/admin/pt/schedule?trainerId=" + encodeURIComponent(trainerId)),
    saveTrainerSchedule: (trainerId: string, days: TrainerScheduleDay[]) => request<{published: number}>("/admin/pt/schedule", {trainerId, days}),
    trainerScheduleDates: (trainerId: string, month: string) => request<{overrides: TrainerDateOverride[]}>("/admin/pt/schedule-dates?trainerId=" + encodeURIComponent(trainerId) + "&month=" + encodeURIComponent(month)),
    saveTrainerScheduleDate: (trainerId: string, date: string, day: TrainerScheduleDay) => request<{published: number}>("/admin/pt/schedule-date", {trainerId, date, day}),
    resetTrainerScheduleDate: (trainerId: string, date: string) => request<{published: number}>("/admin/pt/schedule-date", {trainerId, date, reset: true}),
    searchPtPeople: (kind: 'member' | 'account', query: string, signal?: AbortSignal) => request<{people: {id: string; name: string; phone: string; ptRemaining: number}[]; hasMore: boolean}>("/admin/pt/people?kind=" + kind + "&q=" + encodeURIComponent(query), undefined, undefined, signal),
    addTrainer: (accountId: string) =>
      request("/admin/pt/trainers", { accountId }),
    addPtPass: (body: {
      accountId: string;
      trainerId: string;
      credits: number;
    }, key?:string) => request("/admin/pt/passes", body, key),
    publishPtSlot: (trainerId: string, date: string, time: string) =>
      request("/admin/pt/slots", { trainerId, date, time }),
    me: () => request<Account>("/me"),
    streak: () => request<StreakSummary>("/me/streak"),
    attendance: (month: string) =>
      request<AttendanceMonth>(
        "/me/attendance?month=" + encodeURIComponent(month),
      ),
    login: (phone: string, password: string) =>
      request<{
        mfaRequired?: boolean;
        challengeId?: string;
        approvalPending?: boolean;
      }>("/auth/login", { phone, password }),
    register: (phone: string, password: string) =>
      request("/auth/register", { phone, password }),
    verifyMfa: (challengeId: string, totp: string) =>
      request("/auth/mfa/verify", { challengeId, totp }),
    nickname: (nickname: string) =>
      request<Account>("/me/nickname", { nickname }),
    members: (before?: string, query?: string, signal?: AbortSignal) => {
      const params = new URLSearchParams();
      if (before) params.set("before", before);
      if (query) params.set("q", query);
      const search = params.toString();
      return request<{ items: MemberSummary[]; nextCursor?: string }>(
        "/admin/members" + (search ? "?" + search : ""), undefined, undefined, signal,
      );
    },
    membership: () => request<Membership>("/me/membership"),
    issueQr: () => request<EntryQr>("/me/qr", {}),
    qrStatus: (credentialId: string) =>
      request<{ used: boolean; expired: boolean; revoked: boolean }>(
        "/me/qr/" + encodeURIComponent(credentialId),
      ),
    pauses: () => request<PauseSummary>("/me/pauses"),
    requestPause: (from: string, until: string, key?: string) => request("/me/pauses",{from,until},key),
    cancelPause: (id: string, version: number) => request("/me/pauses/"+id+"/cancel",{version}),
    adminPauses: () => request<{requests: PauseRequest[]}>("/admin/pauses"),
    deleteProcessedPauses: (targets: {id: string; version: number}[], key?: string) => request<{deletedCount: number}>("/admin/pauses/delete-processed",{targets},key),
    approvePauses: (targets: {id: string; version: number}[], key?: string) => request<{approvedCount: number; extendedDays: number; cancelledBookings: number}>("/admin/pauses/approve-batch",{targets},key),
    decidePause: (id: string, version: number, decision: 'APPROVE'|'REJECT', reason = '') => request<{extendedDays?: number; cancelledBookings?: number}>("/admin/pauses/"+id+"/decision",{version,decision,reason}),
    occupancy: () => request<Occupancy>("/occupancy"),
    facilityStatus: () => request<FacilityStatus>("/me/facility-status"),
    registerScanner: () =>
      request<{ deviceId: string }>("/admin/checkin-devices", {}),
    checkin: (deviceId: string, qrToken: string, key: string) =>
      request<CheckinResult>("/admin/checkins", { deviceId, qrToken }, key),
    facilitySettings: () =>
      request<FacilitySettings>("/admin/facility-settings"),
    saveFacilitySettings: (settings: FacilitySettings) =>
      request<FacilitySettings>("/admin/facility-settings", settings),
    deleteMembers: (targets: {accountId: string; version: number}[], inactiveOnly: boolean, key?: string) => request<{deletedIds: string[]; deletedCount: number}>("/admin/members/delete", {targets, inactiveOnly, confirmed: true}, key),
    registerMembership: (
      accountId: string,
      startsOn: string,
      expiresOn: string,
    ) =>
      request("/admin/accounts/" + accountId + "/membership", {
        startsOn,
        expiresOn,
      }),
    approve: (member: MemberSummary) =>
      request<{accountId:string;status:string;accountStatus:string;version:number}>("/admin/accounts/" + member.accountId + "/status", {
        status: "ACTIVE",
        expectedVersion: member.version,
      }),
    reject: (member: MemberSummary) =>
      request<{accountId:string;status:string;accountStatus:string;version:number}>("/admin/accounts/" + member.accountId + "/status", {
        status: "REJECTED",
        expectedVersion: member.version,
      }),
    logout: () => request("/auth/logout", {}),
  };
}

export type MemberSummary = {
  accountId: string;
  name: string;
  phone: string;
  status: string;
  accountStatus: string;
  version: number;
  registeredOn?: string;
  membershipExpiresOn?: string;
  inactiveYear?: boolean;
  deletionBlockedReason?: string;
};
// 대상: Membership
// [정의] Membership은 본인의 시설 이용권입니다. 미등록 상태에는 날짜가 없습니다.
export type Membership = {
  registered: boolean;
  startsOn?: string;
  expiresOn?: string;
  remainingDays?: number;
  status?: "ACTIVE" | "SCHEDULED" | "EXPIRED";
};
// 대상: EntryQr
// [정의] QR 토큰은 회원 화면의 메모리에만 보관하며 로그·URL·기기 저장소에 저장하지 않습니다.
export type EntryQr = {
  credentialId: string;
  token: string;
  serverTime: string;
  expiresAt: string;
  refreshAfterSeconds: number;
};
export type Occupancy = {
  people: number;
  level: "QUIET" | "NORMAL" | "CROWDED" | "UNCONFIGURED";
  serverTime: string;
  refreshSeconds: number;
  staleSeconds: number;
};
export type CheckinResult = {
  accepted: boolean;
  duplicate: boolean;
  memberName: string;
  attendanceDate: string;
  checkedInAt: string;
  visitId: string;
  admissionKind: string;
};
export type OpeningHours = {
  weekday: number;
  closed: boolean;
  opensAt: string;
  closesAt: string;
  overnight: boolean;
};
export type FacilityStatus = {date: string; name: string; closed: boolean; configured: boolean; kind: 'REGULAR' | 'SPECIAL' | 'OPEN' | 'UNKNOWN'; serverTime: string};
export type FacilitySettings = {
  name: string;
  normalFrom: number | null;
  crowdedFrom: number | null;
  hours: OpeningHours[];
};
// 대상: makeCommandKey()
// [기능] 변경 요청 식별자는 통신 오류 후 같은 요청을 재전송할 때 재사용할 수 있습니다.
export function makeCommandKey() {
  return (
    "mobile-" +
    Date.now().toString(36) +
    "-" +
    Math.random().toString(36).slice(2) +
    "-" +
    Math.random().toString(36).slice(2)
  );
}
