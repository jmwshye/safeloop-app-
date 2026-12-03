import 'reflect-metadata';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { test } from 'node:test';
import { NestFactory } from '@nestjs/core';
import { drizzle } from 'drizzle-orm/node-postgres';
import { migrate } from 'drizzle-orm/node-postgres/migrator';
import { Pool } from 'pg';
import sharp from 'sharp';
import { AppModule } from '../dist/app.module.js';
import { AuthService } from '../dist/auth/auth.service.js';
import { configureHttp } from '../dist/http.js';

const url = process.env.TEST_DATABASE_URL;

test(
  '작업자 2명의 최신 위치와 안전 기록을 현장 관리자만 조회한다',
  { skip: !url, timeout: 30_000 },
  async (t) => {
    assert.match(new URL(url).pathname, /_test$/);
    process.env.DATABASE_URL = url;
    const pool = new Pool({ connectionString: url });
    const users = [];
    let siteId, app;
    t.after(async () => {
      try {
        await app?.close();
        if (siteId) {
          await pool.query('DELETE FROM attendances WHERE site_id=$1', [
            siteId,
          ]);
          await pool.query('DELETE FROM sites WHERE id=$1', [siteId]);
        }
        await pool.query('DELETE FROM users WHERE id=ANY($1::uuid[])', [users]);
      } finally {
        await pool.end();
      }
    });
    await migrate(drizzle(pool), { migrationsFolder: 'drizzle' });
    app = await NestFactory.create(AppModule, { logger: false });
    configureHttp(app);
    await app.listen(0, '127.0.0.1');
    const base = await app.getUrl();
    const auth = app.get(AuthService);
    const actor = async (name) => {
      const email = randomUUID() + '@example.test';
      const password = 'LocalTestPassword';
      const { user } = await auth.signup({ name, email, password });
      users.push(user.id);
      return {
        id: user.id,
        token: (await auth.login({ email, password })).accessToken,
      };
    };
    const call = async (who, method, path, body, status = 200) => {
      const response = await fetch(base + path, {
        method,
        headers: {
          Authorization: 'Bearer ' + who.token,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify(body),
      });
      assert.equal(response.status, status, method + ' ' + path);
      if (status === 200)
        assert.equal(response.headers.get('cache-control'), 'no-store');
      return response.json();
    };
    const foreman = await actor('위치 시험 반장');
    const first = await actor('위치 시험 작업자 A');
    const second = await actor('위치 시험 작업자 B');
    const outsider = await actor('다른 현장 반장');
    const { site } = await call(
      foreman,
      'POST',
      '/sites',
      { name: '안전고리 검증 현장' },
      201,
    );
    siteId = site.id;
    const locationPath = '/sites/' + siteId + '/locations';
    const shifts = [];
    for (const worker of [first, second]) {
      await call(
        worker,
        'POST',
        '/sites/' + siteId + '/join',
        { code: site.code },
        201,
      );
      await call(worker, 'PUT', '/sites/' + siteId + '/profile', {
        occupation: '목공',
        zone: '검증 구역',
      });
      const { attendance } = await call(
        worker,
        'POST',
        '/attendances',
        { siteId },
        201,
      );
      shifts.push(attendance.id);
      assert.equal(attendance.buddyUserId, foreman.id);
    }
    const buildingsPath = '/sites/' + siteId + '/buildings';
    const buildingUrl = buildingsPath + '/' + randomUUID();
    const photo = await sharp({
      create: { width: 2, height: 2, channels: 3, background: 'white' },
    })
      .png()
      .toBuffer();
    function buildingForm(file) {
      const body = new FormData();
      for (const [key, value] of Object.entries({
        name: '101동',
        latitude: '37.54',
        longitude: '127.05',
        radiusMeters: '25',
      }))
        body.set(key, value);
      if (file)
        body.set(
          'file',
          new Blob([file], { type: 'image/png' }),
          'building.png',
        );
      return body;
    }
    const buildingRequest = (who, method, path, body) =>
      fetch(base + path, {
        method,
        headers: { Authorization: 'Bearer ' + who.token },
        body,
      });
    assert.equal(
      (await buildingRequest(first, 'GET', buildingsPath)).status,
      403,
    );
    assert.equal(
      (await buildingRequest(outsider, 'PUT', buildingUrl, buildingForm(photo)))
        .status,
      403,
    );
    assert.equal(
      (await buildingRequest(foreman, 'PUT', buildingUrl, buildingForm()))
        .status,
      400,
    );
    const created = await buildingRequest(
      foreman,
      'PUT',
      buildingUrl,
      buildingForm(photo),
    );
    assert.equal(created.status, 200);
    assert.equal((await created.json()).building.name, '101동');
    assert.equal(
      (await buildingRequest(foreman, 'PUT', buildingUrl, buildingForm()))
        .status,
      200,
    );
    const buildingList = await buildingRequest(foreman, 'GET', buildingsPath);
    assert.deepEqual(
      (await buildingList.json()).buildings.map(({ name, radiusMeters }) => [
        name,
        radiusMeters,
      ]),
      [['101동', 25]],
    );
    assert.equal(
      (await buildingRequest(first, 'GET', buildingUrl + '/image')).status,
      403,
    );
    const image = await buildingRequest(foreman, 'GET', buildingUrl + '/image');
    assert.equal(image.headers.get('content-type'), 'image/png');
    assert.equal(
      (await sharp(Buffer.from(await image.arrayBuffer())).metadata()).width,
      2,
    );
    assert.equal(
      (await buildingRequest(foreman, 'DELETE', buildingUrl)).status,
      204,
    );
    assert.equal(
      (await buildingRequest(foreman, 'GET', buildingUrl + '/image')).status,
      404,
    );

    const fix = {
      latitude: 37.54,
      longitude: 127.05,
      accuracyMeters: 12,
      capturedAt: new Date().toISOString(),
    };
    const firstFix = { ...fix, attendanceId: shifts[0] };
    await call(
      first,
      'PUT',
      locationPath + '/current',
      { ...firstFix, latitude: 91 },
      400,
    );
    await call(
      first,
      'PUT',
      locationPath + '/current',
      { ...firstFix, capturedAt: new Date(Date.now() - 120_000).toISOString() },
      400,
    );
    await call(
      first,
      'PUT',
      locationPath + '/current',
      { ...firstFix, attendanceId: shifts[1] },
      409,
    );
    assert.equal(
      (await call(first, 'PUT', locationPath + '/current', firstFix)).updated,
      true,
    );
    assert.equal(
      (
        await call(first, 'PUT', locationPath + '/current', {
          ...firstFix,
          latitude: 37.55,
        })
      ).updated,
      false,
    );
    await call(second, 'PUT', locationPath + '/current', {
      ...fix,
      latitude: 37.5401,
      attendanceId: shifts[1],
    });
    const buddy = async (worker, shift) =>
      (await call(worker, 'GET', '/attendances/' + shift + '/context')).buddy
        .userId;
    assert.equal(await buddy(first, shifts[0]), second.id);
    assert.equal(await buddy(second, shifts[1]), first.id);
    await call(first, 'GET', locationPath, undefined, 403);
    await call(outsider, 'GET', locationPath, undefined, 403);
    await call(outsider, 'PUT', locationPath + '/current', firstFix, 403);
    const { locations } = await call(foreman, 'GET', locationPath);
    assert.deepEqual(
      locations.map(({ latitude }) => latitude),
      [37.54, 37.5401],
    );
    await call(second, 'PUT', locationPath + '/current', {
      ...fix,
      attendanceId: shifts[1],
      latitude: 37.55,
      capturedAt: new Date().toISOString(),
    });
    assert.equal(await buddy(first, shifts[0]), foreman.id);
    assert.equal(await buddy(second, shifts[1]), foreman.id);
    await call(second, 'PUT', locationPath + '/current', {
      ...fix,
      attendanceId: shifts[1],
      latitude: 37.5401,
      capturedAt: new Date().toISOString(),
    });
    assert.equal(await buddy(first, shifts[0]), second.id);
    const timeline = await call(
      foreman,
      'GET',
      '/sites/' + siteId + '/timeline?scope=site',
    );
    assert.ok(timeline.events.length >= 2);
    await pool.query(
      "UPDATE current_locations SET received_at=NOW() - INTERVAL '3 minutes' WHERE user_id=$1",
      [first.id],
    );
    assert.deepEqual(
      (await call(foreman, 'GET', locationPath)).locations.map(
        ({ userId }) => userId,
      ),
      [second.id],
    );
    await call(second, 'PUT', '/attendances/' + shifts[1] + '/checkout', {});
    assert.equal(await buddy(first, shifts[0]), foreman.id);
    assert.deepEqual((await call(foreman, 'GET', locationPath)).locations, []);
    await call(
      second,
      'PUT',
      locationPath + '/current',
      { ...fix, attendanceId: shifts[1] },
      409,
    );
  },
);
