import { BadRequestException } from '@nestjs/common';
import { z } from 'zod';

export const coordinateSchema = z.strictObject({
  latitude: z.number().min(-90).max(90),
  longitude: z.number().min(-180).max(180),
});
const localTime = z.string().regex(/^([01]\d|2[0-3]):[0-5]\d$/);
export const setupSchema = z.strictObject({
  name: z.string().trim().min(1).max(100),
  center: coordinateSchema.nullish(),
  foremanPhone: z
    .string()
    .trim()
    .regex(/^\+?[\d ()-]{7,24}$/)
    .refine((phone) => /^\d{7,15}$/.test(phone.replace(/\D/g, '')))
    .nullish(),
  breakReturnTime: localTime.nullish(),
  shiftChangeTime: localTime.nullish(),
});
export const createSiteSchema = setupSchema.extend({
  requestId: z.uuid().optional(),
});
export type SiteCreation = z.infer<typeof createSiteSchema>;
export const profileSchema = z.strictObject({
  occupation: z.string().trim().min(1).max(80),
  zone: z.string().trim().min(1).max(80),
  expectedWage: z.number().int().min(0).max(10_000_000).nullish(),
});
export type WorkProfile = z.infer<typeof profileSchema>;
export type SiteSetup = z.infer<typeof setupSchema>;

export function inputFor<T>(schema: z.ZodType<T>, body: unknown): T {
  const result = schema.safeParse(body);
  if (!result.success) throw new BadRequestException();
  return result.data;
}

/** 부지 도면. 관리자 웹 types.ts SitePlan과 같은 모양이다. 층 수·층 높이는 입력한 동에만 있다. */
const ring = z.array(coordinateSchema).max(200);
export const zoneSchema = z.strictObject({
  id: z.string().trim().min(1).max(64),
  name: z.string().trim().min(1).max(40),
  polygon: ring.min(3),
  floorsAbove: z.number().int().min(1).max(200).nullish(),
  floorsBelow: z.number().int().min(0).max(10).nullish(),
  floorHeightM: z.number().min(2).max(10).nullish(),
});
export const planSchema = z.strictObject({
  boundary: ring.refine((p) => p.length === 0 || p.length >= 3),
  zones: z.array(zoneSchema).max(100),
});
export type SitePlanInput = z.infer<typeof planSchema>;
