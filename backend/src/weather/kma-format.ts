/**
 * 기상청 API허브 응답 읽기. 실제 응답으로 아직 확인하지 못했다(인증키 전). 명세(YAML)의 필드 이름과 순서를 기준으로,
 * 머리줄이 있으면 이름으로, 없으면 명세 순서로 읽는다. 값을 못 읽으면 결측으로 두고 단정하지 않는다.
 * - AWS 매분자료(nph-aws2_min): TM STN WD1 WS1 WDS WSS WD10 WS10 TA RE RN-15m RN-60m RN-12H RN-DAY HM PA PS TD
 * - 지점정보(stn_inf.php?inf=AWS): STN_ID LON LAT STN_SP HT HT_PA HT_TA HT_WD HT_RN STN_AD STN_KO ...
 * 매분자료에는 품질 플래그가 없어서 범위·결측·튀는 값을 직접 거른다(qualityFilter).
 */

export type MinuteReading = {
  /** 관측 시각(UTC ms) */
  at: number;
  stn: number;
  /** 1분 평균 현지기압(hPa). 해면기압(PS)이 아니다 */
  pa: number | null;
  /** 1분 평균 기온(℃) */
  ta: number | null;
  /** 10분 평균 풍속(m/s) */
  ws10: number | null;
};

export type StationInfo = {
  stn: number;
  name: string;
  latitude: number;
  longitude: number;
  heightPa: number | null;
};

const MINUTE_COLUMNS = [
  'TM',
  'STN',
  'WD1',
  'WS1',
  'WDS',
  'WSS',
  'WD10',
  'WS10',
  'TA',
  'RE',
  'RN-15M',
  'RN-60M',
  'RN-12H',
  'RN-DAY',
  'HM',
  'PA',
  'PS',
  'TD',
];
const STATION_COLUMNS = [
  'STN_ID',
  'LON',
  'LAT',
  'STN_SP',
  'HT',
  'HT_PA',
  'HT_TA',
  'HT_WD',
  'HT_RN',
  'STN_AD',
  'STN_KO',
];

const KST_MS = 9 * 3600_000;

/** 기상청 시각(KST, YYYYMMDDHHMI)을 UTC ms로 */
export function kstToMs(tm: string): number | null {
  const m = /^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})$/.exec(tm.trim());
  if (!m) return null;
  const [, y, mo, d, h, mi] = m.map(Number);
  const ms = Date.UTC(y, mo - 1, d, h, mi) - KST_MS;
  return Number.isFinite(ms) ? ms : null;
}

/** UTC ms를 기상청 시각(KST, YYYYMMDDHHMI)으로. 분 아래는 버린다 */
export function msToKst(ms: number): string {
  return new Date(ms + KST_MS).toISOString().slice(0, 16).replace(/[-T:]/g, '');
}

function tokens(line: string) {
  return line
    .replace(/^#/, '')
    .replace(/=\s*$/, '')
    .split(/[,\s]+/)
    .map((t) => t.trim())
    .filter(Boolean);
}

/** '#'로 시작하는 줄 가운데 필요한 이름이 모두 든 줄을 머리줄로 본다 */
function header(lines: string[], must: string[]) {
  for (const line of lines) {
    if (!line.trim().startsWith('#')) continue;
    const names = tokens(line).map((t) => t.toUpperCase());
    if (must.every((m) => names.includes(m))) return names;
  }
  return null;
}

function num(value: string | undefined, min: number, max: number) {
  if (value === undefined) return null;
  const n = Number(value);
  // 기상청 결측 값(-99.x, -999 등)과 범위 밖 값은 결측으로 본다.
  return Number.isFinite(n) && n >= min && n <= max ? n : null;
}

export function parseMinuteData(text: string): MinuteReading[] {
  const lines = text.split(/\r?\n/);
  const names = header(lines, ['STN', 'PA']) ?? MINUTE_COLUMNS;
  // 시각 열 이름은 TM 또는 YYMMDDHHMI로 올 수 있다. 첫 열로 본다.
  const at = (row: string[]) => {
    const i = names.indexOf('TM');
    return kstToMs(row[i >= 0 ? i : 0] ?? '');
  };
  const col = (row: string[], name: string) => {
    const i = names.indexOf(name);
    return i >= 0 ? row[i] : undefined;
  };
  const out: MinuteReading[] = [];
  for (const line of lines) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#')) continue;
    const row = tokens(trimmed);
    const time = at(row);
    const stn = Number(col(row, 'STN'));
    if (time === null || !Number.isInteger(stn)) continue;
    out.push({
      at: time,
      stn,
      pa: num(col(row, 'PA'), 500, 1100),
      ta: num(col(row, 'TA'), -60, 60),
      ws10: num(col(row, 'WS10'), 0, 90),
    });
  }
  return out.sort((a, b) => a.at - b.at);
}

export function parseStations(text: string): StationInfo[] {
  const lines = text.split(/\r?\n/);
  const names = header(lines, ['STN_ID', 'LAT', 'LON']) ?? STATION_COLUMNS;
  const col = (row: string[], name: string) => {
    const i = names.indexOf(name);
    return i >= 0 ? row[i] : undefined;
  };
  const out: StationInfo[] = [];
  for (const line of lines) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#')) continue;
    const row = tokens(trimmed);
    const stn = Number(col(row, 'STN_ID'));
    const latitude = num(col(row, 'LAT'), 30, 45);
    const longitude = num(col(row, 'LON'), 120, 135);
    if (!Number.isInteger(stn) || latitude === null || longitude === null)
      continue;
    out.push({
      stn,
      name: col(row, 'STN_KO') ?? String(stn),
      latitude,
      longitude,
      heightPa: num(col(row, 'HT_PA'), -100, 2000),
    });
  }
  return out;
}

/** 두 좌표 사이 거리(km) */
export function distanceKm(
  a: { latitude: number; longitude: number },
  b: { latitude: number; longitude: number },
) {
  const rad = Math.PI / 180;
  const dLat = (b.latitude - a.latitude) * rad;
  const dLng = (b.longitude - a.longitude) * rad;
  const h =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(a.latitude * rad) *
      Math.cos(b.latitude * rad) *
      Math.sin(dLng / 2) ** 2;
  return 2 * 6371 * Math.asin(Math.min(1, Math.sqrt(h)));
}

/**
 * 현장에서 가까운 순서. 기압계 높이(HT_PA)를 주는 지점을 먼저 본다. 기압을 실제로 재는지는
 * 최근 매분자료에 PA가 채워졌는지로 다시 확인한다(WeatherService).
 */
export function nearestStations(
  site: { latitude: number; longitude: number },
  stations: StationInfo[],
  limit: number,
) {
  return stations
    .map((s) => ({ ...s, distanceKm: distanceKm(site, s) }))
    .sort(
      (a, b) =>
        Number(a.heightPa === null) - Number(b.heightPa === null) ||
        a.distanceKm - b.distanceKm,
    )
    .slice(0, limit);
}

/**
 * 품질 검사. 품질 플래그가 없으므로 결측·범위 밖(파싱 때 null)과, 앞뒤 값의 중앙값에서 1hPa 넘게 튄 값을 뺀다.
 * 1분에 1hPa는 지상 근처에서 약 8m로, 날씨로는 생기지 않는 변화다.
 */
export function qualityFilter(readings: MinuteReading[]): MinuteReading[] {
  const valid = readings.filter((r) => r.pa !== null);
  return valid.filter((r, i) => {
    // 자기 값을 넣은 앞뒤 2분의 중앙값. 튄 값 하나는 중앙값이 되지 못한다.
    const window = valid
      .slice(Math.max(0, i - 2), i + 3)
      .map((n) => n.pa!)
      .sort((a, b) => a - b);
    if (window.length < 3) return true;
    const median = window[Math.floor(window.length / 2)];
    return Math.abs(r.pa! - median) <= 1;
  });
}

/** 최근 구간의 기압 변화 추세(hPa/분). 값이 적으면 null */
export function trendHpaPerMin(
  readings: MinuteReading[],
  until: number,
  windowMs = 30 * 60_000,
) {
  const pts = readings.filter(
    (r) => r.pa !== null && r.at <= until && r.at >= until - windowMs,
  );
  if (pts.length < 5) return null;
  const xs = pts.map((p) => (p.at - until) / 60_000);
  const ys = pts.map((p) => p.pa!);
  const mx = xs.reduce((a, b) => a + b, 0) / xs.length;
  const my = ys.reduce((a, b) => a + b, 0) / ys.length;
  let num = 0;
  let den = 0;
  xs.forEach((x, i) => {
    num += (x - mx) * (ys[i] - my);
    den += (x - mx) ** 2;
  });
  return den > 0 ? num / den : null;
}
