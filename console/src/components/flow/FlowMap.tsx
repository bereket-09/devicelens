import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { api, Topology, TopologyCheck, TopologyEdge, TopologyNode } from '../../api/client';

/*
 * Live map of the platform: where traffic enters, which service handles it next, and how each hop is doing.
 * Every number comes from the server (Prometheus via /system/topology, collector heartbeats via
 * /insights/data-quality). Moving dots mean records are crossing that link right now; their speed follows
 * the measured rate. Grey = no traffic, amber = errors or backlog, red = a side of the link is not answering.
 */

const W = 1160;
const H = 540;
const NW = 178;
const NH = 60;

const POS: Record<string, [number, number]> = {
  ss7: [16, 50], diameter: [16, 160], labgen: [16, 400],
  collector: [250, 105], eir: [250, 255],
  kafka: [486, 200], console: [486, 420],
  detector: [722, 20], identity: [722, 120], intelligence: [722, 240], campaigns: [722, 380],
  clickhouse: [962, 150], apiclients: [962, 245], webhooks: [962, 340], smsc: [962, 445]
};

const STATE_LABEL: Record<string, string> = {
  ok: 'Flowing', idle: 'No traffic', warn: 'Needs a look', down: 'Broken', absent: 'Not deployed', unknown: 'Unknown', external: 'Unknown'
};

function color(state?: string) {
  switch (state) {
    case 'ok': return 'var(--ok)';
    case 'warn': return 'var(--warn)';
    case 'down': return 'var(--bad)';
    default: return 'var(--faint)';
  }
}

function edgePath(e: TopologyEdge, offset: number): string {
  const a = POS[e.from];
  const b = POS[e.to];
  if (!a || !b) return '';
  if (b[0] > a[0]) {
    const x1 = a[0] + NW, y1 = a[1] + NH / 2 + offset;
    const x2 = b[0], y2 = b[1] + NH / 2 + offset;
    const dx = (x2 - x1) / 2;
    return `M${x1},${y1} C${x1 + dx},${y1} ${x2 - dx},${y2} ${x2},${y2}`;
  }
  // backwards link (e.g. detector writes events back to the bus): leave from the left, enter from the right
  const x1 = a[0], y1 = a[1] + NH / 2 + offset;
  const x2 = b[0] + NW, y2 = b[1] + NH / 2 + offset;
  const dx = Math.max(40, (x1 - x2) / 2);
  return `M${x1},${y1} C${x1 - dx},${y1} ${x2 + dx},${y2} ${x2},${y2}`;
}

const fmtRate = (r?: number | null) => (r == null ? '—' : r >= 100 ? `${Math.round(r).toLocaleString()}/s` : `${r.toFixed(r < 1 ? 2 : 1)}/s`);

type Selected = { kind: 'node'; node: TopologyNode } | { kind: 'edge'; edge: TopologyEdge } | null;

export const FlowMap: React.FC<{ title?: string; subtitle?: string }> = ({ title = 'Live system map', subtitle }) => {
  const [topo, setTopo] = useState<Topology | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [selected, setSelected] = useState<Selected>(null);
  const [check, setCheck] = useState<TopologyCheck | null>(null);
  const [checking, setChecking] = useState(false);
  const reduced = useMemo(() => typeof window !== 'undefined' && window.matchMedia?.('(prefers-reduced-motion: reduce)').matches, []);

  const load = useCallback(async () => {
    try {
      setTopo(await api.getTopology());
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  }, []);

  useEffect(() => {
    load();
    const t = window.setInterval(() => { if (!document.hidden) load(); }, 5000);
    return () => window.clearInterval(t);
  }, [load]);

  const validate = async () => {
    setChecking(true);
    try {
      const r = await api.checkTopology();
      setCheck(r);
      await load();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setChecking(false);
    }
  };

  const checkFor = (id: string) => check?.results.find((r) => r.node === id || (id === 'smsc' && r.node === 'smsc'));

  if (!topo && !error) {
    return <div className="panel flow-panel"><div className="flow-skeleton" /></div>;
  }

  const nodes = topo?.nodes || [];
  const edges = topo?.edges || [];
  const counts = edges.reduce<Record<string, number>>((m, e) => { m[e.state] = (m[e.state] || 0) + 1; return m; }, {});
  const broken = edges.filter((e) => e.state === 'down' || e.state === 'warn');
  const pairSeen: Record<string, number> = {};

  return (
    <div className="panel flow-panel">
      <div className="flow-head">
        <div>
          <h3>{title}</h3>
          <span className="sub">
            {subtitle || 'Records crossing each link right now. Click a box or a link for details.'}
            {topo?.asOf && <> · updated {new Date(topo.asOf).toLocaleTimeString()}</>}
          </span>
        </div>
        <div className="flow-actions">
          <span className="flow-legend"><i style={{ background: 'var(--ok)' }} />Flowing {counts.ok || 0}</span>
          <span className="flow-legend"><i style={{ background: 'var(--faint)' }} />Idle {counts.idle || 0}</span>
          <span className="flow-legend"><i style={{ background: 'var(--warn)' }} />Warning {counts.warn || 0}</span>
          <span className="flow-legend"><i style={{ background: 'var(--bad)' }} />Broken {counts.down || 0}</span>
          <button className="btn pri" onClick={validate} disabled={checking}>{checking ? 'Checking every hop…' : 'Validate links'}</button>
        </div>
      </div>

      {error && <div className="flow-banner bad">Map unavailable: {error}</div>}
      {topo?.error && <div className="flow-banner bad">{topo.error}. Showing the last known layout.</div>}
      {broken.length > 0 && (
        <div className="flow-banner warn">
          {broken.length === 1 ? '1 link needs attention: ' : `${broken.length} links need attention: `}
          {broken.map((e, i) => (
            <button key={e.id} className="flow-link" onClick={() => setSelected({ kind: 'edge', edge: e })}>
              {nodes.find((n) => n.id === e.from)?.label} → {nodes.find((n) => n.id === e.to)?.label}{i < broken.length - 1 ? ',' : ''}
            </button>
          ))}
        </div>
      )}
      {check && (
        <div className={`flow-banner ${check.ok ? 'ok' : 'bad'}`}>
          {check.ok
            ? `All ${check.results.length} hops answered (slowest ${Math.max(...check.results.map((r) => r.ms))} ms).`
            : `${check.results.filter((r) => !r.ok).length} of ${check.results.length} hops did not answer: ${check.results.filter((r) => !r.ok).map((r) => r.node).join(', ')}.`}
          <span className="flow-dim"> Checked {new Date(check.checkedAt).toLocaleTimeString()}.</span>
        </div>
      )}

      <div className="flow-body">
        <div className="flow-scroll">
          <svg viewBox={`0 0 ${W} ${H}`} className="flow-svg" role="img" aria-label="Map of DeviceLens services and the traffic between them">
            <defs>
              <marker id="flow-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
                <path d="M0,0 L10,5 L0,10 z" fill="context-stroke" />
              </marker>
            </defs>
            {edges.map((e) => {
              const key = [e.from, e.to].sort().join('|');
              const n = (pairSeen[key] = (pairSeen[key] ?? -1) + 1);
              const d = edgePath(e, n * 10);
              if (!d) return null;
              const c = color(e.state);
              const sel = selected?.kind === 'edge' && selected.edge.id === e.id;
              const rate = e.ratePerSec || 0;
              const moving = !reduced && e.state !== 'down' && rate > 0;
              const dur = Math.max(1.2, 6 - Math.log10(1 + rate) * 2.4);
              const dots = rate > 50 ? 3 : rate > 2 ? 2 : 1;
              return (
                <g key={e.id} className={`flow-edge ${e.state}${sel ? ' sel' : ''}`} onClick={() => setSelected({ kind: 'edge', edge: e })}>
                  <path d={d} className="flow-hit" />
                  <path d={d} className="flow-line" stroke={c} markerEnd="url(#flow-arrow)" />
                  {e.state === 'down' && <path d={d} className="flow-broken" stroke={c} />}
                  {moving && Array.from({ length: dots }).map((_, i) => (
                    <circle key={i} r={3.4} fill={c} className="flow-dot">
                      <animateMotion dur={`${dur}s`} repeatCount="indefinite" begin={`${(i * dur) / dots}s`} path={d} />
                    </circle>
                  ))}
                </g>
              );
            })}
            {nodes.map((nd) => {
              const p = POS[nd.id];
              if (!p) return null;
              const c = color(nd.state);
              const ck = checkFor(nd.id);
              const sel = selected?.kind === 'node' && selected.node.id === nd.id;
              return (
                <g key={nd.id} transform={`translate(${p[0]},${p[1]})`} className={`flow-node ${nd.kind} ${nd.state}${sel ? ' sel' : ''}`}
                  onClick={() => setSelected({ kind: 'node', node: nd })} tabIndex={0} role="button" aria-label={`${nd.label}: ${STATE_LABEL[nd.state] || nd.state}`}
                  onKeyDown={(ev) => { if (ev.key === 'Enter') setSelected({ kind: 'node', node: nd }); }}>
                  <rect width={NW} height={NH} rx={12} className="flow-box" />
                  <rect x={0} y={10} width={3} height={NH - 20} rx={1.5} fill={c} />
                  <circle cx={NW - 16} cy={16} r={5} fill={c} className={nd.state === 'ok' ? 'flow-pulse' : nd.state === 'down' ? 'flow-alarm' : ''} />
                  <text x={14} y={25} className="flow-title">{nd.label}</text>
                  <text x={14} y={44} className="flow-sub">{nd.note || STATE_LABEL[nd.state] || nd.state}{ck ? ` · ${ck.ok ? `${ck.ms} ms` : 'no answer'}` : ''}</text>
                  {ck && (
                    <g transform={`translate(${NW - 22},${NH - 22})`}>
                      <circle r={8} cx={8} cy={8} fill={ck.ok ? 'var(--ok)' : 'var(--bad)'} />
                      <path d={ck.ok ? 'M4,8.5 L7,11 L12,5.5' : 'M5,5 L11,11 M11,5 L5,11'} stroke="var(--s1)" strokeWidth={2} fill="none" strokeLinecap="round" />
                    </g>
                  )}
                </g>
              );
            })}
          </svg>
        </div>

        <aside className="flow-side">
          {!selected && (
            <>
              <div className="eyebrow">How to read this</div>
              <p>Dots moving along a link are records crossing it; faster dots mean more traffic. A grey link had nothing in the last two minutes, which is normal for partners that call rarely.</p>
              <p>Red means one side is not answering. Amber means errors or a growing backlog. Press <b>Validate links</b> to ask every service directly.</p>
              <div className="eyebrow" style={{ marginTop: 14 }}>Busiest links</div>
              {[...edges].filter((e) => (e.ratePerSec || 0) > 0).sort((a, b) => (b.ratePerSec || 0) - (a.ratePerSec || 0)).slice(0, 5).map((e) => (
                <button key={e.id} className="flow-row" onClick={() => setSelected({ kind: 'edge', edge: e })}>
                  <span>{nodes.find((n) => n.id === e.from)?.label} → {nodes.find((n) => n.id === e.to)?.label}</span>
                  <b className="mono">{fmtRate(e.ratePerSec)}</b>
                </button>
              ))}
            </>
          )}
          {selected?.kind === 'node' && (() => {
            const nd = nodes.find((n) => n.id === selected.node.id) || selected.node;
            const ins = edges.filter((e) => e.to === nd.id);
            const outs = edges.filter((e) => e.from === nd.id);
            const ck = checkFor(nd.id);
            return (
              <>
                <div className="eyebrow">{nd.kind === 'partner' ? 'Partner' : nd.kind === 'network' ? 'Network side' : nd.kind === 'store' ? 'Storage' : 'Service'}</div>
                <h4>{nd.label}</h4>
                <span className={`chip ${nd.state === 'ok' ? 'ok' : nd.state === 'down' ? 'bad' : nd.state === 'warn' ? 'warn' : ''}`}><i />{STATE_LABEL[nd.state] || nd.state}</span>
                <p>{nd.detail}</p>
                {ck && <p className="mono" style={{ fontSize: 12 }}>Health check: {ck.ok ? 'answered' : 'failed'} {ck.answer ? `(${ck.answer})` : ''} in {ck.ms} ms</p>}
                {ins.length > 0 && <div className="eyebrow">Coming in</div>}
                {ins.map((e) => <EdgeRow key={e.id} e={e} nodes={nodes} other={e.from} onPick={() => setSelected({ kind: 'edge', edge: e })} />)}
                {outs.length > 0 && <div className="eyebrow" style={{ marginTop: 10 }}>Going out</div>}
                {outs.map((e) => <EdgeRow key={e.id} e={e} nodes={nodes} other={e.to} onPick={() => setSelected({ kind: 'edge', edge: e })} />)}
                <button className="btn sm" style={{ marginTop: 12 }} onClick={() => setSelected(null)}>Close</button>
              </>
            );
          })()}
          {selected?.kind === 'edge' && (() => {
            const e = edges.find((x) => x.id === selected.edge.id) || selected.edge;
            return (
              <>
                <div className="eyebrow">Link</div>
                <h4>{nodes.find((n) => n.id === e.from)?.label} → {nodes.find((n) => n.id === e.to)?.label}</h4>
                <span className={`chip ${e.state === 'ok' ? 'ok' : e.state === 'down' ? 'bad' : e.state === 'warn' ? 'warn' : ''}`}><i />{STATE_LABEL[e.state] || e.state}</span>
                <dl className="flow-dl">
                  <dt>Carries</dt><dd>{e.label}</dd>
                  <dt>Rate</dt><dd className="mono">{fmtRate(e.ratePerSec)}</dd>
                  {e.lag != null && <><dt>Waiting to be read</dt><dd className="mono">{e.lag.toLocaleString()} records</dd></>}
                  {e.errors != null && <><dt>Errors</dt><dd className="mono">{e.errors}</dd></>}
                  {e.heartbeat && <><dt>Last report</dt><dd>{new Date(e.heartbeat).toLocaleTimeString()}</dd></>}
                </dl>
                {e.why && <p><b>Why:</b> {e.why}</p>}
                {e.state === 'down' && <p className="flow-dim">Check that the service on the far side is running, then press Validate links.</p>}
                <button className="btn sm" style={{ marginTop: 12 }} onClick={() => setSelected(null)}>Close</button>
              </>
            );
          })()}
        </aside>
      </div>
    </div>
  );
};

const EdgeRow: React.FC<{ e: TopologyEdge; nodes: TopologyNode[]; other: string; onPick: () => void }> = ({ e, nodes, other, onPick }) => (
  <button className="flow-row" onClick={onPick}>
    <span><i className="flow-dotkey" style={{ background: color(e.state) }} />{nodes.find((n) => n.id === other)?.label} · {e.label}</span>
    <b className="mono">{fmtRate(e.ratePerSec)}</b>
  </button>
);
