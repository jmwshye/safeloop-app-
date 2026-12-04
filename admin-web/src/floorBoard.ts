import { incidentZone, kstDate, matchZone, UNASSIGNED } from './zoneBoard';
import type { Floor, Incident, PressureReading, Risk, SitePlan, Zone } from './types';

/**
 * W-9 동·층 현황판. 동마다 층을 세로로 쌓은 칸에 건수를 센다(건물 옆모습 2D, 3D 아님).
 * 설계: docs/설계-층-추정.md 5장. 앱의 FloorEstimate.kt와 같은 계산을 쓴다.
 *
 * 층을 정하는 순서: 사람이 고른 층 → 기압으로 추정한 층(범위) → 출근 때 고른 작업 구역 글자 → 층 모름.
 * 점수·확률은 만들지 않는다. 작업자 이름과 위치 이력은 쓰지 않는다.
 */

/** 1hPa ≈ 8.3m */
export const HPA_M = 8.3;
export const FLOOR_M = 3;
/** 한 폰만으로 본 높이의 순간 오차(m) */
const SENSOR_M = 0.5;
/** 기준값을 맞춘 뒤 날씨·기압계 흐름으로 늘어나는 오차(m/시간). 한 폰만으로는 지워지지 않는다. */
const DRIFT_M_PER_H = 3;
/** 범위가 이보다 넓으면(층 수 차이) 층을 말하지 않는다 */
const MAX_SPAN = 2;

/** 층 정보의 출처. 사람이 고른 층과 시스템 추정을 섞지 않는다. */
export type FloorBasis = 'person' | 'system' | 'work_zone';
export type FloorFix = { from: Floor; to: Floor; basis: FloorBasis } | null;

/** 1층 바닥이 0m. 0 아래는 지하(-1 = 지하 1층). 0층은 없다. */
export function floorAt(heightM: number, floorM = FLOOR_M): Floor {
  const i = Math.floor(heightM / floorM);
  return i >= 0 ? i + 1 : i;
}

/** 두 층 사이 층 수(0층 없음) */
export function span(from: Floor, to: Floor) {
  return to - from - (from < 0 && to > 0 ? 1 : 0);
}

export function floorLabel(f: Floor) {
  return f < 0 ? `지하 ${-f}층` : `${f}층`;
}

export function rangeLabel(from: Floor, to: Floor) {
  if (from === to) return floorLabel(from);
  return from > 0 ? `${from}~${to}층` : `${floorLabel(from)}~${floorLabel(to)}`;
}

/** "102동 4층 동측", "지하 2층", "B1 램프", "옥상" → 층. 옥상은 그 동의 맨 위층. 못 읽으면 null */
export function parseFloor(text: string | null | undefined, top?: number): Floor | null {
  if (!text) return null;
  const t = text.replace(/\s+/g, '');
  const under = t.match(/지하(\d+)층/) ?? t.match(/(?:^|[^A-Za-z])B(\d+)/i);
  if (under) return -Number(under[1]) || null;
  const above = t.match(/(\d+)층/);
  if (above) return Number(above[1]) || null;
  if (t.includes('옥상') && top) return top;
  return null;
}

/** 한 폰의 기압으로 본 층 범위. 기준값을 맞춘 뒤 시간이 지날수록 넓어지고, 너무 넓으면 null */
export function estimateFloors(p: PressureReading, at: string, floorM = FLOOR_M): { from: Floor; to: Floor } | null {
  if (![p.nowHpa, p.baselineHpa].every((v) => Number.isFinite(v) && v > 300 && v < 1100)) return null;
  const hours = Math.abs(new Date(at).getTime() - new Date(p.baselineAt).getTime()) / 3_600_000;
  if (!Number.isFinite(hours)) return null;
  const center = (p.baselineHpa - p.nowHpa) * HPA_M;
  const error = SENSOR_M + DRIFT_M_PER_H * hours;
  const from = floorAt(center - error, floorM);
  const to = floorAt(center + error, floorM);
  return span(from, to) <= MAX_SPAN ? { from, to } : null;
}

function top(zone: Zone | undefined) {
  return zone?.floorsAbove;
}

export function riskFloor(r: Risk, zone?: Zone): FloorFix {
  const f = r.floor ?? parseFloor(r.zone, top(zone));
  return f ? { from: f, to: f, basis: 'person' } : null;
}

export function incidentFloor(i: Incident, zone?: Zone): FloorFix {
  if (i.confirmedFloor) return { from: i.confirmedFloor, to: i.confirmedFloor, basis: 'person' };
  const est = i.pressure ? estimateFloors(i.pressure, i.detectedAt, zone?.floorHeightM ?? FLOOR_M) : null;
  if (est) return { ...est, basis: 'system' };
  // 작업자가 출근 때 고른 구역 글자. 사고 순간의 층이 아닐 수 있다.
  const f = parseFloor(i.zone, top(zone));
  return f ? { from: f, to: f, basis: 'work_zone' } : null;
}

export type Period = 'today' | '7d' | '30d';
export const PERIOD_LABEL: Record<Period, string> = { today: '오늘', '7d': '최근 7일', '30d': '최근 30일' };

export function since(period: Period, now: number): number {
  if (period === 'today') return new Date(`${kstDate(new Date(now).toISOString())}T00:00:00+09:00`).getTime();
  return now - (period === '7d' ? 7 : 30) * 86_400_000;
}

export type Entry<T> = { item: T; fix: FloorFix };

export type Cell = {
  floor: Floor;
  /** 미조치 위험 신고(재확인 대기 제외). 기간과 무관하게 지금 열린 것 */
  open: Entry<Risk>[];
  /** 조치했고 재확인 대기 */
  recheck: Entry<Risk>[];
  /** 기간 안 충격 감지 */
  impacts: Entry<Incident>[];
  /** 충격 감지가 몇 명에게서 났는지(이름 없이) */
  people: number;
  /** 충격 감지가 며칠에 걸쳐 났는지 */
  days: number;
  /** 서로 다른 2명 이상, 2일 이상에서 반복. 1~2건은 우연일 수 있어 강조하지 않는다. */
  repeated: boolean;
  /** 지금 진행 중인 호출 */
  calls: Entry<Incident>[];
  /** 가장 오래된 미조치 신고의 시각 */
  oldestOpenAt: string | null;
  /** 0 없음, 1 2시간 안, 2 하루 안, 3 하루 넘음 */
  level: 0 | 1 | 2 | 3;
};

/** 층 범위로만 추정된 기록. 한 칸에 몰아 세지 않고 괄호로 그린다. */
export type Bracket = { from: Floor; to: Floor; impacts: Incident[]; calls: Incident[] };

export type Column = {
  name: string;
  zone: Zone | null;
  /** 위에서 아래 순서 */
  floors: Floor[];
  /** 층 수를 관리자가 정했는지. 안 정했으면 기록에 나온 층만 그린다 */
  configured: boolean;
  cells: Map<Floor, Cell>;
  brackets: Bracket[];
  /** 층 모름(또는 정한 층 수 밖) */
  unknown: Cell;
};

const emptyCell = (floor: Floor): Cell => ({ floor, open: [], recheck: [], impacts: [], people: 0, days: 0, repeated: false, calls: [], oldestOpenAt: null, level: 0 });

export function ageLevel(oldestIso: string | null, now: number): Cell['level'] {
  if (!oldestIso) return 0;
  const h = (now - new Date(oldestIso).getTime()) / 3_600_000;
  return h < 2 ? 1 : h < 24 ? 2 : 3;
}

function configuredFloors(z: Zone | undefined): Floor[] | null {
  if (!z || !z.floorsAbove) return null;
  const out: Floor[] = [];
  for (let f = z.floorsAbove; f >= 1; f--) out.push(f);
  for (let f = -1; f >= -(z.floorsBelow ?? 0); f--) out.push(f);
  return out;
}

export function floorBoard(plan: SitePlan, incidents: Incident[], risks: Risk[], period: Period, now: number): { columns: Column[]; axis: Floor[] } {
  const names = plan.zones.map((z) => z.name);
  const zoneOf = (n: string) => plan.zones.find((z) => z.name === n);
  const from = since(period, now);
  type Raw = { risks: Entry<Risk>[]; impacts: Entry<Incident>[]; calls: Entry<Incident>[] };
  const raw = new Map<string, Raw>();
  const bucket = (n: string) => {
    let r = raw.get(n);
    if (!r) raw.set(n, (r = { risks: [], impacts: [], calls: [] }));
    return r;
  };
  names.forEach(bucket);

  for (const k of risks) {
    if (k.status === 'resolved') continue;
    const n = matchZone(k.zone, names) ?? UNASSIGNED;
    bucket(n).risks.push({ item: k, fix: riskFloor(k, zoneOf(n)) });
  }
  for (const i of incidents) {
    const n = incidentZone(i, plan) ?? UNASSIGNED;
    const fix = incidentFloor(i, zoneOf(n));
    if (i.status !== 'closed') bucket(n).calls.push({ item: i, fix });
    if (i.source === 'abnormal_movement' && new Date(i.detectedAt).getTime() >= from) bucket(n).impacts.push({ item: i, fix });
  }

  const columns: Column[] = [];
  for (const [name, r] of raw) {
    const zone = zoneOf(name) ?? null;
    if (name === UNASSIGNED && !r.risks.length && !r.impacts.length && !r.calls.length) continue;
    const set = configuredFloors(zone ?? undefined);
    const seen = new Set<Floor>();
    [...r.risks, ...r.impacts, ...r.calls].forEach((e) => e.fix && e.fix.from === e.fix.to && seen.add(e.fix.from));
    const floors = set ?? [...seen, 1].filter((f, i, a) => a.indexOf(f) === i).sort((a, b) => b - a);
    const cells = new Map<Floor, Cell>(floors.map((f) => [f, emptyCell(f)]));
    const unknown = emptyCell(0);
    const brackets = new Map<string, Bracket>();
    const place = <T,>(e: Entry<T>, push: (c: Cell) => void, toBracket?: (b: Bracket) => void) => {
      if (e.fix && e.fix.from === e.fix.to && cells.has(e.fix.from)) return push(cells.get(e.fix.from)!);
      if (e.fix && e.fix.from !== e.fix.to && toBracket && floors.includes(e.fix.from) && floors.includes(e.fix.to)) {
        const key = `${e.fix.from}:${e.fix.to}`;
        if (!brackets.has(key)) brackets.set(key, { from: e.fix.from, to: e.fix.to, impacts: [], calls: [] });
        return toBracket(brackets.get(key)!);
      }
      push(unknown);
    };
    for (const e of r.risks) place(e, (c) => (e.item.status === 'open' ? c.open : c.recheck).push(e));
    for (const e of r.impacts) place(e, (c) => c.impacts.push(e), (b) => b.impacts.push(e.item));
    for (const e of r.calls) place(e, (c) => c.calls.push(e), (b) => b.calls.push(e.item));
    for (const c of [...cells.values(), unknown]) {
      c.people = new Set(c.impacts.map((e) => e.item.worker.userId)).size;
      c.days = new Set(c.impacts.map((e) => kstDate(e.item.detectedAt))).size;
      c.repeated = c.people >= 2 && c.days >= 2;
      c.oldestOpenAt = c.open.map((e) => e.item.createdAt).sort()[0] ?? null;
      c.level = ageLevel(c.oldestOpenAt, now);
    }
    columns.push({ name, zone, floors, configured: !!set, cells, brackets: [...brackets.values()], unknown });
  }
  const axis = [...new Set(columns.flatMap((c) => c.floors))].sort((a, b) => b - a);
  return { columns, axis };
}
