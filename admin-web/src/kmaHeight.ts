import type { KmaHeight } from './types';

/** 높이 범위 폭이 이보다 넓으면 숫자를 말하지 않는다. 앱 FloorEstimate.MAX_SPAN_M, 서버 too_wide와 같은 값(실측 전 가정값). */
const MAX_SPAN_M = 12;

/**
 * 서버 `GET /incidents/{id}/height` 결과를 한 줄로. 기준은 사고 난 사람이 출근한 곳이다(basis=check_in).
 * 항상 범위이고 1m 단위로 바깥쪽으로 맞춘다. 결과가 없거나 계산할 수 없으면 null(줄을 보이지 않음).
 * 예: "출근한 곳보다 약 8~13m 위", "출근한 곳보다 약 1m 아래~3m 위 · 정확도 낮음", "높이는 알 수 없어요"
 */
export function kmaHeightText(h: KmaHeight | null | undefined): string | null {
  if (!h) return null;
  if (h.status === 'too_wide') return '높이는 알 수 없어요';
  if (h.status !== 'ok' && h.status !== 'low_accuracy') return null;
  if (h.centerM === null || h.errorM === null) return null;
  if (2 * h.errorM > MAX_SPAN_M) return '높이는 알 수 없어요';
  // 기압을 높이로 바꿀 때 생기는 소수 끝자리(7.9999m) 때문에 한 칸 넓어지지 않게 1cm 단위로 먼저 맞춘다.
  const cm = (m: number) => Math.round(m * 100) / 100;
  const from = Math.floor(cm(h.centerM - h.errorM));
  const to = Math.ceil(cm(h.centerM + h.errorM));
  const r = (a: number, b: number) => (a === b ? `${a}` : `${a}~${b}`);
  const range = from >= 0 ? `약 ${r(from, to)}m 위` : to <= 0 ? `약 ${r(-to, -from)}m 아래` : `약 ${-from}m 아래~${to}m 위`;
  return `출근한 곳보다 ${range}${h.status === 'low_accuracy' ? ' · 정확도 낮음' : ''}`;
}
