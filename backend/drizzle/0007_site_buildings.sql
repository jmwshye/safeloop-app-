CREATE TABLE "site_buildings" (
	"id" uuid PRIMARY KEY NOT NULL,
	"site_id" uuid NOT NULL,
	"name" text NOT NULL,
	"latitude" double precision NOT NULL,
	"longitude" double precision NOT NULL,
	"radius_meters" double precision NOT NULL,
	"bytes" "bytea" NOT NULL,
	"updated_at" timestamp with time zone NOT NULL,
	CONSTRAINT "site_building_bounds" CHECK ("site_buildings"."latitude" BETWEEN -90 AND 90 AND "site_buildings"."longitude" BETWEEN -180 AND 180 AND "site_buildings"."radius_meters" BETWEEN 5 AND 500)
);
--> statement-breakpoint
ALTER TABLE "site_buildings" ADD CONSTRAINT "site_buildings_site_id_sites_id_fk" FOREIGN KEY ("site_id") REFERENCES "public"."sites"("id") ON DELETE cascade ON UPDATE no action;