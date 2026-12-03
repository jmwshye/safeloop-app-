CREATE TABLE "floor_plans" (
	"site_id" uuid NOT NULL,
	"floor" integer NOT NULL,
	"width_meters" double precision NOT NULL,
	"pixel_width" integer NOT NULL,
	"pixel_height" integer NOT NULL,
	"bytes" "bytea" NOT NULL,
	"updated_at" timestamp with time zone NOT NULL,
	CONSTRAINT "floor_plans_site_id_floor_pk" PRIMARY KEY("site_id","floor"),
	CONSTRAINT "floor_plan_dimensions" CHECK ("floor_plans"."floor" BETWEEN -5 AND 100 AND "floor_plans"."floor" <> 0 AND "floor_plans"."width_meters" BETWEEN 5 AND 1000 AND "floor_plans"."pixel_width" > 0 AND "floor_plans"."pixel_height" > 0)
);
--> statement-breakpoint
ALTER TABLE "floor_plans" ADD CONSTRAINT "floor_plans_site_id_sites_id_fk" FOREIGN KEY ("site_id") REFERENCES "public"."sites"("id") ON DELETE cascade ON UPDATE no action;