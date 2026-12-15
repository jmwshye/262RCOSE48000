import { z } from 'zod';

const reading = {
  hpa: z.number().min(300).max(1100),
  samples: z.number().int().min(1).max(10000),
  spreadHpa: z.number().min(0).max(100),
  capturedAt: z.iso.datetime({ offset: true }),
};

/** 출근 보정. 기압계가 없으면 { available: false }로 그 사실만 남긴다(기종별 비율을 세기 위해) */
export const calibrationSchema = z.union([
  z.strictObject({ available: z.literal(false) }),
  z.strictObject({ available: z.literal(true), ...reading }),
]);
export type CalibrationBody = z.infer<typeof calibrationSchema>;

export const incidentPressureSchema = z.strictObject(reading);
export type IncidentPressureBody = z.infer<typeof incidentPressureSchema>;

export const rangeSchema = z.strictObject({
  from: z.iso.datetime({ offset: true }),
  to: z.iso.datetime({ offset: true }),
});
