import { and, asc, eq, gt, isNull, lte, ne } from 'drizzle-orm';
import { currentLocations } from '../database/location-schema.js';
import { attendances, type sites } from '../database/schema.js';
import type { Tx } from '../records/records.js';
import { distanceMeters, workDateAt } from './work-time.js';

export const locationFreshnessMs = 120_000;
const buddyRangeMeters = 50;
const usableAccuracyMeters = 25;

type Position = { latitude: number; longitude: number; accuracyMeters: number };
type Worker = {
  id: string;
  userId: string;
  buddyUserId: string | null;
  fix: Position | null;
};

export function nearbyBuddies(workers: Worker[], foremanId: string) {
  const located = workers.flatMap(({ userId, fix }) =>
    fix ? [{ userId, fix }] : [],
  );
  const candidates: { first: string; second: string; distance: number }[] = [];
  for (const [index, first] of located.entries()) {
    for (const second of located.slice(index + 1)) {
      const distance = distanceMeters(first.fix, second.fix);
      if (
        distance + first.fix.accuracyMeters + second.fix.accuracyMeters <=
        buddyRangeMeters
      ) {
        candidates.push({
          first: first.userId,
          second: second.userId,
          distance,
        });
      }
    }
  }
  candidates.sort(
    (a, b) =>
      a.distance - b.distance ||
      a.first.localeCompare(b.first) ||
      a.second.localeCompare(b.second),
  );
  const paired = new Map<string, string>();
  for (const { first, second } of candidates) {
    if (paired.has(first) || paired.has(second)) continue;
    paired.set(first, second);
    paired.set(second, first);
  }
  return workers.map((worker) => ({
    id: worker.id,
    previous: worker.buddyUserId,
    buddy: paired.get(worker.userId) ?? foremanId,
  }));
}

// Callers hold the site lock before modifying active shifts or their location fixes.
export async function refreshNearbyBuddies(
  tx: Tx,
  site: Pick<typeof sites.$inferSelect, 'id' | 'foremanUserId'>,
  now: Date,
) {
  const cutoff = new Date(now.getTime() - locationFreshnessMs);
  const workers = await tx
    .select({
      id: attendances.id,
      userId: attendances.userId,
      buddyUserId: attendances.buddyUserId,
      fix: {
        latitude: currentLocations.latitude,
        longitude: currentLocations.longitude,
        accuracyMeters: currentLocations.accuracyMeters,
      },
    })
    .from(attendances)
    .leftJoin(
      currentLocations,
      and(
        eq(currentLocations.attendanceId, attendances.id),
        eq(currentLocations.siteId, site.id),
        gt(currentLocations.capturedAt, cutoff),
        gt(currentLocations.receivedAt, cutoff),
        lte(currentLocations.accuracyMeters, usableAccuracyMeters),
      ),
    )
    .where(
      and(
        eq(attendances.siteId, site.id),
        eq(attendances.workDate, workDateAt(now)),
        isNull(attendances.checkedOutAt),
        ne(attendances.userId, site.foremanUserId),
      ),
    )
    .orderBy(asc(attendances.userId));
  for (const { id, previous, buddy } of nearbyBuddies(
    workers,
    site.foremanUserId,
  )) {
    if (previous !== buddy) {
      await tx
        .update(attendances)
        .set({ buddyUserId: buddy })
        .where(eq(attendances.id, id));
    }
  }
}
