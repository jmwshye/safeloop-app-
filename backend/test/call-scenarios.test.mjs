// 호출 흐름 시나리오 실행기.
// call-scenarios.json의 상황을 실제 IncidentService와 PostgreSQL에 가상 시계로 재생하고,
// 누가·언제·어떤 근거로 호출됐는지를 기대값과 비교한다. 폰·FCM·실제 GPS는 포함하지 않는다.
import 'reflect-metadata';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { NestFactory } from '@nestjs/core';
import { drizzle } from 'drizzle-orm/node-postgres';
import { migrate } from 'drizzle-orm/node-postgres/migrator';
import { Pool } from 'pg';
import { AppModule } from '../dist/app.module.js';
import { IncidentService } from '../dist/incidents/incident.service.js';
import { IncidentWorker } from '../dist/incidents/incident.worker.js';
import { PushSender } from '../dist/notifications/push-sender.js';

const scenarios = JSON.parse(
  readFileSync(new URL('./call-scenarios.json', import.meta.url), 'utf8'),
);
const only = process.env.CALL_SCENARIO;
// 위도 0.00001도는 약 1.11m, 위도 37도에서 경도 0.00001도는 약 0.89m.
const north = (meters) => 37 + meters / 111_195;
const east = (meters) => 127 + meters / 88_804;

function expand(s) {
  const people = [...(s.people ?? [])];
  const crowd = s.crowd;
  for (let i = 0; crowd && i < crowd.count; i++)
    people.push({
      name: 'w' + (i + 1),
      zone: crowd.zone ?? 'B',
      at: crowd.from + i * crowd.step,
    });
  return people;
}

const url = process.env.TEST_DATABASE_URL;
test(
  '호출 흐름 시나리오',
  { skip: url ? false : 'TEST_DATABASE_URL 지정 시 실행', timeout: 300000 },
  async (t) => {
    const dbName = decodeURIComponent(new URL(url).pathname.slice(1));
    assert.ok(dbName.endsWith('_test'));
    const db = new Pool({
      connectionString: url,
      connectionTimeoutMillis: 5000,
    });
    const previous = process.env.DATABASE_URL;
    process.env.DATABASE_URL = url;
    const userIds = [],
      siteIds = [],
      results = [];
    let app;
    t.after(async () => {
      try {
        await app?.close();
        for (const siteId of siteIds) {
          await db.query('DELETE FROM incidents WHERE site_id=$1', [siteId]);
          await db.query('DELETE FROM attendances WHERE site_id=$1', [siteId]);
          await db.query('DELETE FROM sites WHERE id=$1', [siteId]);
        }
        await db.query('DELETE FROM users WHERE id=ANY($1::uuid[])', [userIds]);
      } finally {
        await db.end();
        if (previous === undefined) delete process.env.DATABASE_URL;
        else process.env.DATABASE_URL = previous;
        if (process.env.CALL_SCENARIO_REPORT)
          writeFileSync(
            process.env.CALL_SCENARIO_REPORT,
            JSON.stringify(results, null, 2),
          );
      }
    });
    await migrate(drizzle(db), {
      migrationsFolder: fileURLToPath(new URL('../drizzle', import.meta.url)),
    });
    let clock = 0;
    t.mock.method(IncidentWorker.prototype, 'onModuleInit', () => {});
    t.mock.method(IncidentService.prototype, 'now', () => new Date(clock));
    t.mock.method(PushSender.prototype, 'send', async () => ({
      accepted: true,
      invalidTokens: [],
    }));
    app = await NestFactory.createApplicationContext(AppModule, {
      logger: false,
    });
    const service = app.get(IncidentService);
    const addUser = async (name) => {
      const id = randomUUID();
      userIds.push(id);
      await db.query(
        'INSERT INTO users(id,name,email,password_hash) values ($1,$2,$3,$4)',
        [id, name, id + '@example.com', 'unused'],
      );
      return id;
    };

    async function play(s, index) {
      const t0 = Date.parse('2026-10-30T01:00:00Z') + index * 3_600_000;
      const at = (sec) => t0 + sec * 1000;
      const siteId = randomUUID();
      siteIds.push(siteId);
      const people = expand(s);
      const zone = s.zone ?? 'A';
      const workerId = await addUser(s.id + ' 작업자');
      const foremanId = await addUser(s.id + ' 반장');
      const name = new Map([[foremanId, 'foreman']]);
      await db.query(
        'insert into sites(id,name,code,foreman_user_id) values($1,$2,$3,$4)',
        [siteId, s.id, siteId.slice(0, 8).toUpperCase(), foremanId],
      );
      const shifts = new Map();
      const join = async (userId, p, order) => {
        if (userId !== foremanId)
          await db.query(
            "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공',$3)",
            [siteId, userId, p.zone ?? 'A'],
          );
        const {
          rows: [shift],
        } = await db.query(
          `insert into attendances(user_id,site_id,work_date,checked_in_at,zone,high_risk_task,high_risk_started_at,checked_out_at)
           values($1,$2,'2026-10-30',$3,$4,$5,$6,$7) returning id`,
          [
            userId,
            siteId,
            new Date(at(-3600 + order)),
            p.zone ?? 'A',
            p.highRisk ? 'scaffold' : null,
            p.highRisk ? new Date(at(-600)) : null,
            p.off ? new Date(at(-60)) : null,
          ],
        );
        shifts.set(userId, shift.id);
      };
      for (const [i, p] of people.entries()) {
        p.id = p.foreman ? foremanId : await addUser(s.id + ' ' + p.name);
        name.set(p.id, p.name);
        await join(p.id, p, i + 1);
        if (p.distress)
          await db.query(
            `insert into incidents(worker_id,site_id,foreman_id,zone,source,status,created_at)
             values($1,$2,$3,$4,'manual_help','calling',$5)`,
            [p.id, siteId, foremanId, p.zone ?? 'A', new Date(at(-600))],
          );
      }
      const who = (label) => {
        if (label === 'worker') return workerId;
        if (label === 'foreman') return foremanId;
        const person = people.find((p) => p.name === label);
        assert.ok(person, s.id + ': 모르는 사람 ' + label);
        return person.id;
      };
      await join(workerId, { zone }, 0);
      const buddy = people.find((p) => p.buddy);
      if (buddy)
        await db.query('update attendances set buddy_user_id=$1 where id=$2', [
          buddy.id,
          shifts.get(workerId),
        ]);

      // 폰마다 전송 주기와 위상이 다르다. 가장 최근 전송 시점의 좌표만 서버에 남는다.
      async function reportLocations(sec) {
        for (const p of people) {
          if (p.at == null || p.off || p.gone) continue;
          const every = (p.every ?? 5000) / 1000;
          const phase = (p.phase ?? 3000) / 1000;
          const sentAt = phase + Math.floor((sec - phase) / every) * every;
          if (p.sentAt === sentAt) continue;
          p.sentAt = sentAt;
          const spot = (p.moves ?? [])
            .filter((m) => m.t <= sentAt)
            .reduce((_, m) => m, p);
          const captured = new Date(at(sentAt) + (p.skewMs ?? 0));
          await db.query(
            `insert into shift_locations(attendance_id,latitude,longitude,accuracy_meters,captured_at,received_at)
             values ($1,$2,$3,$4,$5,$5)
             on conflict (attendance_id) do update set latitude=excluded.latitude, longitude=excluded.longitude,
               accuracy_meters=excluded.accuracy_meters, captured_at=excluded.captured_at, received_at=excluded.received_at`,
            [
              shifts.get(p.id),
              north(spot.at),
              east(spot.east ?? 0),
              p.accuracy ?? 5,
              captured,
            ],
          );
        }
      }

      const log = {
        calls: [],
        unconfirmed: [],
        status: [],
        accepts: [],
        errors: [],
      };
      const seen = new Set(),
        flagged = new Set();
      let incidentId, lastStatus;
      async function snapshot(sec) {
        if (!incidentId) return;
        const { rows } = await db.query(
          `select user_id, role, basis, distance_meters, delivery_unconfirmed_at
             from incident_recipients where incident_id=$1 order by requested_at, role`,
          [incidentId],
        );
        for (const r of rows) {
          if (!seen.has(r.user_id)) {
            seen.add(r.user_id);
            log.calls.push({
              who: name.get(r.user_id),
              t: sec,
              role: r.role,
              basis: r.basis,
              distance: r.distance_meters,
            });
          }
          if (r.delivery_unconfirmed_at && !flagged.has(r.user_id)) {
            flagged.add(r.user_id);
            log.unconfirmed.push({ who: name.get(r.user_id), t: sec });
          }
        }
        const {
          rows: [incident],
        } = await db.query(
          'select status, responder_id from incidents where id=$1',
          [incidentId],
        );
        if (incident.status !== lastStatus) {
          lastStatus = incident.status;
          log.status.push({ t: sec, status: incident.status });
        }
        log.final = {
          status: incident.status,
          responder: incident.responder_id
            ? name.get(incident.responder_id)
            : null,
        };
      }
      const act = {
        accept: (id) => service.answerCall(id, incidentId, true),
        decline: (id) => service.answerCall(id, incidentId, false),
        receipt: (id) => service.receipt(id, incidentId, { stage: 'received' }),
        okay: () =>
          service.workerReply(workerId, incidentId, {
            requestId: randomUUID(),
            response: 'okay',
          }),
        help: () =>
          service.workerReply(workerId, incidentId, {
            requestId: randomUUID(),
            response: 'help_needed',
          }),
        checkout: async (id) => {
          people.find((p) => p.id === id).gone = true;
          await db.query(
            'update attendances set checked_out_at=$1 where id=$2',
            [new Date(clock), shifts.get(id)],
          );
        },
        highRisk: (id) =>
          db.query(
            "update attendances set high_risk_task='ladder', high_risk_started_at=$1 where id=$2",
            [new Date(clock), shifts.get(id)],
          ),
      };

      const origin = s.origin === undefined ? {} : s.origin;
      for (let sec = 0; sec <= s.end; sec++) {
        clock = at(sec);
        await reportLocations(sec);
        if (sec === 0) {
          const created = await service.create(workerId, {
            siteId,
            requestId: randomUUID(),
            source: s.source ?? 'abnormal_movement',
            ...(origin
              ? {
                  location: {
                    latitude: north(0),
                    longitude: east(0),
                    accuracyMeters: origin.accuracy ?? 5,
                    ...(origin.noTime
                      ? {}
                      : {
                          capturedAt: new Date(
                            t0 - (origin.ageMs ?? 1000),
                          ).toISOString(),
                        }),
                  },
                }
              : {}),
          });
          incidentId = created.incident.id;
        }
        // 운영 서버의 1초 주기 처리와 같다.
        await service.processDue();
        await snapshot(sec);
        for (const step of (s.actions ?? []).filter((a) => a.t === sec)) {
          const targets = [].concat(step.who ?? 'worker');
          const outcome = await Promise.allSettled(
            targets.map((label) => act[step.do](who(label))),
          );
          if (step.do === 'accept' && targets.length > 1)
            log.accepts.push({
              t: sec,
              ok: outcome.filter((o) => o.status === 'fulfilled').length,
              of: targets.length,
            });
          else
            for (const [i, o] of outcome.entries())
              if (o.status === 'rejected')
                log.errors.push({
                  t: sec,
                  who: targets[i],
                  do: step.do,
                  code: o.reason?.code ?? String(o.reason),
                });
          await snapshot(sec);
        }
      }
      return log;
    }

    for (const [index, s] of scenarios.entries()) {
      if (only && s.id !== only) continue;
      await t.test(s.id + ' · ' + s.title, async (t) => {
        const log = await play(s, index);
        const called = log.calls.filter((c) => c.role !== 'foreman');
        const summary = {
          id: s.id,
          title: s.title,
          calls: called.map((c) => [c.who, c.t, c.basis, c.distance]),
          foremanAt: log.calls.find((c) => c.role === 'foreman')?.t ?? null,
          unconfirmed: log.unconfirmed,
          status: log.status,
          accepts: log.accepts,
          errors: log.errors,
          final: log.final,
        };
        results.push(summary);
        t.diagnostic(JSON.stringify(summary));
        const e = s.expect;
        assert.deepEqual(
          called.map((c) => [c.who, c.t, c.basis]),
          e.calls,
          '호출 순서·시각·근거',
        );
        for (const [label, meters] of Object.entries(e.distance ?? {}))
          assert.ok(
            Math.abs(called.find((c) => c.who === label).distance - meters) <=
              1,
            label + ' 거리',
          );
        for (const [label, role] of Object.entries(e.roles ?? {}))
          assert.equal(called.find((c) => c.who === label).role, role);
        if ('foremanAt' in e) assert.equal(summary.foremanAt, e.foremanAt);
        assert.equal(log.final.status, e.status, '최종 상태');
        if ('responder' in e) assert.equal(log.final.responder, e.responder);
        if (e.unconfirmed)
          assert.deepEqual(
            log.unconfirmed
              .filter((u) => u.who !== 'foreman')
              .map((u) => [u.who, u.t]),
            e.unconfirmed,
            '전달 미확인 표시',
          );
        if (e.accepts) assert.deepEqual(log.accepts, e.accepts);
        assert.deepEqual(
          log.errors.map((x) => [x.who, x.do, x.code]),
          e.errors ?? [],
        );
      });
    }
  },
);
