import { Module } from '@nestjs/common';
import { AuthModule } from '../auth/auth.module.js';
import { DatabaseModule } from '../database.module.js';
import { SitesController } from './sites.controller.js';
import { SitesService } from './sites.service.js';
import { SiteLocationsService } from './site-locations.service.js';
import { FloorPlansController } from './floor-plans.controller.js';

import { SiteBuildingsController } from './site-buildings.controller.js';

@Module({
  imports: [AuthModule, DatabaseModule],
  controllers: [SitesController, FloorPlansController, SiteBuildingsController],
  providers: [SitesService, SiteLocationsService],
})
export class SitesModule {}
