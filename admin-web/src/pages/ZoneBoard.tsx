import { KIND_LABEL } from '../data/demo';
import { hhmmss } from '../format';
import type { SitePlan, SiteSnapshot } from '../types';
import { UNASSIGNED, zoneBoard, type ImpactCounts } from '../zoneBoard';
import { SiteMap, type ZoneLabel } from '../components/SiteMap';
import { Badge, Card, Empty, Note, PageHead } from '../components/ui';
import type { Route } from '../App';

const KINDS: (keyof ImpactCounts)[] = ['HEIGHT_DROP', 'PHONE_SEPARATED', 'ON_BODY', 'UNKNOWN', 'NONE'];

export function ZoneBoardPage({ s, plan, loadedAt, go }: { s: SiteSnapshot; plan: SitePlan; loadedAt: number | null; go: (r: Route) => void }) {
  const rows = zoneBoard(plan, s.workers, s.incidents, s.risks, s.workDate);
  const labels: Record<string, ZoneLabel> = {};
  rows.forEach((r) => {
    labels[r.name] = {
      title: r.name,
      lines: [`출근 ${r.attendedNow}`, ...(r.activeCalls ? ['호출 중'] : [])],
      alert: r.activeCalls > 0,
    };
  });
  const total = rows.reduce(
    (a, r) => ({ attended: a.attended + r.attendedNow, impacts: a.impacts + r.impactTotal, calls: a.calls + r.activeCalls, risks: a.risks + r.openRisks }),
    { attended: 0, impacts: 0, calls: 0, risks: 0 },
  );

  return (
    <>
      <PageHead
        title="동(구역) 현황판"
        desc="동마다 지금 몇 명이 있고 오늘 무슨 일이 있었는지 숫자로만 봅니다. 사람 이름과 위치 점은 보여주지 않아요."
        right={<span className="live-dot">{loadedAt ? `${hhmmss(new Date(loadedAt).toISOString())} 기준` : '불러오는 중'}</span>}
      />
      {plan.zones.length === 0 ? (
        <Empty>
          동 경계가 없어요. 먼저{' '}
          <button className="link" onClick={() => go({ page: 'plan' })}>
            현장 경계
          </button>
          에서 동을 그려 주세요.
        </Empty>
      ) : (
        <>
          <div className="grid-zone">
            <Card title="부지" sub="동 테두리만 그립니다. 색 진하기로 숫자를 나타내지 않아요." className="map-card">
              <SiteMap plan={plan} center={s.site.center} labels={labels} height={460} />
            </Card>
            <div className="zone-cards">
              {rows.map((r) => (
                <div key={r.name} className={`zone-card${r.activeCalls ? ' zone-alert' : ''}${r.name === UNASSIGNED ? ' zone-unassigned' : ''}`}>
                  <div className="zone-head">
                    <h3>{r.name}</h3>
                    {r.activeCalls > 0 && (
                      <button className="link danger" onClick={() => go({ page: 'calls' })}>
                        호출 {r.activeCalls}건 →
                      </button>
                    )}
                  </div>
                  <div className="zone-nums">
                    <div>
                      <span className="big">{r.attendedNow}</span>
                      <span>지금 출근</span>
                    </div>
                    <div>
                      <span className="big">{r.impactTotal}</span>
                      <span>오늘 충격 감지</span>
                    </div>
                    <div>
                      <span className={`big${r.openRisks ? ' warn' : ''}`}>{r.openRisks}</span>
                      <span>미조치 위험</span>
                    </div>
                  </div>
                  {r.impactTotal > 0 && (
                    <ul className="kinds">
                      {KINDS.filter((k) => r.impactsToday[k]).map((k) => (
                        <li key={k}>
                          <span className={`kind-dot k-${k}`} />
                          {KIND_LABEL[k]} <b>{r.impactsToday[k]}</b>
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
              ))}
            </div>
          </div>
          <Card>
            <div className="totals">
              <span>
                합계 · 지금 출근 <b>{total.attended}</b>명
              </span>
              <span>
                오늘 충격 감지 <b>{total.impacts}</b>건
              </span>
              <span>
                호출 중 <b>{total.calls}</b>건 {total.calls > 0 && <Badge tone="danger">진행 중</Badge>}
              </span>
              <span>
                미조치 위험 <b>{total.risks}</b>건
              </span>
            </div>
            <Note>
              충격 감지 종류는 센서 규칙이 낸 <b>시스템 추정</b>입니다. 사고가 났다는 뜻이 아니에요. 출근 인원은 작업자가 앱에서 고른 구역으로 세고, 위치 이력은 쓰지 않아요.
            </Note>
          </Card>
        </>
      )}
    </>
  );
}
