import {
  BadRequestException,
  ConflictException,
  Injectable,
  Logger,
  type OnModuleDestroy,
  type OnModuleInit,
} from '@nestjs/common';
import { and, eq, gt, isNotNull, isNull, lt, lte, or, sql } from 'drizzle-orm';
import { z } from 'zod';
import { workDateAt } from '../attendance/work-time.js';
import { lockSite } from '../attendance/shift-operations.js';
import {
  locationFreshnessMs,
  refreshNearbyBuddies,
} from '../attendance/nearby-buddies.js';
import { currentLocations } from '../database/location-schema.js';
import { attendances, siteMemberships, users } from '../database/schema.js';
import { DatabaseService } from '../database.service.js';
import { requireSiteForeman, requireSiteMember } from './site-access.js';

const locationInput = z.strictObject({
  attendanceId: z.uuid(),
  latitude: z.number().min(-90).max(90),
  longitude: z.number().min(-180).max(180),
  accuracyMeters: z.number().min(0).max(1000),
  capturedAt: z.iso.datetime({ offset: true }),
});

@Injectable()
export class SiteLocationsService implements OnModuleInit, OnModuleDestroy {
  private readonly logger = new Logger(SiteLocationsService.name);
  private cleanup?: ReturnType<typeof setInterval>;

  constructor(private readonly database: DatabaseService) {}

  onModuleInit() {
    const prune = (reconcile = false) => {
      void this.pruneLocations(reconcile).catch(() =>
        this.logger.warn('만료된 현장 위치를 정리하지 못했습니다.'),
      );
    };
    prune(true);
    this.cleanup = setInterval(prune, 60_000);
    this.cleanup.unref();
  }

  onModuleDestroy() {
    clearInterval(this.cleanup);
  }

  private async pruneLocations(reconcile: boolean) {
    const db = this.database.db;
    const now = new Date();
    const cutoff = new Date(now.getTime() - locationFreshnessMs);
    const expired = or(
      lte(currentLocations.receivedAt, cutoff),
      lte(currentLocations.capturedAt, cutoff),
    );
    const expiredSites = await db
      .selectDistinct({ id: currentLocations.siteId })
      .from(currentLocations)
      .where(expired);
    const siteIds = new Set(expiredSites.map(({ id }) => id));
    if (reconcile) {
      const activeSites = await db
        .selectDistinct({ id: attendances.siteId })
        .from(attendances)
        .where(
          and(
            isNotNull(attendances.siteId),
            isNull(attendances.checkedOutAt),
            eq(attendances.workDate, workDateAt(now)),
          ),
        );
      for (const { id } of activeSites) {
        if (id !== null) siteIds.add(id);
      }
    }
    for (const id of siteIds) {
      await db.transaction(async (tx) => {
        const site = await lockSite(tx, id);
        await tx
          .delete(currentLocations)
          .where(and(eq(currentLocations.siteId, id), expired));
        await refreshNearbyBuddies(tx, site, now);
      });
    }
  }

  async put(siteId: string, userId: string, body: unknown) {
    const parsed = locationInput.safeParse(body);
    if (!parsed.success)
      throw new BadRequestException('위치 측정 정보를 확인해 주세요.');
    const { capturedAt: stamp, ...fix } = parsed.data;
    const receivedAt = new Date();
    const capturedAt = new Date(stamp);
    const age = receivedAt.getTime() - capturedAt.getTime();
    if (age < -10_000 || age > 60_000)
      throw new BadRequestException('새로 측정한 위치를 보내 주세요.');

    return this.database.db.transaction(async (tx) => {
      await requireSiteMember(tx, siteId, userId);
      const site = await lockSite(tx, siteId);
      const [shift] = await tx
        .select({
          id: attendances.id,
          checkedInAt: attendances.checkedInAt,
        })
        .from(attendances)
        .where(
          and(
            eq(attendances.id, fix.attendanceId),
            eq(attendances.siteId, siteId),
            eq(attendances.userId, userId),
            eq(attendances.workDate, workDateAt(receivedAt)),
            isNull(attendances.checkedOutAt),
          ),
        )
        .for('update');
      if (!shift)
        throw new ConflictException({
          error: {
            code: 'SHIFT_NOT_ACTIVE',
            message: '현재 근무 중에만 위치를 공유할 수 있어요.',
          },
        });
      if (capturedAt < shift.checkedInAt)
        throw new BadRequestException('출근 후 측정한 위치를 보내 주세요.');

      const point = { ...fix, siteId, userId, capturedAt, receivedAt };
      const updated = await tx
        .insert(currentLocations)
        .values(point)
        .onConflictDoUpdate({
          target: currentLocations.userId,
          set: point,
          setWhere: lt(currentLocations.capturedAt, capturedAt),
        })
        .returning({ userId: currentLocations.userId });
      if (updated.length) await refreshNearbyBuddies(tx, site, receivedAt);
      return { updated: updated.length > 0 };
    });
  }

  async list(siteId: string, userId: string) {
    const db = this.database.db;
    const site = await requireSiteForeman(db, siteId, userId);
    const now = new Date();
    const locations = await db
      .select({
        userId: currentLocations.userId,
        name: users.name,
        zone: sql<
          string | null
        >`coalesce(${siteMemberships.zone}, ${attendances.zone})`,
        latitude: currentLocations.latitude,
        longitude: currentLocations.longitude,
        accuracyMeters: currentLocations.accuracyMeters,
        capturedAt: currentLocations.capturedAt,
        receivedAt: currentLocations.receivedAt,
      })
      .from(currentLocations)
      .innerJoin(users, eq(users.id, currentLocations.userId))
      .innerJoin(
        siteMemberships,
        and(
          eq(siteMemberships.siteId, currentLocations.siteId),
          eq(siteMemberships.userId, currentLocations.userId),
        ),
      )
      .innerJoin(attendances, eq(attendances.id, currentLocations.attendanceId))
      .where(
        and(
          eq(currentLocations.siteId, siteId),
          eq(attendances.workDate, workDateAt(now)),
          isNull(attendances.checkedOutAt),
          gt(
            currentLocations.receivedAt,
            new Date(now.getTime() - locationFreshnessMs),
          ),
          gt(
            currentLocations.capturedAt,
            new Date(now.getTime() - locationFreshnessMs),
          ),
        ),
      )
      .orderBy(users.name, users.id);
    return {
      center:
        site.latitude === null || site.longitude === null
          ? null
          : { latitude: site.latitude, longitude: site.longitude },
      generatedAt: now,
      locations,
    };
  }
}
