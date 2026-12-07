import { describe, expect, it } from 'vitest';
import { areaM2, clockwise, contains, selfIntersects } from './geo';
import { kstDate, matchZone, zoneBoard } from './zoneBoard';
import type { Incident, SitePlan, Worker } from './types';

const sq = (lat: number, lng: number, d = 0.001) => [
  { latitude: lat, longitude: lng },
  { latitude: lat, longitude: lng + d },
  { latitude: lat + d, longitude: lng + d },
  { latitude: lat + d, longitude: lng },
];

describe('geo', () => {
  it('안/밖을 가른다', () => {
    expect(contains(sq(37, 127), { latitude: 37.0005, longitude: 127.0005 })).toBe(true);
    expect(contains(sq(37, 127), { latitude: 37.002, longitude: 127.0005 })).toBe(false);
  });
  it('넓이를 m²로 낸다', () => {
    // 위도 37°에서 0.001° ≈ 북 111m × 동 89m
    expect(areaM2(sq(37, 127))).toBeGreaterThan(9500);
    expect(areaM2(sq(37, 127))).toBeLessThan(10300);
  });
  it('꼬인 테두리를 찾는다', () => {
    const [a, b, c, d] = sq(37, 127);
    expect(selfIntersects([a, b, c, d])).toBe(false);
    expect(selfIntersects([a, c, b, d])).toBe(true);
  });
  it('시계 방향으로 맞춘다', () => {
    const ccw = sq(37, 127);
    expect(clockwise(ccw)).toEqual([...ccw].reverse());
    expect(clockwise(clockwise(ccw))).toEqual(clockwise(ccw));
  });
});

describe('zoneBoard', () => {
  const plan: SitePlan = {
    boundary: sq(37, 127, 0.01),
    zones: [
      { id: 'a', name: '101동', polygon: sq(37, 127) },
      { id: 'b', name: '102동', polygon: sq(37.002, 127) },
    ],
    updatedAt: null,
  };
  const worker = (zone: string, out = false): Worker => ({
    userId: zone + Math.random(), buddyUserId: null, name: '가짜', occupation: '형틀', zone,
    attendanceId: 'x', checkedInAt: '2026-12-03T00:00:00Z', checkedOutAt: out ? '2026-12-03T08:00:00Z' : null,
    locationStatus: 'inside', device: 'carried', checkInStatus: null, peerStatus: 'pending', highRiskTask: null,
  });
  const incident = (over: Partial<Incident>): Incident => ({
    id: Math.random().toString(), source: 'abnormal_movement', status: 'closed', worker: { userId: 'u', name: '가짜' },
    zone: null, detectedAt: '2026-12-03T01:00:00Z', createdAt: '2026-12-03T01:00:00Z', workerDueAt: null,
    workerResponse: null, workerRespondedAt: null, responderId: null, arrivedAt: null, observation: null, observedAt: null,
    resolution: null, closedAt: null, dialOpenedAt: null, peakG: null, location: null, recipients: [], assessment: null, ...over,
  });

  it('구역 글자를 동 이름에 맞춘다', () => {
    expect(matchZone('101동 3층 계단', ['101동', '102동'])).toBe('101동');
    expect(matchZone('1 0 1 동', ['101동'])).toBe('101동');
    expect(matchZone('가설사무소', ['101동'])).toBeNull();
  });

  it('한국 날짜로 센다', () => {
    expect(kstDate('2026-12-02T15:30:00Z')).toBe('2026-12-03');
  });

  it('이름 없이 동별 숫자만 낸다', () => {
    const rows = zoneBoard(
      plan,
      [worker('101동'), worker('101동 2층'), worker('102동', true), worker('자재 야적장')],
      [
        incident({ location: { latitude: 37.0005, longitude: 127.0005, accuracyMeters: 10 }, assessment: { version: 'v1', kind: 'PHONE_SEPARATED', reasons: [] } }),
        incident({ zone: '102동', status: 'calling' }),
        incident({ zone: '102동', detectedAt: '2026-12-01T01:00:00Z' }),
      ],
      [],
      '2026-12-03',
    );
    const a = rows.find((r) => r.name === '101동')!;
    const b = rows.find((r) => r.name === '102동')!;
    expect(a.attendedNow).toBe(2);
    expect(a.impactsToday.PHONE_SEPARATED).toBe(1);
    expect(b.attendedNow).toBe(0);
    expect(b.activeCalls).toBe(1);
    expect(b.impactTotal).toBe(1); // 어제 것은 세지 않는다
    expect(b.impactsToday.NONE).toBe(1);
    expect(rows.at(-1)!.name).toBe('구역 미지정');
    expect(JSON.stringify(rows)).not.toContain('가짜');
  });
});
