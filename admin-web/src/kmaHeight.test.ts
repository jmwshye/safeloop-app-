import { describe, expect, it } from 'vitest';
import { kmaHeightText } from './kmaHeight';

describe('kmaHeightText', () => {
  it('출근한 곳 기준 범위로 말한다(앱과 같은 문구)', () => {
    expect(kmaHeightText({ status: 'ok', centerM: 10.44, errorM: 1.88 })).toBe('출근한 곳보다 약 8~13m 위');
    expect(kmaHeightText({ status: 'low_accuracy', centerM: 0.8, errorM: 1.7 })).toBe('출근한 곳보다 약 1m 아래~3m 위 · 정확도 낮음');
    expect(kmaHeightText({ status: 'ok', centerM: -4.5, errorM: 1.2 })).toBe('출근한 곳보다 약 3~6m 아래');
  });
  it('범위가 넓거나 계산하지 못하면 숫자를 말하지 않는다', () => {
    expect(kmaHeightText({ status: 'too_wide', centerM: null, errorM: null })).toBe('높이는 알 수 없어요');
    expect(kmaHeightText({ status: 'ok', centerM: 10, errorM: 7 })).toBe('높이는 알 수 없어요');
    expect(kmaHeightText({ status: 'unavailable', centerM: null, errorM: null })).toBeNull();
    expect(kmaHeightText(null)).toBeNull();
  });
});
