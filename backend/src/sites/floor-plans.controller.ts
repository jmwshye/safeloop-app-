import {
  BadRequestException,
  Body,
  Controller,
  Delete,
  Get,
  Header,
  HttpCode,
  NotFoundException,
  Param,
  Put,
  Req,
  Res,
  UploadedFile,
  UseGuards,
  UseInterceptors,
} from '@nestjs/common';
import { FileInterceptor } from '@nestjs/platform-express';
import { and, eq } from 'drizzle-orm';
import type { Response } from 'express';
import { sanitizeSiteImage } from './site-image.js';
import { z } from 'zod';
import { AuthGuard, type AuthenticatedRequest } from '../auth/auth.guard.js';
import { DatabaseService } from '../database.service.js';
import { floorPlans } from '../database/floor-plan-schema.js';
import { requireSiteForeman } from './site-access.js';
import { inputFor } from './sites.schemas.js';

const siteIdInput = z.uuid();
const floorInput = z.coerce
  .number()
  .int()
  .min(-5)
  .max(100)
  .refine((floor) => floor !== 0);
const planInput = z.strictObject({
  widthMeters: z.coerce.number().min(5).max(1000),
});
const metadata = {
  floor: floorPlans.floor,
  widthMeters: floorPlans.widthMeters,
  pixelWidth: floorPlans.pixelWidth,
  pixelHeight: floorPlans.pixelHeight,
  updatedAt: floorPlans.updatedAt,
};

@Controller('sites/:siteId/floor-plans')
@UseGuards(AuthGuard)
export class FloorPlansController {
  constructor(private readonly database: DatabaseService) {}

  @Get()
  @Header('Cache-Control', 'private, no-store')
  async list(
    @Param('siteId') id: string,
    @Req() request: AuthenticatedRequest,
  ) {
    const siteId = inputFor(siteIdInput, id);
    const db = this.database.db;
    await requireSiteForeman(db, siteId, request.user.id);
    const plans = await db
      .select(metadata)
      .from(floorPlans)
      .where(eq(floorPlans.siteId, siteId))
      .orderBy(floorPlans.floor);
    return { plans };
  }

  @Put(':floor')
  @Header('Cache-Control', 'private, no-store')
  @UseInterceptors(
    FileInterceptor('file', {
      limits: { fileSize: 5 * 1024 * 1024, files: 1, fields: 1 },
    }),
  )
  async save(
    @Param('siteId') id: string,
    @Param('floor') value: string,
    @Req() request: AuthenticatedRequest,
    @Body() body: unknown,
    @UploadedFile() file?: { buffer: Buffer },
  ) {
    const siteId = inputFor(siteIdInput, id);
    const floor = inputFor(floorInput, value);
    const { widthMeters } = inputFor(planInput, body);
    const db = this.database.db;
    await requireSiteForeman(db, siteId, request.user.id);
    if (!file?.buffer.length)
      throw new BadRequestException('도면 파일을 선택해 주세요.');

    const image = await sanitizeSiteImage(file.buffer);
    const plan = {
      siteId,
      floor,
      widthMeters,
      ...image,
      updatedAt: new Date(),
    };
    const [saved] = await db
      .insert(floorPlans)
      .values(plan)
      .onConflictDoUpdate({
        target: [floorPlans.siteId, floorPlans.floor],
        set: plan,
      })
      .returning(metadata);
    return { plan: saved };
  }

  @Get(':floor/image')
  @Header('Cache-Control', 'private, no-store')
  @Header('X-Content-Type-Options', 'nosniff')
  async image(
    @Param('siteId') id: string,
    @Param('floor') value: string,
    @Req() request: AuthenticatedRequest,
    @Res() response: Response,
  ) {
    const siteId = inputFor(siteIdInput, id);
    const floor = inputFor(floorInput, value);
    const db = this.database.db;
    await requireSiteForeman(db, siteId, request.user.id);
    const [plan] = await db
      .select({ bytes: floorPlans.bytes })
      .from(floorPlans)
      .where(and(eq(floorPlans.siteId, siteId), eq(floorPlans.floor, floor)));
    if (!plan) throw new NotFoundException();
    response.type('image/png').send(plan.bytes);
  }

  @Delete(':floor')
  @Header('Cache-Control', 'private, no-store')
  @HttpCode(204)
  async remove(
    @Param('siteId') id: string,
    @Param('floor') value: string,
    @Req() request: AuthenticatedRequest,
  ) {
    const siteId = inputFor(siteIdInput, id);
    const floor = inputFor(floorInput, value);
    const db = this.database.db;
    await requireSiteForeman(db, siteId, request.user.id);
    await db
      .delete(floorPlans)
      .where(and(eq(floorPlans.siteId, siteId), eq(floorPlans.floor, floor)));
  }
}
