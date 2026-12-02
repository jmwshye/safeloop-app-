import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { appendFileSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { Pool } from 'pg';
import { hashPassword } from '../dist/auth/password-hasher.js';

const [mode, runDir] = process.argv.slice(2);
const url = new URL(process.env.DATABASE_URL);
assert.equal(url.hostname, '127.0.0.1');
assert.equal(url.port, '54822');
assert.equal(url.pathname, '/motion_integration_test');
const db = new Pool({ connectionString: url.href, connectionTimeoutMillis: 3000 });
const file = name => join(runDir, name);
const write = (name, value) => writeFileSync(file(name), JSON.stringify(value, null, 2));

async function seed(label) {
  const siteId = randomUUID(), workerId = randomUUID(), buddyId = randomUUID(), foremanId = randomUUID();
  const password = randomBytes(12).toString('hex').slice(0, 20);
  const email = `${label}@motion.test`;
  const buddyEmail = `${label}-buddy@motion.test`;
  const buddyPassword = randomBytes(12).toString('hex').slice(0, 20);
  await db.query('insert into users(id,name,email,password_hash) values ($1,$2,$3,$4)', [
    workerId, label, email, await hashPassword(password),
  ]);
  await db.query('insert into users(id,name,email,password_hash) values ($1,$2,$3,$4),($5,$6,$7,$8)', [
    buddyId, 'buddy', buddyEmail, await hashPassword(buddyPassword),
    foremanId, 'foreman', `${foremanId}@motion.test`, 'fixture-only-no-login',
  ]);
  await db.query('insert into sites(id,name,code,foreman_user_id) values ($1,$2,$3,$4)',
    [siteId, label, siteId.slice(0, 8).toUpperCase(), foremanId]);
  let attendanceId;
  for (const id of [buddyId, workerId]) {
    await db.query("insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'worker','A')", [siteId, id]);
    const result = await db.query(
      `insert into attendances(user_id,site_id,work_date,checked_in_at,zone,buddy_user_id)
       values($1,$2,(now() at time zone 'Asia/Seoul')::date,now(),'A',$3) returning id`,
      [id, siteId, id === workerId ? buddyId : workerId]);
    if (id === workerId) attendanceId = result.rows[0].id;
  }
  return { siteId, workerId, buddyId, foremanId, attendanceId, email, password, buddyEmail, buddyPassword };
}

const load = name => JSON.parse(readFileSync(file(name), 'utf8'));
// 위치 시나리오: 작업자 폰은 에뮬레이터 GPS(기준점)를 쓰고, 폰이 없는 두 동료의 위치는 여기서 넣는다.
const locationMode = process.env.MOTION_LOCATION === '1';
const origin = { latitude: 37.5, longitude: 127.0 };
const north = meters => origin.latitude + meters / 111_195;
async function addNearColleague(fixture) {
  const nearId = randomUUID();
  await db.query('insert into users(id,name,email,password_hash) values ($1,$2,$3,$4)',
    [nearId, 'near', `${nearId}@motion.test`, 'fixture-only-no-login']);
  await db.query("insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'worker','B')", [fixture.siteId, nearId]);
  const shift = await db.query(
    `insert into attendances(user_id,site_id,work_date,checked_in_at,zone)
     values($1,$2,(now() at time zone 'Asia/Seoul')::date,now(),'B') returning id`, [nearId, fixture.siteId]);
  const buddyShift = await db.query('select id from attendances where site_id=$1 and user_id=$2', [fixture.siteId, fixture.buddyId]);
  return { ...fixture, nearId, nearAttendanceId: shift.rows[0].id, buddyAttendanceId: buddyShift.rows[0].id,
    nearMeters: 5, buddyMeters: 80 };
}
async function refreshVirtualLocations(fixture) {
  for (const [attendanceId, meters] of [[fixture.nearAttendanceId, fixture.nearMeters], [fixture.buddyAttendanceId, fixture.buddyMeters]]) {
    await db.query(
      `insert into shift_locations(attendance_id,latitude,longitude,accuracy_meters,captured_at,received_at)
       values ($1,$2,$3,5,now()-interval '1 second',now())
       on conflict (attendance_id) do update set captured_at=excluded.captured_at, received_at=excluded.received_at`,
      [attendanceId, north(meters), origin.longitude]);
  }
}
// 여러 대 시나리오: 작업자 + 동료 3명이 모두 실제 폰이다. 위치는 각 에뮬레이터 GPS에서만 온다.
const crewMode = process.env.MOTION_CREW === '1';
const crewPlan = [
  { who: 'near', zone: 'B', meters: 6, action: 'decline' },
  { who: 'mid', zone: 'A', meters: 30, action: 'accept' },
  { who: 'buddy', zone: 'A', meters: 80, action: 'idle' },
];
async function addCrew(label, fixture) {
  const crew = [];
  for (const plan of crewPlan) {
    if (plan.who === 'buddy') {
      const shift = await db.query('select id from attendances where site_id=$1 and user_id=$2', [fixture.siteId, fixture.buddyId]);
      crew.push({ ...plan, userId: fixture.buddyId, attendanceId: shift.rows[0].id,
        email: fixture.buddyEmail, password: fixture.buddyPassword, latitude: north(plan.meters), longitude: origin.longitude });
      continue;
    }
    const userId = randomUUID(), email = `${label}-${plan.who}@motion.test`;
    const password = randomBytes(12).toString('hex').slice(0, 20);
    await db.query('insert into users(id,name,email,password_hash) values ($1,$2,$3,$4)',
      [userId, plan.who, email, await hashPassword(password)]);
    await db.query("insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'worker',$3)", [fixture.siteId, userId, plan.zone]);
    const shift = await db.query(
      `insert into attendances(user_id,site_id,work_date,checked_in_at,zone)
       values($1,$2,(now() at time zone 'Asia/Seoul')::date,now(),$3) returning id`, [userId, fixture.siteId, plan.zone]);
    crew.push({ ...plan, userId, attendanceId: shift.rows[0].id, email, password,
      latitude: north(plan.meters), longitude: origin.longitude });
  }
  return { ...fixture, origin, crew };
}
async function observeCrew(fixture) {
  const people = [{ who: 'worker', attendanceId: fixture.attendanceId }, ...fixture.crew];
  const last = new Map(), previous = new Map();
  for (;;) {
    const { rows: sent } = await db.query(
      `select attendance_id, latitude, longitude, accuracy_meters, captured_at, received_at
         from shift_locations where attendance_id=any($1::uuid[])`, [people.map(person => person.attendanceId)]);
    for (const row of sent) {
      if (last.get(row.attendance_id) === String(row.captured_at)) continue;
      last.set(row.attendance_id, String(row.captured_at));
      const who = people.find(person => person.attendanceId === row.attendance_id).who;
      appendFileSync(file('locations.ndjson'), JSON.stringify({ who, ...row }) + '\n');
    }
    const { rows } = await db.query(`select i.id, i.status, clock_timestamp() as observed_at, i.responder_id,
      (select count(*)::int from incident_recipients r where r.incident_id=i.id) as recipients
      from incidents i`);
    for (const row of rows) {
      const key = row.status + '/' + row.recipients;
      if (previous.get(row.id) !== key) {
        appendFileSync(file('observations.ndjson'), JSON.stringify(row) + '\n');
        previous.set(row.id, key);
      }
    }
    await delay(200);
  }
}
async function verifyCrew() {
  const fixture = load('fixture.json')['impact-then-still'];
  const person = Object.fromEntries(fixture.crew.map(entry => [entry.who, entry]));
  const nameOf = id => id === fixture.foremanId ? 'foreman' : id === fixture.workerId ? 'worker'
    : fixture.crew.find(entry => entry.userId === id)?.who ?? id;
  const uploads = readFileSync(file('locations.ndjson'), 'utf8').trim().split('\n').filter(Boolean).map(line => JSON.parse(line));
  const { rows } = await db.query('select * from incidents order by created_at');
  const incident = rows[0];
  const recipients = incident ? (await db.query(
    `select user_id, role, basis, distance_meters, requested_at, received_at, opened_at, accepted_at, declined_at, delivery_unconfirmed_at
       from incident_recipients where incident_id=$1 order by requested_at, role`, [incident.id])).rows : [];
  const events = incident ? (await db.query(
    'select type, details, actor_id, recorded_at from audit_events where entity_id=$1 order by seq', [incident.id])).rows : [];
  const meters = row => Math.round(Math.hypot((row.latitude - origin.latitude) * 111_195, (row.longitude - origin.longitude) * 88_200) * 10) / 10;
  const phones = {};
  for (const who of ['worker', ...fixture.crew.map(entry => entry.who)]) {
    const mine = uploads.filter(row => row.who === who);
    phones[who] = { uploads: mine.length, accuracyMeters: [...new Set(mine.map(row => row.accuracy_meters))],
      metersFromWorkerFix: [...new Set(mine.map(meters))],
      intervalsMs: mine.slice(1).map((row, i) => new Date(row.captured_at) - new Date(mine[i].captured_at)),
      uploadDelayMs: mine.map(row => new Date(row.received_at) - new Date(row.captured_at)) };
  }
  const since = at => at && incident ? at - incident.created_at : null;
  const report = {
    phones,
    incident: incident && { id: incident.id, status: incident.status, responder: nameOf(incident.responder_id),
      location: incident.location, locationAgeAtDetectionMs: incident.location_captured_at && incident.created_at - incident.location_captured_at },
    recipients: recipients.map(row => ({ who: nameOf(row.user_id), role: row.role, basis: row.basis, distanceMeters: row.distance_meters,
      requestedAfterMs: since(row.requested_at), receivedAfterMs: since(row.received_at), openedAfterMs: since(row.opened_at),
      declinedAfterMs: since(row.declined_at), acceptedAfterMs: since(row.accepted_at), unconfirmedAfterMs: since(row.delivery_unconfirmed_at) })),
    events: events.map(event => ({ type: event.type, actor: event.actor_id && nameOf(event.actor_id), afterMs: since(event.recorded_at),
      recipient: event.details?.recipientId && nameOf(event.details.recipientId), basis: event.details?.basis })),
  };
  // 실패하더라도 폰이 보낸 값과 선정 결과를 먼저 남긴다.
  write('db-result.json', report);
  console.log(JSON.stringify(report, null, 2));
  for (const who of Object.keys(phones)) assert.ok(phones[who].uploads >= 1, who + ' phone never uploaded a location');
  assert.equal(rows.length, 1, 'total incidents in fresh database');
  assert.equal(incident.worker_id, fixture.workerId);
  const called = report.recipients.filter(row => row.role !== 'foreman');
  assert.deepEqual(called.map(row => row.who), ['near', 'mid'], 'call order');
  assert.ok(called.every(row => ['distance', 'distance_uncertain'].includes(row.basis)), 'calls must be ranked by distance');
  assert.ok(Math.abs(called[0].distanceMeters - person.near.meters) <= 4, 'near distance');
  assert.ok(Math.abs(called[1].distanceMeters - person.mid.meters) <= 4, 'mid distance');
  assert.ok(called[0].requestedAfterMs >= 15_000, 'called before the 15s self-check ended');
  // 푸시 없이 앱 화면으로만 받은 호출도 수신·열람이 서버에 남아야 한다.
  for (const row of called) {
    assert.ok(row.receivedAfterMs !== null, row.who + ' showed the call but no receipt was recorded');
    assert.ok(row.openedAfterMs !== null, row.who + ' opened the call but it was not recorded');
    assert.equal(row.unconfirmedAfterMs, null, row.who + ' was flagged as unconfirmed');
  }
  assert.ok(called[0].declinedAfterMs, 'near never declined');
  assert.ok(called[1].requestedAfterMs >= called[0].declinedAfterMs, 'mid was called before near declined');
  assert.ok(called[1].acceptedAfterMs, 'mid never accepted');
  assert.equal(incident.status, 'responding');
  assert.equal(incident.responder_id, person.mid.userId);
  assert.ok(!recipients.some(row => row.user_id === person.buddy.userId), 'the far buddy was called');
}

async function observe(located) {
  const previous = new Map();
  let refreshedAt = 0, lastCaptured = null;
  for (;;) {
    if (located) {
      if (Date.now() - refreshedAt >= 1000) { await refreshVirtualLocations(located); refreshedAt = Date.now(); }
      // 감시를 끄면 앱이 위치를 지우므로, 폰이 실제로 보낸 값은 도착할 때마다 따로 적어 둔다.
      const { rows: [sent] } = await db.query(
        `select latitude, longitude, accuracy_meters, captured_at, received_at, clock_timestamp() as observed_at
           from shift_locations where attendance_id=$1`, [located.attendanceId]);
      if (sent && String(sent.captured_at) !== lastCaptured) {
        appendFileSync(file('locations.ndjson'), JSON.stringify(sent) + '\n');
        lastCaptured = String(sent.captured_at);
      }
    }
    // One SELECT snapshot correlates the state and the committed recipients without advancing any timer.
    const { rows } = await db.query(`select i.id, i.status, clock_timestamp() as observed_at,
      i.escalated_at, i.created_at, i.worker_due_at,
      (select count(*)::int from incident_recipients r where r.incident_id=i.id) as recipients
      from incidents i`);
    for (const row of rows) {
      const key = row.status + '/' + row.recipients;
      if (previous.get(row.id) !== key) {
        appendFileSync(file('observations.ndjson'), JSON.stringify(row) + '\n');
        previous.set(row.id, key);
      }
    }
    await delay(200);
  }
}

async function verify(withBuddy) {
  const fixtures = load('fixture.json');
  const impact = fixtures['impact-then-still'];
  const { rows } = await db.query('select * from incidents order by created_at');
  assert.equal(rows.filter(row => row.site_id === fixtures['normal-walk'].siteId).length, 0, 'normal-walk incident count');
  assert.equal(rows.length, 1, 'total incidents in fresh database');
  const [incident] = rows;
  assert.equal(incident.site_id, impact.siteId);
  assert.equal(incident.worker_id, impact.workerId);
  assert.equal(incident.attendance_id, impact.attendanceId);
  assert.equal(incident.buddy_id, impact.buddyId);
  assert.equal(incident.source, 'abnormal_movement');
  assert.equal(incident.worker_response, null);
  assert.equal(incident.worker_responded_at, null);
  const waitMs = incident.worker_due_at - incident.created_at;
  const elapsedMs = incident.escalated_at - incident.created_at;
  assert.equal(waitMs, 15_000, 'configured response window');
  assert.ok(elapsedMs >= waitMs, 'calls began before 15s');
  const observed = readFileSync(file('observations.ndjson'), 'utf8').trim().split('\n').map(line => JSON.parse(line));
  const stages = observed.filter(row => row.id === incident.id);
  assert.equal(stages[0]?.status, 'awaiting_worker', 'did not observe the initial DB state');
  assert.equal(stages[0].recipients, 0);
  assert.ok(new Date(stages[0].observed_at) < incident.worker_due_at);
  assert.equal(stages[1]?.status, 'calling', 'did not observe the automatic transition');
  assert.equal(stages[1].recipients, 2);
  const byIncident = async sql => (await db.query(sql, [incident.id])).rows;
  const requests = await byIncident('select request_id,worker_id from incident_requests where incident_id=$1');
  assert.equal(requests.length, 1, 'one app request linked to the incident');
  assert.equal(requests[0].worker_id, impact.workerId);
  const recipients = await byIncident('select role,user_id,requested_at,received_at,opened_at,accepted_at from incident_recipients where incident_id=$1 order by role');
  assert.deepEqual(recipients.map(({role, user_id}) => [role, user_id]), [['buddy', impact.buddyId], ['foreman', impact.foremanId]]);
  assert.ok(recipients.every(row => row.requested_at >= incident.worker_due_at));
  const events = await byIncident('select seq,type,recorded_at,actor_id from audit_events where entity_id=$1 order by seq');
  assert.deepEqual(events.slice(0, 3).map(event => event.type), [
    'incident.signal_detected', 'incident.worker_unanswered', 'incident.contacts_requested',
  ]);
  const { rows: migrations } = await db.query('select count(*)::int as count from drizzle.__drizzle_migrations');
  assert.equal(migrations[0].count, 7);
  const { rows: heartbeats } = await db.query(
    'select attendance_id,state,observed_at,received_at from shift_devices where attendance_id=any($1::uuid[])',
    [Object.values(fixtures).map(fixture => fixture.attendanceId)]);
  for (const [scenario, fixture] of Object.entries(fixtures)) {
    assert.ok(heartbeats.some(row => row.attendance_id === fixture.attendanceId && row.state === 'carried'),
      scenario + ': no monitoring-service heartbeat reached the test DB');
  }
  const report = { migrations: 7, normalWalkIncidents: 0, impactThenStillIncidents: 1,
    incidentId: incident.id, requestId: requests[0].request_id, source: incident.source,
    workerResponse: incident.worker_response, waitMs, elapsedMs, stages, recipients, events, heartbeats };
  if (withBuddy) {
    const normal = fixtures['normal-walk'];
    const normalBuddies = await db.query('select count(*)::int as count from incident_recipients where user_id=$1', [normal.buddyId]);
    assert.equal(normalBuddies.rows[0].count, 0, 'normal walk called its assigned buddy');
    assert.notEqual(impact.workerId, impact.buddyId);
    assert.equal(incident.status, 'responding');
    assert.equal(incident.responder_id, impact.buddyId, 'saved responder must be the assigned buddy');
    const [buddy] = recipients;
    assert.deepEqual(recipients.filter(row => row.accepted_at).map(row => row.user_id), [impact.buddyId]);
    assert.ok(buddy.accepted_at >= buddy.requested_at, 'buddy accepted before invitation');
    assert.equal(incident.accepted_at.getTime(), buddy.accepted_at.getTime());
    const accepted = events.filter(event => event.type === 'incident.accepted');
    assert.equal(accepted.length, 1, 'the incident must have exactly one acceptance event');
    assert.equal(accepted[0].actor_id, impact.buddyId);
    assert.ok(accepted[0].seq > events[2].seq);
    const pushes = await byIncident("select id as event_id,user_id,status,sent_at from incident_pushes where incident_id=$1 and type='alert' order by user_id");
    assert.equal(pushes.length, 2);
    assert.ok(pushes.every(row => row.sent_at === null && row.status !== 'sent'), 'unexpected external push');
    report.buddyCheck = {
      normalWalkBuddyInvitations: normalBuddies.rows[0].count, impactBuddyInvitations: 1,
      incidentId: incident.id, workerId: impact.workerId, assignedBuddyId: impact.buddyId,
      savedResponderId: incident.responder_id, status: incident.status,
      requestedAt: buddy.requested_at, acceptedAt: incident.accepted_at,
      acceptedAfterInvitationMs: buddy.accepted_at - buddy.requested_at,
      acceptanceEvents: accepted.length, alertPushes: pushes,
    };
  }
  write('db-result.json', report);
  console.log(JSON.stringify(report, null, 2));
}

async function verifyLocation() {
  const fixture = load('fixture.json')['impact-then-still'];
  const { rows } = await db.query('select * from incidents order by created_at');
  const uploads = readFileSync(file('locations.ndjson'), 'utf8').trim().split('\n').filter(Boolean).map(line => JSON.parse(line));
  const incident = rows[0];
  const recipients = incident ? (await db.query(
    `select user_id, role, basis, distance_meters, requested_at, delivery_unconfirmed_at, received_at
       from incident_recipients where incident_id=$1 order by requested_at, role`, [incident.id])).rows : [];
  const events = incident ? (await db.query(
    'select type, details, recorded_at from audit_events where entity_id=$1 order by seq', [incident.id])).rows : [];
  const report = {
    appUploads: uploads.length,
    appUploadIntervalsMs: uploads.slice(1).map((row, i) => new Date(row.captured_at) - new Date(uploads[i].captured_at)),
    appAccuracyMeters: uploads.map(row => row.accuracy_meters),
    appOffsetFromFixMeters: uploads.map(row => Math.round(Math.hypot(
      (row.latitude - origin.latitude) * 111_195, (row.longitude - origin.longitude) * 88_200) * 10) / 10),
    uploadDelayMs: uploads.map(row => new Date(row.received_at) - new Date(row.captured_at)),
    incident: incident && { id: incident.id, status: incident.status, location: incident.location,
      createdAt: incident.created_at, locationCapturedAt: incident.location_captured_at,
      locationAgeAtDetectionMs: incident.location_captured_at && incident.created_at - incident.location_captured_at },
    recipients, events,
  };
  // 실패하더라도 폰이 보낸 값과 선정 결과를 먼저 남긴다.
  write('db-result.json', report);
  console.log(JSON.stringify(report, null, 2));
  assert.ok(uploads.length >= 1, 'the app never uploaded a shift location');
  assert.equal(rows.length, 1, 'total incidents in fresh database');
  assert.equal(incident.worker_id, fixture.workerId);
  assert.ok(incident.location && incident.location_captured_at, 'the incident carries no measured position');
  assert.ok(incident.location.accuracyMeters <= 10, 'emulator fix is too coarse for distance ranking');
  assert.ok(Math.abs(report.incident.locationAgeAtDetectionMs) <= 15_000, 'incident position was not measured near detection');
  const called = recipients.filter(row => row.role !== 'foreman');
  assert.deepEqual(called.map(row => [row.user_id, row.role, row.basis]), [
    [fixture.nearId, 'nearby', 'distance'], [fixture.buddyId, 'buddy', 'distance'],
  ]);
  assert.ok(Math.abs(called[0].distance_meters - fixture.nearMeters) <= 3, 'near colleague distance');
  assert.ok(Math.abs(called[1].distance_meters - fixture.buddyMeters) <= 3, 'buddy distance');
  const [near, buddy] = called;
  assert.ok(near.requested_at >= incident.worker_due_at, 'called before the 15s self-check ended');
  assert.ok(near.delivery_unconfirmed_at - near.requested_at >= 10_000, 'flagged before 10s without a receipt');
  assert.ok(buddy.requested_at >= near.delivery_unconfirmed_at, 'next candidate added before the receipt window ended');
  assert.ok(events.some(event => event.type === 'incident.contacts_requested' && event.details.recipientId === fixture.nearId && event.details.basis === 'distance'));
  assert.ok(events.some(event => event.type === 'incident.delivery_unconfirmed' && event.details.recipientId === fixture.nearId));
  assert.ok(events.some(event => event.type === 'incident.nearby_requested' && event.details.recipientId === fixture.buddyId));
  assert.ok(['calling', 'unanswered'].includes(incident.status));
}

try {
  if (mode === 'seed-watch') {
    const fixtures = {};
    for (const id of ['normal-walk', 'impact-then-still']) fixtures[id] = await seed(id);
    if (locationMode) fixtures['impact-then-still'] = await addNearColleague(fixtures['impact-then-still']);
    if (crewMode) fixtures['impact-then-still'] = await addCrew('impact-then-still', fixtures['impact-then-still']);
    assert.equal((await db.query('select count(*)::int as count from incidents')).rows[0].count, 0);
    writeFileSync(file('observations.ndjson'), '');
    writeFileSync(file('locations.ndjson'), '');
    write('fixture.json', fixtures);
    if (crewMode) await observeCrew(fixtures['impact-then-still']);
    else await observe(locationMode ? fixtures['impact-then-still'] : null);
  } else if (mode === 'verify-location') {
    await verifyLocation();
  } else if (mode === 'verify-crew') {
    await verifyCrew();
  } else if (mode === 'local-alert') {
    const { workerId, buddyId, siteId } = load('fixture.json')['impact-then-still'];
    const { rows } = await db.query(
      `select p.id as "eventId", i.id as "incidentId", i.site_id as "siteId",
              p.user_id as "recipientId", 'incident_' || p.type as type
         from incident_pushes p
         join incidents i on i.id = p.incident_id
        where i.worker_id = $1 and i.buddy_id = $2 and p.user_id = $2 and i.site_id = $3
          and i.status = 'calling' and p.type = 'alert'`,
      [workerId, buddyId, siteId]);
    assert.equal(rows.length, 1, 'expected one active alert for the test buddy');
    console.log(JSON.stringify(rows[0]));
  } else if (mode === 'verify' || mode === 'verify-buddy') {
    await verify(mode === 'verify-buddy');
  } else throw new Error('Unknown mode: ' + mode);
} finally {
  await db.end();
}
