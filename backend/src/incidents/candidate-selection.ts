// 단층 현장 기준의 동료 선정. 수치는 실험용 초기 기준이며 실측 후 조정한다.
export const locationFreshMs = 15_000;
export const maxAccuracyMeters = 10;
// 측정 이후 걸어서 움직였을 수 있는 거리 계산에 쓰는 보행 속도(m/s).
export const walkingSpeed = 1.4;

export type Fix = {
  latitude: number;
  longitude: number;
  accuracyMeters: number;
  capturedAt: Date;
};
export type Origin = Fix & { detectedAt: Date };
export type Candidate = {
  userId: string;
  zone: string | null;
  isBuddy: boolean;
  fix: Fix | null;
};
export type Basis = 'distance' | 'distance_uncertain' | 'location_unavailable';
export type Selection = {
  userId: string;
  role: 'buddy' | 'zone' | 'nearby';
  basis: Basis;
  distanceMeters: number | null;
};

export function haversineMeters(
  a: { latitude: number; longitude: number },
  b: { latitude: number; longitude: number },
) {
  const rad = Math.PI / 180;
  const dLat = (b.latitude - a.latitude) * rad;
  const dLon = (b.longitude - a.longitude) * rad;
  const h =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(a.latitude * rad) *
      Math.cos(b.latitude * rad) *
      Math.sin(dLon / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.min(1, Math.sqrt(h)));
}

// 사건 좌표는 감지 당시의 기록이다. 본인 응답을 기다린 시간으로 폐기하지 않는다.
export function originUsable(origin: Origin | null): origin is Origin {
  return (
    !!origin &&
    origin.accuracyMeters <= maxAccuracyMeters &&
    Math.abs(origin.detectedAt.getTime() - origin.capturedAt.getTime()) <=
      locationFreshMs
  );
}

// 동료 좌표는 후보를 고르는 시점마다 최신성을 다시 확인한다.
export function fixUsable(fix: Fix | null, now: Date): fix is Fix {
  if (!fix || fix.accuracyMeters > maxAccuracyMeters) return false;
  const age = now.getTime() - fix.capturedAt.getTime();
  return age >= -10_000 && age <= locationFreshMs;
}

/**
 * 후보 목록은 근무 중·대응 가능·미호출인 사람만, 대체 호출 순서(출근 순)로 받는다.
 * 위치가 측정된 사람이 있으면 보고된 거리가 가장 짧은 사람을 고른다.
 * 거리로 고를 수 없으면 지정 동료 → 같은 작업 구역 순으로 대체한다.
 */
export function chooseCandidate(
  origin: Origin | null,
  candidates: Candidate[],
  incidentZone: string,
  now: Date,
): Selection | null {
  const roleOf = (c: Candidate) =>
    c.isBuddy ? 'buddy' : c.zone === incidentZone ? 'zone' : 'nearby';
  if (originUsable(origin)) {
    const measured = candidates
      .filter((c) => fixUsable(c.fix, now))
      .map((c) => {
        const fix = c.fix!;
        const age = Math.max(0, now.getTime() - fix.capturedAt.getTime());
        return {
          c,
          distance: haversineMeters(origin, fix),
          // 측정 오차와 그 뒤 이동 가능량만큼은 실제 거리가 다를 수 있다.
          slack: fix.accuracyMeters + (walkingSpeed * age) / 1000,
        };
      })
      .sort((a, b) => a.distance - b.distance);
    if (measured.length) {
      const reach = Math.min(...measured.map((m) => m.distance + m.slack));
      const close = measured.filter((m) => m.distance - m.slack <= reach);
      // 순위를 단정할 수 없어도 보고된 거리가 가장 짧은 사람을 고르고, 근거에만 불확실하다고 남긴다.
      const pick = measured[0];
      return {
        userId: pick.c.userId,
        role: roleOf(pick.c),
        basis: close.length === 1 ? 'distance' : 'distance_uncertain',
        distanceMeters: Math.round(pick.distance),
      };
    }
  }
  const fallback =
    candidates.find((c) => c.isBuddy) ??
    candidates.find((c) => c.zone === incidentZone);
  return fallback
    ? {
        userId: fallback.userId,
        role: roleOf(fallback),
        basis: 'location_unavailable',
        distanceMeters: null,
      }
    : null;
}
