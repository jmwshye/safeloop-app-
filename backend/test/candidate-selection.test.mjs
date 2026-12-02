import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  chooseCandidate,
  haversineMeters,
} from '../dist/incidents/candidate-selection.js';

const now = new Date('2026-10-30T01:00:20Z');
const ago = (ms) => new Date(now.getTime() - ms);
// 위도 0.00001도는 약 1.11m.
const north = (meters) => 37 + meters / 111_195;
const origin = (extra = {}) => ({
  latitude: 37,
  longitude: 127,
  accuracyMeters: 5,
  capturedAt: ago(15_000),
  detectedAt: ago(15_000),
  ...extra,
});
const person = (userId, meters, extra = {}) => ({
  userId,
  zone: 'A',
  isBuddy: false,
  fix:
    meters === null
      ? null
      : {
          latitude: north(meters),
          longitude: 127,
          accuracyMeters: 3,
          capturedAt: ago(2_000),
        },
  ...extra,
});

test('Haversine 직선거리', () => {
  const d = haversineMeters(
    { latitude: 37, longitude: 127 },
    { latitude: north(50), longitude: 127 },
  );
  assert.ok(Math.abs(d - 50) < 0.1, String(d));
});

test('거리 차이가 분명하면 지정 동료보다 가까운 사람을 먼저 호출', () => {
  const picked = chooseCandidate(
    origin(),
    [
      person('buddy', 80, { isBuddy: true }),
      person('near', 5, { zone: 'B' }),
      person('unknown', null),
    ],
    'A',
    now,
  );
  assert.deepEqual(picked, {
    userId: 'near',
    role: 'nearby',
    basis: 'distance',
    distanceMeters: 5,
  });
});

test('거리 차이가 오차·이동 가능량보다 작아도 가장 가까운 사람, 근거만 불확실로 기록', () => {
  const close = [person('same', 9), person('near', 5, { zone: 'B' })];
  assert.deepEqual(chooseCandidate(origin(), close, 'A', now), {
    userId: 'near',
    role: 'nearby',
    basis: 'distance_uncertain',
    distanceMeters: 5,
  });
  // 지정 동료가 오차 범위 안에 있어도 더 가까운 사람이 먼저다.
  const withBuddy = [person('buddy', 12, { isBuddy: true }), ...close];
  assert.equal(chooseCandidate(origin(), withBuddy, 'A', now).userId, 'near');
  // 확실히 먼 사람만 더해졌을 때도 근거는 그대로 불확실이다.
  const farBuddy = [...close, person('buddy', 90, { isBuddy: true })];
  const picked = chooseCandidate(origin(), farBuddy, 'A', now);
  assert.equal(picked.userId, 'near');
  assert.equal(picked.basis, 'distance_uncertain');
});

test('오래됐거나 부정확한 동료 위치는 거리 비교에서 제외', () => {
  const stale = person('stale', 2, { zone: 'B' });
  stale.fix.capturedAt = ago(15_001);
  const vague = person('vague', 3, { zone: 'B' });
  vague.fix.accuracyMeters = 10.1;
  const picked = chooseCandidate(
    origin(),
    [stale, vague, person('ok', 40, { zone: 'B' })],
    'A',
    now,
  );
  assert.equal(picked.userId, 'ok');
  assert.equal(picked.basis, 'distance');
  // 측정된 사람이 없으면 위치가 없는 사람도 대체 기준으로 호출한다.
  assert.deepEqual(
    chooseCandidate(origin(), [stale, person('same', null)], 'A', now),
    {
      userId: 'same',
      role: 'zone',
      basis: 'location_unavailable',
      distanceMeters: null,
    },
  );
});

test('사건 위치를 쓸 수 없으면 새 좌표를 기다리지 않고 대체 호출', () => {
  const people = [
    person('near', 5, { zone: 'B' }),
    person('same', 60),
    person('buddy', 80, { isBuddy: true }),
  ];
  for (const unusable of [
    null,
    origin({ accuracyMeters: 10.1 }),
    origin({ capturedAt: ago(30_001) }),
  ]) {
    const picked = chooseCandidate(unusable, people, 'A', now);
    assert.equal(picked.userId, 'buddy');
    assert.equal(picked.basis, 'location_unavailable');
    assert.equal(picked.distanceMeters, null);
  }
  // 본인 응답을 기다린 15초가 지났어도 감지 당시 좌표는 그대로 쓴다.
  assert.equal(chooseCandidate(origin(), people, 'A', now).userId, 'near');
  assert.equal(
    chooseCandidate(null, [person('same', 60)], 'A', now).userId,
    'same',
  );
});

test('지정 동료도 같은 구역 근무자도 없으면 후보 없음', () => {
  assert.equal(
    chooseCandidate(null, [person('other', 5, { zone: 'B' })], 'A', now),
    null,
  );
  assert.equal(chooseCandidate(origin(), [], 'A', now), null);
});
