import assert from 'node:assert/strict';
import { test } from 'node:test';
import { buildingOf, sameBuilding } from '../dist/incidents/building.js';

test('작업 구역 글자에서 동만 비교', () => {
  assert.equal(buildingOf('A동 2층'), 'A동');
  assert.equal(buildingOf('a동 3층 슬래브'), 'A동');
  assert.equal(buildingOf('101동 계단'), '101동');
  assert.equal(buildingOf(' 102 동 옥상'), '102동');
  assert.equal(buildingOf('지하 주차장'), '지하주차장');
  assert.equal(buildingOf(''), null);
  assert.ok(sameBuilding('A동 2층', 'A동 5층 슬래브'));
  assert.ok(sameBuilding('101동', '101동 계단'));
  assert.ok(!sameBuilding('101동', '102동'));
  assert.ok(!sameBuilding('A동', 'B동'));
  assert.ok(!sameBuilding(null, null));
  // '자동문' 같은 낱말의 '동'은 작업동으로 읽지 않는다.
  assert.equal(buildingOf('자동문 앞'), '자동문앞');
});
