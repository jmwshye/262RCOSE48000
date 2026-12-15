CREATE TABLE "barometer_calibrations" (
	"id" uuid PRIMARY KEY DEFAULT gen_random_uuid() NOT NULL,
	"attendance_id" uuid NOT NULL,
	"user_id" uuid NOT NULL,
	"site_id" uuid NOT NULL,
	"available" boolean NOT NULL,
	"phone_hpa" double precision,
	"samples" integer,
	"spread_hpa" double precision,
	"captured_at" timestamp with time zone NOT NULL,
	"at_site" boolean NOT NULL,
	"station" jsonb,
	"reference_hpa" double precision,
	"reference_at" timestamp with time zone,
	"reference_ta" double precision,
	"offset_hpa" double precision,
	"status" text NOT NULL,
	"reason" text,
	"created_at" timestamp with time zone NOT NULL,
	CONSTRAINT "barometer_calibrations_phone" CHECK ("barometer_calibrations"."phone_hpa" IS NULL OR "barometer_calibrations"."phone_hpa" BETWEEN 300 AND 1100)
);
--> statement-breakpoint
CREATE TABLE "height_estimates" (
	"id" uuid PRIMARY KEY DEFAULT gen_random_uuid() NOT NULL,
	"incident_id" uuid NOT NULL,
	"calibration_id" uuid,
	"status" text NOT NULL,
	"center_m" double precision,
	"error_m" double precision,
	"terms" jsonb,
	"reasons" jsonb NOT NULL,
	"reference" jsonb,
	"refined" boolean NOT NULL,
	"created_at" timestamp with time zone NOT NULL
);
--> statement-breakpoint
CREATE TABLE "incident_pressures" (
	"incident_id" uuid PRIMARY KEY NOT NULL,
	"hpa" double precision NOT NULL,
	"samples" integer NOT NULL,
	"spread_hpa" double precision NOT NULL,
	"captured_at" timestamp with time zone NOT NULL,
	"created_at" timestamp with time zone NOT NULL,
	CONSTRAINT "incident_pressures_hpa" CHECK ("incident_pressures"."hpa" BETWEEN 300 AND 1100)
);
--> statement-breakpoint
CREATE TABLE "site_weather_stations" (
	"site_id" uuid PRIMARY KEY NOT NULL,
	"stations" jsonb NOT NULL,
	"selected_at" timestamp with time zone NOT NULL
);
--> statement-breakpoint
ALTER TABLE "barometer_calibrations" ADD CONSTRAINT "barometer_calibrations_attendance_id_attendances_id_fk" FOREIGN KEY ("attendance_id") REFERENCES "public"."attendances"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "barometer_calibrations" ADD CONSTRAINT "barometer_calibrations_user_id_users_id_fk" FOREIGN KEY ("user_id") REFERENCES "public"."users"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "barometer_calibrations" ADD CONSTRAINT "barometer_calibrations_site_id_sites_id_fk" FOREIGN KEY ("site_id") REFERENCES "public"."sites"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "height_estimates" ADD CONSTRAINT "height_estimates_incident_id_incidents_id_fk" FOREIGN KEY ("incident_id") REFERENCES "public"."incidents"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "height_estimates" ADD CONSTRAINT "height_estimates_calibration_id_barometer_calibrations_id_fk" FOREIGN KEY ("calibration_id") REFERENCES "public"."barometer_calibrations"("id") ON DELETE set null ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "incident_pressures" ADD CONSTRAINT "incident_pressures_incident_id_incidents_id_fk" FOREIGN KEY ("incident_id") REFERENCES "public"."incidents"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "site_weather_stations" ADD CONSTRAINT "site_weather_stations_site_id_sites_id_fk" FOREIGN KEY ("site_id") REFERENCES "public"."sites"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
CREATE INDEX "barometer_calibrations_attendance_idx" ON "barometer_calibrations" USING btree ("attendance_id","captured_at");--> statement-breakpoint
CREATE INDEX "barometer_calibrations_pending_idx" ON "barometer_calibrations" USING btree ("status","created_at");--> statement-breakpoint
CREATE INDEX "height_estimates_incident_idx" ON "height_estimates" USING btree ("incident_id","created_at");