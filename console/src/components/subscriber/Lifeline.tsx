import React, { useMemo, useRef, useState } from 'react';
import { SubscriberRelated, TimelineItem } from '../../types/contracts';

interface LifelineProps {
  timeline?: TimelineItem[];
  related?: SubscriberRelated | null;
  firstSeen?: string;
  imsi?: string;
  msisdn?: string;
  msisdnSince?: string;
}

const LANES = ['SIM', 'NUMBER', 'DEVICE', 'NETWORK', 'LOCATION', 'RISK'] as const;
type Lane = typeof LANES[number];
const LANE_LABEL: Record<Lane, string> = { SIM: 'SIM', NUMBER: 'NUMBER', DEVICE: 'DEVICE', NETWORK: 'RADIO / ROAMING', LOCATION: 'LOCATION', RISK: 'RISK' };
const SEV: Record<string, string> = { CRITICAL: 'var(--bad)', HIGH: 'var(--bad)', MEDIUM: 'var(--warn)', LOW: 'var(--acc)', INFO: 'var(--acc2)' };
const H = 3600_000, D = 24 * H;
const RANGES: { id: string; label: string; ms: number | null }[] = [
  { id: '6h', label: '6 h', ms: 6 * H }, { id: '1d', label: '24 h', ms: D }, { id: '2d', label: '2 days', ms: 2 * D },
  { id: '7d', label: '7 days', ms: 7 * D }, { id: '30d', label: '30 days', ms: 30 * D }, { id: 'all', label: 'All', ms: null },
];

function fmtTick(t: number, span: number): string {
  const d = new Date(t);
  if (span <= 2 * D) return d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  if (span <= 14 * D) return d.toLocaleDateString([], { weekday: 'short', day: 'numeric' });
  if (span <= 400 * D) return d.toLocaleDateString([], { day: 'numeric', month: 'short' });
  return String(d.getFullYear());
}

/** "Nice" tick step for a span: hours, days or weeks, about 6–10 ticks. */
function tickStep(span: number): number {
  const steps = [15 * 60_000, 30 * 60_000, H, 2 * H, 3 * H, 6 * H, 12 * H, D, 2 * D, 7 * D, 14 * D, 30 * D, 91 * D, 365 * D];
  return steps.find(s => span / s <= 9) || 365 * D;
}

/**
 * Swimlanes of one subscriber's history: SIM, number, device periods (one bar per handset), radio/roaming,
 * location moves and risk events. Choose a window (6 h … all history) or drag across the chart to zoom into a
 * stretch; events that would overlap at the current zoom merge into a counted cluster.
 */
export const Lifeline: React.FC<LifelineProps> = ({ timeline = [], related, firstSeen, imsi, msisdn }) => {
  const [tip, setTip] = useState<{ x: number; y: number; title: string; at: string; detail: string } | null>(null);
  const [range, setRange] = useState<string>('auto');
  const [zoom, setZoom] = useState<{ a: number; b: number } | null>(null);
  const [drag, setDrag] = useState<{ x0: number; x1: number } | null>(null);
  const svgRef = useRef<SVGSVGElement>(null);
  const W = 1000, x0 = 130, x1 = 980, top = 30, laneH = 38;
  const laneY = Object.fromEntries(LANES.map((l, i) => [l, top + 20 + i * laneH])) as Record<Lane, number>;
  const bottom = top + 20 + (LANES.length - 1) * laneH + 22;
  const now = Date.now();

  const history = useMemo(() => {
    const times = timeline.map(i => new Date(i.at).getTime()).filter(n => !Number.isNaN(n));
    if (firstSeen) times.push(new Date(firstSeen).getTime());
    (related?.devicesForSim || []).forEach(d => d.from && times.push(new Date(d.from).getTime()));
    return times.length ? Math.min(...times) : now - 7 * D;
  }, [timeline, firstSeen, related, now]);

  // auto: the smallest preset window that holds the whole history (so a 1-day-old SIM is not a dot at the edge)
  const autoMs = useMemo(() => {
    const age = now - history;
    return (RANGES.find(r => r.ms && r.ms >= age * 1.05) || RANGES[RANGES.length - 1]).ms;
  }, [history, now]);

  const { t0, t1 } = useMemo(() => {
    if (zoom) return { t0: zoom.a, t1: zoom.b };
    const sel = range === 'auto' ? autoMs : RANGES.find(r => r.id === range)?.ms ?? null;
    const start = sel == null ? history - (now - history) * 0.03 : now - sel;
    return { t0: start, t1: now + (now - start) * 0.02 };
  }, [range, zoom, autoMs, history, now]);

  const span = t1 - t0;
  const x = (t: string | number) => x0 + ((typeof t === 'number' ? t : new Date(t).getTime()) - t0) / span * (x1 - x0);
  const clampX = (v: number) => Math.min(x1, Math.max(x0, v));
  const inView = (t: number) => t >= t0 && t <= t1;

  const ticks = useMemo(() => {
    const step = tickStep(span);
    const out: number[] = [];
    const off = new Date().getTimezoneOffset() * 60_000;
    for (let t = Math.ceil((t0 - off) / step) * step + off; t <= t1; t += step) out.push(t);
    return out;
  }, [t0, t1, span]);

  const devices = related?.devicesForSim || [];
  const items = timeline.filter(i => (LANES as readonly string[]).includes(i.lane));

  // merge events closer than 9 px on the same lane into one counted marker
  const clusters = useMemo(() => {
    const out: { lane: Lane; x: number; list: TimelineItem[] }[] = [];
    const byLane = new Map<Lane, TimelineItem[]>();
    items.forEach(it => {
      const t = new Date(it.at).getTime();
      if (!inView(t)) return;
      const l = it.lane as Lane;
      byLane.set(l, [...(byLane.get(l) || []), it]);
    });
    byLane.forEach((list, lane) => {
      list.sort((a, b) => a.at.localeCompare(b.at));
      list.forEach(it => {
        const px = x(it.at);
        const last = out.length && out[out.length - 1].lane === lane ? out[out.length - 1] : null;
        if (last && px - last.x < 9) last.list.push(it);
        else out.push({ lane, x: px, list: [it] });
      });
    });
    return out;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [items, t0, t1]);
  const hidden = items.filter(it => !inView(new Date(it.at).getTime())).length;

  const svgX = (clientX: number) => {
    const r = svgRef.current?.getBoundingClientRect();
    return r ? ((clientX - r.left) / r.width) * W : 0;
  };
  const tAt = (px: number) => t0 + ((clampX(px) - x0) / (x1 - x0)) * span;
  const endDrag = () => {
    if (drag && Math.abs(drag.x1 - drag.x0) > 8) {
      const a = tAt(Math.min(drag.x0, drag.x1)), b = tAt(Math.max(drag.x0, drag.x1));
      if (b - a >= 10 * 60_000) setZoom({ a, b });
    }
    setDrag(null);
  };

  const worst = (list: TimelineItem[]) => {
    const order = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO'];
    return list.map(i => i.severity || 'INFO').sort((a, b) => order.indexOf(a) - order.indexOf(b))[0];
  };
  const label = (text: string, fromT: number, toT: number, y: number) => {
    const a = clampX(x(fromT)), b = clampX(x(toT));
    if (b - a < 40) return null;
    return <text x={a + 6} y={y + 4} fontSize={10.5} fill="var(--fg)">{text.slice(0, Math.floor((b - a - 10) / 6.2))}</text>;
  };
  const fs = firstSeen ? new Date(firstSeen).getTime() : null;

  return (
    <div style={{ position: 'relative' }}>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, alignItems: 'center', marginBottom: 8 }}>
        {RANGES.map(r => (
          <button key={r.id} type="button" className={`chip sm ${!zoom && (range === r.id || (range === 'auto' && r.ms === autoMs)) ? 'acc' : ''}`}
                  style={{ cursor: 'pointer' }} onClick={() => { setZoom(null); setRange(r.id); }}>{r.label}</button>
        ))}
        {zoom && <button type="button" className="chip sm warn" style={{ cursor: 'pointer' }} onClick={() => setZoom(null)}>Reset zoom</button>}
        <span style={{ fontSize: 11, color: 'var(--mut)', marginLeft: 6 }}>
          Drag across the chart to zoom in{hidden ? ` · ${hidden} event${hidden > 1 ? 's' : ''} outside this window` : ''}
        </span>
      </div>
      <div style={{ overflowX: 'auto' }}>
        <svg ref={svgRef} viewBox={`0 0 ${W} ${bottom + 16}`} style={{ width: '100%', minWidth: 640, height: 'auto', userSelect: 'none', cursor: 'crosshair' }}
             role="img" aria-label="Subscriber lifeline"
             onMouseDown={e => { const p = svgX(e.clientX); if (p >= x0) setDrag({ x0: p, x1: p }); }}
             onMouseMove={e => drag && setDrag({ ...drag, x1: svgX(e.clientX) })}
             onMouseUp={endDrag} onMouseLeave={() => { setDrag(null); setTip(null); }}>
          <defs><clipPath id="ll-clip"><rect x={x0} y={0} width={x1 - x0} height={bottom + 16} /></clipPath></defs>
          {ticks.map(t => (
            <g key={t}>
              <line x1={x(t)} x2={x(t)} y1={top} y2={bottom} stroke="var(--line)" strokeDasharray="2 4" />
              <text x={x(t)} y={top - 8} fontSize={11} textAnchor="middle" fill="var(--faint)">{fmtTick(t, span)}</text>
            </g>
          ))}
          {LANES.map(l => (
            <g key={l}>
              <text x={10} y={laneY[l] + 4} fontSize={10.5} fill={l === 'RISK' ? 'var(--bad)' : 'var(--mut)'} style={{ letterSpacing: '.06em' }}>{LANE_LABEL[l]}</text>
              <line x1={x0} x2={x1} y1={laneY[l]} y2={laneY[l]} stroke="var(--line)" />
            </g>
          ))}
          <g clipPath="url(#ll-clip)">
            {fs != null && (
              <>
                <rect x={x(fs)} y={laneY.SIM - 7} width={Math.max(2, x(now) - x(fs))} height={14} rx={4} fill="var(--acc)" opacity={0.18} />
                {label(`IMSI ${imsi}`, fs, now, laneY.SIM)}
                {msisdn && (
                  <>
                    <rect x={x(fs)} y={laneY.NUMBER - 7} width={Math.max(2, x(now) - x(fs))} height={14} rx={4} fill="var(--acc2)" opacity={0.18} />
                    {label(`+${msisdn}`, fs, now, laneY.NUMBER)}
                  </>
                )}
              </>
            )}
            {devices.map((d, i) => {
              const from = d.from ? new Date(d.from).getTime() : t0;
              const to = d.to ? new Date(d.to).getTime() : now;
              const w = Math.max(3, x(to) - x(from));
              return (
                <g key={i} onMouseEnter={() => setTip({ x: clampX(x(from) + w / 2), y: laneY.DEVICE, title: d.name || `TAC ${d.tac}`, at: `${d.from?.slice(0, 16).replace('T', ' ') || '?'} → ${d.to?.slice(0, 16).replace('T', ' ') || 'now'}`, detail: `IMEI ${d.imei}` })}
                   onMouseLeave={() => setTip(null)}>
                  <rect x={x(from)} y={laneY.DEVICE - 8} width={w} height={16} rx={4} fill={!d.to ? 'var(--acc)' : 'var(--s3, #3a4250)'} opacity={!d.to ? 0.5 : 0.6} />
                  {label(d.name || d.tac, from, to, laneY.DEVICE)}
                </g>
              );
            })}
            {clusters.map((c, i) => {
              const sev = worst(c.list);
              const n = c.list.length;
              return (
                <g key={i} style={{ cursor: 'pointer' }}
                   onMouseEnter={() => setTip({ x: c.x, y: laneY[c.lane], title: n > 1 ? `${n} events` : c.list[0].title,
                     at: n > 1 ? `${c.list[0].at.replace('T', ' ').slice(0, 16)} → ${c.list[n - 1].at.replace('T', ' ').slice(0, 16)}` : c.list[0].at.replace('T', ' ').slice(0, 16),
                     detail: n > 1 ? c.list.slice(-4).map(it => it.title).join(' · ') + (n > 4 ? ' …  drag to zoom' : '') : c.list[0].detail })}
                   onMouseLeave={() => setTip(null)}>
                  <circle cx={c.x} cy={laneY[c.lane]} r={n > 1 ? 8 : sev !== 'INFO' ? 6 : 4.5} fill={SEV[sev] || 'var(--acc2)'} stroke="var(--s1)" strokeWidth={1.5} />
                  {n > 1 && <text x={c.x} y={laneY[c.lane] + 3.5} fontSize={9} textAnchor="middle" fill="#fff" fontWeight={600}>{n > 99 ? '99+' : n}</text>}
                </g>
              );
            })}
          </g>
          {inView(now) && (
            <>
              <line x1={x(now)} x2={x(now)} y1={top} y2={bottom} stroke="var(--acc)" strokeWidth={1.5} />
              <text x={x(now)} y={bottom + 12} fontSize={10} textAnchor="middle" fill="var(--acc)">now</text>
            </>
          )}
          {drag && <rect x={Math.min(drag.x0, drag.x1)} y={top} width={Math.abs(drag.x1 - drag.x0)} height={bottom - top} fill="var(--acc)" opacity={0.12} />}
        </svg>
      </div>
      {tip && (
        <div className="panel" style={{ position: 'absolute', left: `${(tip.x / W) * 100}%`, top: tip.y + 52, transform: 'translateX(-50%)', padding: '8px 10px', fontSize: 12,
          pointerEvents: 'none', maxWidth: 340, zIndex: 2 }}>
          <b>{tip.title}</b>
          <div className="mono" style={{ color: 'var(--mut)', fontSize: 11 }}>{tip.at}</div>
          <div style={{ marginTop: 2 }}>{tip.detail}</div>
        </div>
      )}
      {items.length === 0 && devices.length === 0 && (
        <div style={{ color: 'var(--mut)', fontSize: 13, padding: '6px 0' }}>No history yet: events appear here as the subscriber is observed.</div>
      )}
    </div>
  );
};
