export type PushData = {
  eventId: string;
  recipientId: string;
  type: string;
  incidentId?: string;
  siteId?: string;
  entityId?: string;
  /** 사건에서 지금 현장으로 가는 사람. 앱이 이 사람에게만 소리를 낸다. */
  responderId?: string;
};

export type PushResult = {
  accepted: boolean;
  invalidTokens: string[];
};

export type PushJob = {
  credentialsPath: string;
  projectId: string;
  tokens: string[];
  data: PushData;
  expiresAt: number;
};

export type PushProgress = {
  done: boolean;
  result: PushResult;
};
