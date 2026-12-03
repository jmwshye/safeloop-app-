CREATE TABLE "current_locations" (
	"user_id" uuid PRIMARY KEY NOT NULL,
	"attendance_id" uuid NOT NULL,
	"site_id" uuid NOT NULL,
	"latitude" double precision NOT NULL,
	"longitude" double precision NOT NULL,
	"accuracy_meters" double precision NOT NULL,
	"captured_at" timestamp with time zone NOT NULL,
	"received_at" timestamp with time zone NOT NULL,
	CONSTRAINT "current_locations_coordinates" CHECK ("current_locations"."latitude" BETWEEN -90 AND 90 AND "current_locations"."longitude" BETWEEN -180 AND 180 AND "current_locations"."accuracy_meters" BETWEEN 0 AND 1000)
);
--> statement-breakpoint
ALTER TABLE "current_locations" ADD CONSTRAINT "current_locations_user_id_users_id_fk" FOREIGN KEY ("user_id") REFERENCES "public"."users"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "current_locations" ADD CONSTRAINT "current_locations_attendance_id_attendances_id_fk" FOREIGN KEY ("attendance_id") REFERENCES "public"."attendances"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "current_locations" ADD CONSTRAINT "current_locations_site_id_sites_id_fk" FOREIGN KEY ("site_id") REFERENCES "public"."sites"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
CREATE INDEX "current_locations_site_idx" ON "current_locations" USING btree ("site_id");--> statement-breakpoint
CREATE INDEX "current_locations_received_idx" ON "current_locations" USING btree ("received_at");