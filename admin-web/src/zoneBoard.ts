import { contains } from './geo';
import type { FallKind, Incident, Risk, SitePlan, Worker } from './types';

export const UNASSIGNED = '구역 미지정';

/** 한국 날짜(YYYY-MM-DD). 서버 근무일 기준과 같다. */
export function kstDate(iso: string): string {
  return new Date(new Date(iso).getTime() + 9 * 3600_000).toISOString().slice(0, 10);
}

/** 글자로 적힌 구역("101동 3층 계단")을 동 이름에 맞춘다. 가장 긴 이름부터 본다. */
export function matchZone(text: string | null | undefined, names: string[]): string | null {
  if (!text) return null;
  const t = text.replace(/\s+/g, '');
  const sorted = [...names].sort((a, b) => b.length - a.length);
  return sorted.find((n) => t.includes(n.replace(/\s+/g, ''))) ?? null;
}

/** 사고 구역: 사고 때 위치가 동 안에 있으면 그 동, 아니면 적힌 구역 글자 */
export function incidentZone(i: Incident, plan: SitePlan): string | null {
  if (i.location) {
    const hit = plan.zones.find((z) => contains(z.polygon, i.location!));
    if (hit) return hit.name;
  }
  return matchZone(i.zone, plan.zones.map((z) => z.name));
}

export type ImpactCounts = Record<FallKind | 'NONE', number>;

export type ZoneRow = {
  name: string;
  attendedNow: number;
  impactsToday: ImpactCounts;
  impactTotal: number;
  activeCalls: number;
  openRisks: number;
};

const emptyImpacts = (): ImpactCounts => ({ HEIGHT_DROP: 0, PHONE_SEPARATED: 0, ON_BODY: 0, UNKNOWN: 0, NONE: 0 });

/**
 * W-9 동(구역) 현황판. 이름 없이 숫자만 낸다. 작업자 위치 이력은 쓰지 않는다:
 * 출근 인원은 작업자가 고른 구역, 사고는 사고 때 위치 한 점(또는 구역 글자)으로 센다.
 */
export function zoneBoard(plan: SitePlan, workers: Worker[], incidents: Incident[], risks: Risk[], workDate: string): ZoneRow[] {
  const names = plan.zones.map((z) => z.name);
  const rows = new Map<string, ZoneRow>();
  const row = (name: string) => {
    let r = rows.get(name);
    if (!r) {
      r = { name, attendedNow: 0, impactsToday: emptyImpacts(), impactTotal: 0, activeCalls: 0, openRisks: 0 };
      rows.set(name, r);
    }
    return r;
  };
  names.forEach(row);

  for (const w of workers) {
    if (!w.checkedInAt || w.checkedOutAt) continue;
    row(matchZone(w.zone, names) ?? UNASSIGNED).attendedNow++;
  }
  for (const i of incidents) {
    const name = incidentZone(i, plan) ?? UNASSIGNED;
    if (i.status !== 'closed') row(name).activeCalls++;
    if (i.source === 'abnormal_movement' && kstDate(i.detectedAt) === workDate) {
      const r = row(name);
      r.impactsToday[i.assessment?.kind ?? 'NONE']++;
      r.impactTotal++;
    }
  }
  for (const k of risks) {
    if (k.status === 'resolved') continue;
    row(matchZone(k.zone, names) ?? UNASSIGNED).openRisks++;
  }

  const out = names.map((n) => rows.get(n)!);
  const rest = rows.get(UNASSIGNED);
  if (rest && (rest.attendedNow || rest.impactTotal || rest.activeCalls || rest.openRisks)) out.push(rest);
  return out;
}
