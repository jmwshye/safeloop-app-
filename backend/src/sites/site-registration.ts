import { randomBytes } from 'node:crypto';
import type { DatabaseService } from '../database.service.js';
import { siteMemberships, sites } from '../database/schema.js';

export async function insertForemanSite(
  transaction: Pick<DatabaseService['db'], 'insert'>,
  foremanUserId: string,
  fields: Omit<typeof sites.$inferInsert, 'code' | 'foremanUserId'>,
) {
  for (;;) {
    const [site] = await transaction
      .insert(sites)
      .values({
        ...fields,
        foremanUserId,
        code: randomBytes(6).toString('hex').toUpperCase(),
      })
      .onConflictDoNothing({ target: sites.code })
      .returning({ id: sites.id, name: sites.name, code: sites.code });
    if (!site) continue;
    await transaction
      .insert(siteMemberships)
      .values({ siteId: site.id, userId: foremanUserId });
    return site;
  }
}
