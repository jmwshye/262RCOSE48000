-- 사고 기압을 사건마다 하나가 아니라 읽은 시각마다 하나로 둔다. 응답 없음 사건에 온 새 충격의 기압도 남긴다.
ALTER TABLE "incident_pressures" DROP CONSTRAINT "incident_pressures_pkey";--> statement-breakpoint
ALTER TABLE "incident_pressures" ADD CONSTRAINT "incident_pressures_incident_id_captured_at_pk" PRIMARY KEY("incident_id","captured_at");
