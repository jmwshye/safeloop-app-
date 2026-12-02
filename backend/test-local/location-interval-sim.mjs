// 위치 전송 간격·GPS 오차·인원에 따른 선정 결과 모의실험.
// 실제 서버의 선정 함수(chooseCandidate)를 그대로 쓰되, 사람의 위치와 GPS 오차는 난수로 만든 가상값이다.
// 현장 성능이 아니다. 실기기 측정 전에 기준값의 민감도를 보는 용도다.
// 실행: node test-local/location-interval-sim.mjs [시행 횟수] [결과 JSON 경로]
import { writeFileSync } from 'node:fs';
import {
  chooseCandidate,
  fixUsable,
  haversineMeters,
  maxAccuracyMeters,
} from '../dist/incidents/candidate-selection.js';

const trials = Number(process.argv[2] ?? 4000);
const site = { width: 60, depth: 40 }; // 단층 현장(m)
const walk = 1.2; // 이동 중인 사람의 속도(m/s)
const movingShare = 0.5;

// 같은 입력이면 같은 결과가 나오도록 고정한 난수.
function rng(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let x = Math.imul(a ^ (a >>> 15), 1 | a);
    x = (x + Math.imul(x ^ (x >>> 7), 61 | x)) ^ x;
    return ((x ^ (x >>> 14)) >>> 0) / 4294967296;
  };
}
const toLatLng = (p) => ({
  latitude: 37 + p.y / 111_195,
  longitude: 127 + p.x / 88_804,
});

function run(intervalSec, sigma, people, seed) {
  const random = rng(seed);
  const gauss = () =>
    Math.sqrt(-2 * Math.log(1 - random())) * Math.cos(2 * Math.PI * random());
  const spot = () => ({ x: random() * site.width, y: random() * site.depth });
  const noisy = (p) => ({ x: p.x + gauss() * sigma, y: p.y + gauss() * sigma });
  // 2차원 정규 오차의 68% 반경은 약 1.5σ. 폰이 보고하는 추정 오차로 쓴다.
  const accuracyMeters = sigma * 1.5;
  const now = new Date('2026-10-30T01:00:15Z');
  const tally = {
    distance: 0,
    distance_uncertain: 0,
    location_unavailable: 0,
    none: 0,
    nearest: 0,
    extra: 0,
    extraMax: 0,
    age: 0,
    aged: 0,
    measured: 0,
    plainNearest: 0,
    plainExtra: 0,
    plainCalls: 0,
  };
  for (let i = 0; i < trials; i++) {
    const victim = spot();
    const buddyIndex = Math.floor(random() * people);
    const crew = Array.from({ length: people }, (_, k) => {
      const here = spot();
      const moving = random() < movingShare;
      const heading = random() * 2 * Math.PI;
      const age = random() * intervalSec; // 마지막 전송 뒤 지난 시간
      // 마지막 전송 때는 지금 위치에서 걸어온 만큼 떨어진 곳에 있었다.
      const then = moving
        ? {
            x: Math.min(site.width, Math.max(0, here.x - Math.cos(heading) * walk * age)),
            y: Math.min(site.depth, Math.max(0, here.y - Math.sin(heading) * walk * age)),
          }
        : here;
      return { k, here, age, reported: noisy(then) };
    });
    const origin = {
      ...toLatLng(noisy(victim)),
      accuracyMeters,
      capturedAt: new Date(now.getTime() - 15_000),
      detectedAt: new Date(now.getTime() - 15_000),
    };
    const candidates = crew.map((c) => ({
      userId: String(c.k),
      zone: c.k % 2 ? 'A' : 'B',
      isBuddy: c.k === buddyIndex,
      fix: {
        ...toLatLng(c.reported),
        accuracyMeters,
        capturedAt: new Date(now.getTime() - c.age * 1000),
      },
    }));
    const picked = chooseCandidate(origin, candidates, 'A', now);
    // 대조용: 선정 함수와 따로 계산한 "보고된 거리가 가장 짧은 사람". 지금 규칙과 같은 값이 나와야 한다.
    const usable = candidates.filter((c) => fixUsable(c.fix, now));
    if (accuracyMeters <= maxAccuracyMeters && usable.length) {
      const plain = usable.reduce((a, b) =>
        haversineMeters(origin, a.fix) <= haversineMeters(origin, b.fix) ? a : b,
      );
      const real = (c) => haversineMeters(toLatLng(victim), toLatLng(c.here));
      const gap = real(crew[Number(plain.userId)]) - Math.min(...crew.map(real));
      tally.plainCalls++;
      if (gap < 0.01) tally.plainNearest++;
      tally.plainExtra += gap;
    }
    tally.measured += crew.filter((c) => c.age <= 15).length / people;
    if (!picked) {
      tally.none++;
      continue;
    }
    tally[picked.basis]++;
    const truth = (c) => haversineMeters(toLatLng(victim), toLatLng(c.here));
    const best = Math.min(...crew.map(truth));
    const chosen = crew[Number(picked.userId)];
    const extra = truth(chosen) - best;
    if (extra < 0.01) tally.nearest++;
    tally.extra += extra;
    tally.extraMax = Math.max(tally.extraMax, extra);
    if (picked.basis !== 'location_unavailable') {
      tally.age += chosen.age;
      tally.aged++;
    }
  }
  const pct = (n) => Math.round((n / trials) * 1000) / 10;
  const called = trials - tally.none;
  return {
    intervalSec,
    gpsSigmaM: sigma,
    reportedAccuracyM: accuracyMeters,
    people,
    freshSharePct: pct(tally.measured),
    byDistancePct: pct(tally.distance),
    uncertainPct: pct(tally.distance_uncertain),
    fallbackPct: pct(tally.location_unavailable),
    noCandidatePct: pct(tally.none),
    pickedTrueNearestPct: Math.round((tally.nearest / called) * 1000) / 10,
    meanExtraMeters: Math.round((tally.extra / called) * 10) / 10,
    maxExtraMeters: Math.round(tally.extraMax),
    meanAgeUsedSec: tally.aged ? Math.round((tally.age / tally.aged) * 10) / 10 : null,
    plainNearestPct: tally.plainCalls
      ? Math.round((tally.plainNearest / tally.plainCalls) * 1000) / 10
      : null,
    plainMeanExtraMeters: tally.plainCalls
      ? Math.round((tally.plainExtra / tally.plainCalls) * 10) / 10
      : null,
  };
}

const rows = [];
let seed = 20261130;
for (const people of [4, 10, 20])
  for (const sigma of [2, 5, 8])
    for (const intervalSec of [5, 10, 30]) rows.push(run(intervalSec, sigma, people, seed++));
if (process.argv[3]) writeFileSync(process.argv[3], JSON.stringify(rows, null, 2));
console.table(
  rows.map((r) => ({
    people: r.people,
    sigma: r.gpsSigmaM,
    interval: r.intervalSec,
    'fresh%': r.freshSharePct,
    'dist%': r.byDistancePct,
    'unc%': r.uncertainPct,
    'fallback%': r.fallbackPct,
    'nearest%': r.pickedTrueNearestPct,
    extraM: r.meanExtraMeters,
    'plainNearest%': r.plainNearestPct,
    plainExtraM: r.plainMeanExtraMeters,
  })),
);
