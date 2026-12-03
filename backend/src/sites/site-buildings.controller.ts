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
import { z } from 'zod';
import { AuthGuard, type AuthenticatedRequest } from '../auth/auth.guard.js';
import { DatabaseService } from '../database.service.js';
import { siteBuildings } from '../database/site-building-schema.js';
import { requireSiteForeman } from './site-access.js';
import { sanitizeSiteImage } from './site-image.js';
import { inputFor } from './sites.schemas.js';

const coordinate = (min: number, max: number) =>
  z.string().trim().min(1).pipe(z.coerce.number<string>().min(min).max(max));
const buildingInput = z.strictObject({
  name: z.string().trim().min(1).max(50),
  latitude: coordinate(-90, 90),
  longitude: coordinate(-180, 180),
  radiusMeters: coordinate(5, 500),
});
const metadata = {
  id: siteBuildings.id,
  name: siteBuildings.name,
  latitude: siteBuildings.latitude,
  longitude: siteBuildings.longitude,
  radiusMeters: siteBuildings.radiusMeters,
  updatedAt: siteBuildings.updatedAt,
};
const buildingWhere = (siteId: string, id: string) =>
  and(eq(siteBuildings.siteId, siteId), eq(siteBuildings.id, id));

@Controller('sites/:siteId/buildings')
@UseGuards(AuthGuard)
export class SiteBuildingsController {
  constructor(private readonly database: DatabaseService) {}

  private async authorize(rawSiteId: string, request: AuthenticatedRequest) {
    const siteId = inputFor(z.uuid(), rawSiteId);
    await requireSiteForeman(this.database.db, siteId, request.user.id);
    return siteId;
  }

  @Get()
  @Header('Cache-Control', 'private, no-store')
  async list(
    @Param('siteId') rawSiteId: string,
    @Req() request: AuthenticatedRequest,
  ) {
    const siteId = await this.authorize(rawSiteId, request);
    const buildings = await this.database.db
      .select(metadata)
      .from(siteBuildings)
      .where(eq(siteBuildings.siteId, siteId))
      .orderBy(siteBuildings.name, siteBuildings.id);
    return { buildings };
  }

  @Put(':id')
  @Header('Cache-Control', 'private, no-store')
  @UseInterceptors(
    FileInterceptor('file', {
      limits: { fileSize: 5 * 1024 * 1024, files: 1, fields: 4 },
    }),
  )
  async save(
    @Param('siteId') rawSiteId: string,
    @Param('id') rawId: string,
    @Req() request: AuthenticatedRequest,
    @Body() body: unknown,
    @UploadedFile() file?: { buffer: Buffer },
  ) {
    const siteId = await this.authorize(rawSiteId, request);
    const id = inputFor(z.uuid(), rawId);
    const details = { ...inputFor(buildingInput, body), updatedAt: new Date() };
    const db = this.database.db;
    if (!file?.buffer.length) {
      const [building] = await db
        .update(siteBuildings)
        .set(details)
        .where(buildingWhere(siteId, id))
        .returning(metadata);
      if (!building) throw new BadRequestException('동 사진을 선택해 주세요.');
      return { building };
    }
    const { bytes } = await sanitizeSiteImage(file.buffer);
    const [building] = await db
      .insert(siteBuildings)
      .values({ ...details, id, siteId, bytes })
      .onConflictDoUpdate({
        target: siteBuildings.id,
        set: { ...details, bytes },
        setWhere: eq(siteBuildings.siteId, siteId),
      })
      .returning(metadata);
    if (!building) throw new NotFoundException();
    return { building };
  }

  @Get(':id/image')
  @Header('Cache-Control', 'private, no-store')
  @Header('X-Content-Type-Options', 'nosniff')
  async image(
    @Param('siteId') rawSiteId: string,
    @Param('id') rawId: string,
    @Req() request: AuthenticatedRequest,
    @Res() response: Response,
  ) {
    const siteId = await this.authorize(rawSiteId, request);
    const id = inputFor(z.uuid(), rawId);
    const [building] = await this.database.db
      .select({ bytes: siteBuildings.bytes })
      .from(siteBuildings)
      .where(buildingWhere(siteId, id));
    if (!building) throw new NotFoundException();
    response.type('image/png').send(building.bytes);
  }

  @Delete(':id')
  @HttpCode(204)
  async remove(
    @Param('siteId') rawSiteId: string,
    @Param('id') rawId: string,
    @Req() request: AuthenticatedRequest,
  ) {
    const siteId = await this.authorize(rawSiteId, request);
    const id = inputFor(z.uuid(), rawId);
    await this.database.db
      .delete(siteBuildings)
      .where(buildingWhere(siteId, id));
  }
}
