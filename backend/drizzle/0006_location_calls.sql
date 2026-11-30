CREATE TABLE "shift_locations" (
	"attendance_id" uuid PRIMARY KEY NOT NULL,
	"latitude" double precision NOT NULL,
	"longitude" double precision NOT NULL,
	"accuracy_meters" double precision NOT NULL,
	"captured_at" timestamp with time zone NOT NULL,
	"received_at" timestamp with time zone NOT NULL,
	CONSTRAINT "shift_locations_range" CHECK ("shift_locations"."latitude" BETWEEN -90 AND 90 AND "shift_locations"."longitude" BETWEEN -180 AND 180 AND "shift_locations"."accuracy_meters" >= 0)
);
--> statement-breakpoint
ALTER TABLE "incident_recipients" ADD COLUMN "basis" text;--> statement-breakpoint
ALTER TABLE "incident_recipients" ADD COLUMN "distance_meters" double precision;--> statement-breakpoint
ALTER TABLE "incident_recipients" ADD COLUMN "delivery_unconfirmed_at" timestamp with time zone;--> statement-breakpoint
ALTER TABLE "incidents" ADD COLUMN "location_captured_at" timestamp with time zone;--> statement-breakpoint
ALTER TABLE "shift_locations" ADD CONSTRAINT "shift_locations_attendance_id_attendances_id_fk" FOREIGN KEY ("attendance_id") REFERENCES "public"."attendances"("id") ON DELETE cascade ON UPDATE no action;