import { sql } from 'drizzle-orm';
import {
  check,
  customType,
  doublePrecision,
  integer,
  pgTable,
  primaryKey,
  timestamp,
  uuid,
} from 'drizzle-orm/pg-core';
import { sites } from './schema.js';

const bytea = customType<{ data: Buffer; driverData: Buffer }>({
  dataType: () => 'bytea',
});

export const floorPlans = pgTable(
  'floor_plans',
  {
    siteId: uuid('site_id')
      .notNull()
      .references(() => sites.id, { onDelete: 'cascade' }),
    floor: integer('floor').notNull(),
    widthMeters: doublePrecision('width_meters').notNull(),
    pixelWidth: integer('pixel_width').notNull(),
    pixelHeight: integer('pixel_height').notNull(),
    bytes: bytea('bytes').notNull(),
    updatedAt: timestamp('updated_at', { withTimezone: true }).notNull(),
  },
  (table) => [
    primaryKey({ columns: [table.siteId, table.floor] }),
    check(
      'floor_plan_dimensions',
      sql`${table.floor} BETWEEN -5 AND 100 AND ${table.floor} <> 0 AND ${table.widthMeters} BETWEEN 5 AND 1000 AND ${table.pixelWidth} > 0 AND ${table.pixelHeight} > 0`,
    ),
  ],
);
