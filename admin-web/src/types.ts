// 서버(backend/API.md)와 같은 이름을 쓴다. 서버에 아직 없는 칸은 따로 표시한다.

export type LatLng = { latitude: number; longitude: number };

export type Site = {
  id: string;
  name: string;
  code: string;
  center: LatLng | null;
  foremanName: string | null;
  /** 동료 자리에 반장이 들어가면 이 id가 온다 */
  foremanId: string | null;
};

/** 현장 부지. 서버에 아직 칸이 없어 이 브라우저에만 저장한다(서버 변경 합의 전). */
export type SitePlan = {
  boundary: LatLng[];
  zones: Zone[];
  updatedAt: string | null;
};

export type Zone = {
  id: string;
  name: string;
  polygon: LatLng[];
  /** 지상 층 수. 서버 칸 없음(합의 전). 없으면 기록에 나온 층만 그린다. */
  floorsAbove?: number;
  /** 지하 층 수 */
  floorsBelow?: number;
  /** 한 층 높이(m). 없으면 3 */
  floorHeightM?: number;
};

/** 층 번호: 1 = 1층, -1 = 지하 1층, 0은 쓰지 않는다(서버 floor_plans와 같은 규칙). */
export type Floor = number;

/** 사고 폰이 보낸 기압. 서버 칸 없음(합의 전). 층은 범위로만 추정한다. */
export type PressureReading = { nowHpa: number; baselineHpa: number; baselineAt: string };
/** 서버가 기상청 기압으로 본 사고 폰 높이(시스템 추정). 기준은 출근한 곳. GET /incidents/{id}/height */
export type KmaHeight = { status: string; centerM: number | null; errorM: number | null };

export type PeerStatus = 'pending' | 'mismatch' | 'statement_only' | 'photo_confirmed';
export type DeviceState = 'carried' | 'not_carried' | 'unverified';
export type HighRiskTask = 'scaffold' | 'ladder' | 'opening' | 'aerial_lift';

export type Worker = {
  userId: string;
  buddyUserId: string | null;
  name: string;
  occupation: string;
  /** 작업자가 앱에서 고른 구역(글자) */
  zone: string;
  attendanceId: string | null;
  checkedInAt: string | null;
  checkedOutAt: string | null;
  locationStatus: 'inside' | 'outside' | 'unknown' | null;
  device: DeviceState | null;
  checkInStatus: 'okay' | 'help_needed' | 'unverified' | 'pending' | null;
  peerStatus: PeerStatus;
  highRiskTask: HighRiskTask | null;
};

export type DashboardCounts = {
  members: number;
  attended: number;
  crossChecked: number;
  photoConfirmed: number;
  unverified: number;
  openRisks: number;
  pendingSafetyReviews: number;
};

export type IncidentStatus = 'awaiting_worker' | 'calling' | 'unanswered' | 'responding' | 'arrived' | 'closed';
export type IncidentSource = 'abnormal_movement' | 'manual_help';
export type Observation = 'unconscious' | 'immobile' | 'conscious' | 'appears_safe';
export type Resolution = 'false_alarm' | 'no_help_needed' | 'onsite_action_completed' | 'handoff_confirmed';

/** v1 판정. 시스템 추정이고 사람 확인과 섞지 않는다. 서버에 칸이 생기기 전에는 시연 데이터에만 있다. */
export type FallKind = 'HEIGHT_DROP' | 'PHONE_SEPARATED' | 'ON_BODY' | 'UNKNOWN';
export type Assessment = {
  version: 'v1';
  kind: FallKind;
  reasons: string[];
  freeFallMs?: number;
  pressureDropM?: number;
  dropFromM?: number;
  dropToM?: number;
};

export type Recipient = {
  userId: string;
  name: string;
  role: 'buddy' | 'foreman' | 'zone_peer';
  requestedAt: string | null;
  sentAt: string | null;
  receivedAt: string | null;
  openedAt: string | null;
  acceptedAt: string | null;
  declinedAt: string | null;
  /** 서버의 푸시 전달 상태. 'unavailable'이면 푸시 설정이 없어 실제로 보내지 못함 */
  delivery?: string;
};

export type Incident = {
  id: string;
  source: IncidentSource;
  status: IncidentStatus;
  worker: { userId: string; name: string };
  zone: string | null;
  detectedAt: string;
  createdAt: string;
  workerDueAt: string | null;
  workerResponse: 'okay' | 'help_needed' | null;
  workerRespondedAt: string | null;
  responderId: string | null;
  arrivedAt: string | null;
  observation: Observation | null;
  observedAt: string | null;
  resolution: Resolution | null;
  closedAt: string | null;
  dialOpenedAt: string | null;
  peakG: number | null;
  location: (LatLng & { accuracyMeters: number | null }) | null;
  recipients: Recipient[];
  assessment: Assessment | null;
  /** 도착한 동료가 마무리 때 고른 층(사람 확인). 서버 칸 없음(합의 전). */
  confirmedFloor?: Floor | null;
  pressure?: PressureReading | null;
  height?: KmaHeight | null;
};

export type RiskStatus = 'open' | 'awaiting_recheck' | 'resolved';
export type RiskCategory = 'fall' | 'trip' | 'collision' | 'electric' | 'other';
export type Risk = {
  id: string;
  title: string;
  category: RiskCategory;
  zone: string;
  status: RiskStatus;
  anonymous: boolean;
  /** 서버는 항상 null을 준다. 익명 신고자를 드러내지 않는다. */
  reporterName: null;
  note: string | null;
  createdAt: string;
  fixedAt: string | null;
  verifiedAt: string | null;
  assigneeId: string | null;
  assigneeName: string | null;
  /** 반장이 조치를 요청한 때 */
  requestedAt: string | null;
  fixerName: string | null;
  verifierName: string | null;
  hasBeforePhoto: boolean;
  hasAfterPhoto: boolean;
  /** 신고자가 고른 층(사람 확인). 서버 칸 없음(합의 전). 없으면 구역 글자("102동 4층")에서 읽는다. */
  floor?: Floor | null;
};

export type TimelineEvent = {
  id: string;
  at: string;
  kind: 'check_in' | 'check_out' | 'peer_check' | 'incident' | 'incident_update' | 'risk' | 'risk_update' | 'correction' | 'dial';
  title: string;
  detail: string;
  /** 시스템 추정인지 사람이 확인한 기록인지 */
  basis: 'system' | 'person' | 'auto';
  correctionOf?: string;
};

export type SiteSnapshot = {
  site: Site;
  workDate: string;
  counts: DashboardCounts;
  workers: Worker[];
  incidents: Incident[];
  risks: Risk[];
  timeline: TimelineEvent[];
  /** 서버가 주지 않는 칸이 있으면 화면에서 알린다 */
  missing: string[];
};
