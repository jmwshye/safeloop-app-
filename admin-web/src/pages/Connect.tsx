import { useState } from 'react';
import { foremanSites, login } from '../data/live';
import type { Source } from '../data/store';
import { Card, Note, PageHead } from '../components/ui';

type SiteOpt = { id: string; name: string; code: string };

export function Connect({ source, onChange }: { source: Source; onChange: (s: Source) => void }) {
  const [baseUrl, setBaseUrl] = useState(source.kind === 'live' ? source.baseUrl : 'http://127.0.0.1:3000');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [token, setToken] = useState<string | null>(null);
  const [sites, setSites] = useState<SiteOpt[] | null>(null);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const r = await login(baseUrl, email, password);
      setPassword('');
      const list = await foremanSites(baseUrl, r.accessToken);
      if (!list.length) throw new Error('이 계정이 반장인 현장이 없어요. 관리자 화면은 현장 반장만 볼 수 있어요.');
      setToken(r.accessToken);
      setSites(list);
      if (list.length === 1) onChange({ kind: 'live', baseUrl, token: r.accessToken, siteId: list[0].id });
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <PageHead title="데이터 연결" desc="시연 데이터로 보거나, 실행 중인 서버에 반장 계정으로 로그인해 실제 현장을 봅니다." />
      <div className="grid-2">
        <Card title="시연 데이터" sub="지어낸 현장·이름·시간. 다른 사람에게 알림을 보내지 않아요.">
          <p className="muted">진행 중 호출 하나가 화면을 연 뒤에도 수락 → 도착 → 상태 확인으로 흘러갑니다. 시연 숫자는 현장 성능이 아니에요.</p>
          <button className="btn full" disabled={source.kind === 'demo'} onClick={() => onChange({ kind: 'demo' })}>
            {source.kind === 'demo' ? '지금 시연 데이터 사용 중' : '시연 데이터로 보기'}
          </button>
        </Card>
        <Card title="서버 연결" sub="NestJS 서버(backend). 서버 .env의 ADMIN_WEB_ORIGIN을 이 웹 주소로 맞춰야 해요.">
          {source.kind === 'live' && (
            <Note tone="ok">
              서버에 연결됨 · {source.baseUrl}{' '}
              <button className="link" onClick={() => onChange({ kind: 'demo' })}>
                연결 끊기
              </button>
            </Note>
          )}
          <form className="form" onSubmit={submit}>
            <label className="field">
              <span>서버 주소</span>
              <input value={baseUrl} onChange={(e) => setBaseUrl(e.target.value)} />
            </label>
            <label className="field">
              <span>반장 이메일</span>
              <input type="email" autoComplete="username" value={email} onChange={(e) => setEmail(e.target.value)} required />
            </label>
            <label className="field">
              <span>비밀번호</span>
              <input type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required minLength={12} maxLength={20} />
            </label>
            {error && <Note tone="danger">{error}</Note>}
            <button className="btn full" disabled={busy}>
              {busy ? '연결 중…' : '로그인하고 연결'}
            </button>
          </form>
          {sites && sites.length > 1 && token && (
            <div className="site-pick">
              <p>볼 현장을 고르세요.</p>
              {sites.map((s) => (
                <button key={s.id} className="btn-ghost full" onClick={() => onChange({ kind: 'live', baseUrl, token, siteId: s.id })}>
                  {s.name} <span className="muted">{s.code}</span>
                </button>
              ))}
            </div>
          )}
          <p className="fine">로그인 토큰은 이 브라우저에 7일 동안 남아요. 공용 PC에서는 연결을 끊으세요.</p>
        </Card>
      </div>
    </>
  );
}
