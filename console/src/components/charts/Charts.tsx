import React, { useMemo, useState } from 'react';

/*
 * DeviceLens chart kit: small, dependency-free SVG charts that follow the console theme.
 * Colour: categorical series use --c1..--c8 in fixed order (validated set, light and dark steps in tokens.css),
 * a 9th category folds into "Other". Every chart has a hover read-out and a text label for each colour.
 */

export const SERIES = ['var(--c1)', 'var(--c2)', 'var(--c3)', 'var(--c4)', 'var(--c5)', 'var(--c6)', 'var(--c7)', 'var(--c8)'];
export type Datum = { label: string; value: number };

export const fmtN = (v: number) => (Math.abs(v) >= 1e6 ? `${(v / 1e6).toFixed(1)}M` : Math.abs(v) >= 1e4 ? `${(v / 1e3).toFixed(1)}K` : Math.round(v).toLocaleString());
export const fmtPct = (v: number, digits = 1) => `${(v * 100).toFixed(digits)}%`;

/** Keep the first n-1 categories and fold the rest into "Other". */
export function foldOther(data: Datum[], n = 8): Datum[] {
  const merged = new Map<string, number>();
  data.forEach(d => merged.set(d.label, (merged.get(d.label) || 0) + d.value));   // same label twice -> one slice
  const sorted = [...merged.entries()].map(([label, value]) => ({ label, value })).sort((a, b) => (a.label === 'Other' ? 1 : b.label === 'Other' ? -1 : b.value - a.value));
  if (sorted.length <= n) return sorted;
  const rest = sorted.slice(n - 1).reduce((s, d) => s + d.value, 0);
  return [...sorted.slice(0, n - 1).filter(d => d.label !== 'Other'), { label: 'Other', value: rest + (sorted.slice(0, n - 1).find(d => d.label === 'Other')?.value || 0) }];
}

export const Card: React.FC<{ title: string; sub?: string; right?: React.ReactNode; children: React.ReactNode; style?: React.CSSProperties }> = ({ title, sub, right, children, style }) => (
  <div className="panel" style={{ padding: '16px 18px', minWidth: 0, ...style }}>
    <div style={{ display: 'flex', justifyContent: 'space-between', gap: 10, alignItems: 'baseline', marginBottom: 12 }}>
      <div>
        <div style={{ fontWeight: 600, fontSize: 14, color: 'var(--fg)' }}>{title}</div>
        {sub && <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 2 }}>{sub}</div>}
      </div>
      {right}
    </div>
    {children}
  </div>
);

export const Stat: React.FC<{ label: string; value: string; note?: string; tone?: 'ok' | 'warn' | 'bad' }> = ({ label, value, note, tone }) => (
  <div className="panel" style={{ padding: '14px 16px', minWidth: 0 }}>
    <div className="eyebrow" style={{ fontSize: 10.5 }}>{label}</div>
    <div style={{ font: '600 26px var(--f)', letterSpacing: '-.02em', color: 'var(--fg)', marginTop: 6 }}>{value}</div>
    {note && <div style={{ fontSize: 12, marginTop: 4, color: tone ? `var(--${tone})` : 'var(--mut)' }}>{note}</div>}
  </div>
);

const Legend: React.FC<{ items: { label: string; color: string; value?: string }[]; active?: number | null; onHover?: (i: number | null) => void }> = ({ items, active, onHover }) => (
  <div style={{ display: 'grid', gap: 5, fontSize: 12.5, minWidth: 0 }}>
    {items.map((it, i) => (
      <div key={it.label} onMouseEnter={() => onHover?.(i)} onMouseLeave={() => onHover?.(null)}
           style={{ display: 'flex', alignItems: 'center', gap: 8, opacity: active == null || active === i ? 1 : 0.45, cursor: 'default', minWidth: 0 }}>
        <i style={{ width: 10, height: 10, borderRadius: 3, background: it.color, flex: 'none' }} />
        <span style={{ color: 'var(--fg2)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{it.label}</span>
        {it.value && <span className="mono" style={{ marginLeft: 'auto', color: 'var(--mut)', fontSize: 12 }}>{it.value}</span>}
      </div>
    ))}
  </div>
);

/** Donut with centre total and a legend carrying each slice's share; hover a slice or a legend row. */
export const Donut: React.FC<{ data: Datum[]; centerLabel?: string; size?: number; colors?: string[] }> = ({ data, centerLabel = 'total', size = 168, colors = SERIES }) => {
  const [hover, setHover] = useState<number | null>(null);
  const d = foldOther(data.filter(x => x.value > 0));
  const total = d.reduce((s, x) => s + x.value, 0) || 1;
  const R = 50, r = 34, gap = d.length > 1 ? 0.012 : 0;
  let a0 = -Math.PI / 2;
  const arcs = d.map((x, i) => {
    const sweep = (x.value / total) * Math.PI * 2;
    const s = a0 + gap, e = a0 + sweep - gap;
    a0 += sweep;
    const large = e - s > Math.PI ? 1 : 0;
    const p = (rad: number, ang: number) => `${60 + rad * Math.cos(ang)} ${60 + rad * Math.sin(ang)}`;
    const path = sweep >= Math.PI * 2 - 0.001
      ? `M ${p(R, 0)} A ${R} ${R} 0 1 1 ${p(R, Math.PI)} A ${R} ${R} 0 1 1 ${p(R, 0)} M ${p(r, 0)} A ${r} ${r} 0 1 0 ${p(r, Math.PI)} A ${r} ${r} 0 1 0 ${p(r, 0)}`
      : `M ${p(R, s)} A ${R} ${R} 0 ${large} 1 ${p(R, e)} L ${p(r, e)} A ${r} ${r} 0 ${large} 0 ${p(r, s)} Z`;
    return { path, color: x.label === 'Other' ? 'var(--faint)' : colors[i % colors.length], ...x };
  });
  const shown = hover != null ? arcs[hover] : null;
  return (
    <div style={{ display: 'grid', gridTemplateColumns: `${size}px minmax(0, 1fr)`, gap: 18, alignItems: 'center' }}>
      <svg viewBox="0 0 120 120" width={size} height={size} role="img" aria-label={d.map(x => `${x.label} ${fmtPct(x.value / total)}`).join(', ')}>
        {arcs.map((a, i) => (
          <path key={a.label} d={a.path} fill={a.color} fillRule="evenodd" opacity={hover == null || hover === i ? 1 : 0.35}
                style={{ transition: 'opacity .15s', cursor: 'default' }} onMouseEnter={() => setHover(i)} onMouseLeave={() => setHover(null)} />
        ))}
        <text x={60} y={58} textAnchor="middle" fontSize={shown ? 13 : 15} fontWeight={600} fill="var(--fg)">{shown ? fmtPct(shown.value / total) : fmtN(total)}</text>
        <text x={60} y={72} textAnchor="middle" fontSize={7.5} fill="var(--mut)">{shown ? shown.label.slice(0, 18) : centerLabel}</text>
      </svg>
      <Legend items={arcs.map(a => ({ label: a.label, color: a.color, value: `${fmtPct(a.value / total)}` }))} active={hover} onHover={setHover} />
    </div>
  );
};

/** Ranked horizontal bars with value and share. */
export const BarList: React.FC<{ data: Datum[]; total?: number; color?: string; max?: number; format?: (v: number) => string }> = ({ data, total, color = 'var(--c1)', max = 12, format = fmtN }) => {
  const rows = data.slice(0, max);
  const top = Math.max(1, ...rows.map(r => r.value));
  return (
    <div style={{ display: 'grid', gap: 8 }}>
      {rows.map(r => (
        <div key={r.label} title={`${r.label}: ${format(r.value)}${total ? ` (${fmtPct(r.value / total)})` : ''}`}>
          <div style={{ display: 'flex', justifyContent: 'space-between', gap: 10, fontSize: 12.5, marginBottom: 4 }}>
            <span style={{ color: 'var(--fg2)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{r.label}</span>
            <span className="mono" style={{ color: 'var(--mut)', fontSize: 12, flex: 'none' }}>{format(r.value)}{total ? ` · ${fmtPct(r.value / total)}` : ''}</span>
          </div>
          <div style={{ height: 7, borderRadius: 4, background: 'var(--s3)' }}>
            <div style={{ width: `${(100 * r.value) / top}%`, height: '100%', borderRadius: 4, background: color, transition: 'width .4s var(--ease)' }} />
          </div>
        </div>
      ))}
    </div>
  );
};

/** Vertical columns (one series, or stacked) over ordered categories, with a hover read-out. */
export const Columns: React.FC<{ labels: string[]; series: { name: string; values: number[]; color?: string }[]; height?: number; stacked?: boolean; format?: (v: number) => string }> = ({ labels, series, height = 170, stacked = true, format = fmtN }) => {
  const [hover, setHover] = useState<number | null>(null);
  const W = 640, H = height, padL = 36, padB = 22;
  const totals = labels.map((_, i) => series.reduce((s, x) => s + (x.values[i] || 0), 0));
  const max = Math.max(1, ...(stacked ? totals : series.flatMap(s => s.values)));
  const bw = (W - padL) / Math.max(1, labels.length);
  const y = (v: number) => H - padB - (v / max) * (H - padB - 8);
  const step = Math.max(1, Math.ceil(labels.length / 10));
  return (
    <div style={{ position: 'relative' }}>
      <svg viewBox={`0 0 ${W} ${H}`} style={{ width: '100%', height: 'auto' }} role="img" aria-label={series.map(s => s.name).join(', ')} onMouseLeave={() => setHover(null)}>
        {[0, 0.5, 1].map(f => (
          <g key={f}>
            <line x1={padL} x2={W} y1={y(max * f)} y2={y(max * f)} stroke="var(--line)" />
            <text x={padL - 6} y={y(max * f) + 3} fontSize={9.5} textAnchor="end" fill="var(--faint)">{format(max * f)}</text>
          </g>
        ))}
        {labels.map((l, i) => {
          let base = 0;
          return (
            <g key={l} onMouseEnter={() => setHover(i)}>
              <rect x={padL + i * bw} y={0} width={bw} height={H - padB} fill="transparent" />
              {series.map((s, si) => {
                const v = s.values[i] || 0;
                const yTop = y(stacked ? base + v : v), yBot = y(stacked ? base : 0);
                if (stacked) base += v;
                const w = stacked ? bw - 3 : (bw - 3) / series.length;
                const x = padL + i * bw + 1.5 + (stacked ? 0 : si * w);
                return <rect key={s.name} x={x} y={yTop} width={Math.max(1, w)} height={Math.max(0, yBot - yTop - (stacked && si > 0 ? 1 : 0))} rx={2}
                             fill={s.color || SERIES[si]} opacity={hover == null || hover === i ? 1 : 0.55} />;
              })}
              {i % step === 0 && <text x={padL + i * bw + bw / 2} y={H - 6} fontSize={9.5} textAnchor="middle" fill="var(--faint)">{l}</text>}
            </g>
          );
        })}
      </svg>
      {hover != null && (
        <div className="panel" style={{ position: 'absolute', top: 0, left: `${Math.min(80, ((padL + hover * bw) / W) * 100)}%`, padding: '6px 9px', fontSize: 12, pointerEvents: 'none', zIndex: 2 }}>
          <b>{labels[hover]}</b>
          {series.map((s, si) => <div key={s.name}><i style={{ display: 'inline-block', width: 8, height: 8, borderRadius: 2, background: s.color || SERIES[si], marginRight: 6 }} />{s.name}: <span className="mono">{format(s.values[hover] || 0)}</span></div>)}
        </div>
      )}
      {series.length > 1 && <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap', marginTop: 6 }}>
        {series.map((s, si) => <span key={s.name} style={{ fontSize: 12, color: 'var(--mut)' }}><i style={{ display: 'inline-block', width: 9, height: 9, borderRadius: 2, background: s.color || SERIES[si], marginRight: 6 }} />{s.name}</span>)}
      </div>}
    </div>
  );
};

/** Lines (or stacked areas) over time with a crosshair read-out. */
export const TimeSeries: React.FC<{ x: string[]; series: { name: string; values: number[] }[]; stacked?: boolean; height?: number; format?: (v: number) => string }> = ({ x, series, stacked = false, height = 190, format = fmtN }) => {
  const [hover, setHover] = useState<number | null>(null);
  const W = 680, H = height, padL = 40, padB = 22;
  const tops = useMemo(() => {
    let base = x.map(() => 0);
    return series.map(s => {
      const top = s.values.map((v, i) => (stacked ? base[i] : 0) + (v || 0));
      const out = { top, base };
      base = stacked ? top : base;
      return out;
    });
  }, [x, series, stacked]);
  const max = Math.max(1, ...tops.flatMap(t => t.top));
  const px = (i: number) => padL + (x.length <= 1 ? (W - padL) / 2 : (i * (W - padL - 6)) / (x.length - 1));
  const py = (v: number) => H - padB - (v / max) * (H - padB - 8);
  const step = Math.max(1, Math.ceil(x.length / 8));
  return (
    <div style={{ position: 'relative' }}>
      <svg viewBox={`0 0 ${W} ${H}`} style={{ width: '100%', height: 'auto' }} role="img" aria-label={series.map(s => s.name).join(', ')}
           onMouseMove={e => { const r = (e.currentTarget as SVGSVGElement).getBoundingClientRect(); const vx = ((e.clientX - r.left) / r.width) * W;
             setHover(Math.max(0, Math.min(x.length - 1, Math.round(((vx - padL) / (W - padL - 6)) * (x.length - 1))))); }}
           onMouseLeave={() => setHover(null)}>
        {[0, 0.5, 1].map(f => (
          <g key={f}><line x1={padL} x2={W} y1={py(max * f)} y2={py(max * f)} stroke="var(--line)" />
            <text x={padL - 6} y={py(max * f) + 3} fontSize={9.5} textAnchor="end" fill="var(--faint)">{format(max * f)}</text></g>
        ))}
        {x.map((l, i) => i % step === 0 && <text key={l} x={px(i)} y={H - 6} fontSize={9.5} textAnchor="middle" fill="var(--faint)">{l}</text>)}
        {tops.map((t, si) => {
          const line = t.top.map((v, i) => `${px(i)},${py(v)}`).join(' ');
          const area = `${line} ${t.base.map((v, i) => `${px(i)},${py(v)}`).reverse().join(' ')}`;
          return (
            <g key={series[si].name}>
              {stacked && <polygon points={area} fill={SERIES[si]} opacity={0.22} />}
              <polyline points={line} fill="none" stroke={SERIES[si]} strokeWidth={2} strokeLinejoin="round" />
              {x.length <= 2 && t.top.map((v, i) => <circle key={i} cx={px(i)} cy={py(v)} r={4} fill={SERIES[si]} stroke="var(--s1)" strokeWidth={2} />)}
            </g>
          );
        })}
        {hover != null && (
          <g>
            <line x1={px(hover)} x2={px(hover)} y1={8} y2={H - padB} stroke="var(--line2)" />
            {tops.map((t, si) => <circle key={si} cx={px(hover)} cy={py(t.top[hover])} r={4} fill={SERIES[si]} stroke="var(--s1)" strokeWidth={2} />)}
          </g>
        )}
      </svg>
      {hover != null && (
        <div className="panel" style={{ position: 'absolute', top: 0, left: `${Math.min(78, (px(hover) / W) * 100 + 2)}%`, padding: '6px 9px', fontSize: 12, pointerEvents: 'none', zIndex: 2 }}>
          <b>{x[hover]}</b>
          {series.map((s, si) => <div key={s.name}><i style={{ display: 'inline-block', width: 8, height: 8, borderRadius: 2, background: SERIES[si], marginRight: 6 }} />{s.name}: <span className="mono">{format(s.values[hover] || 0)}</span></div>)}
        </div>
      )}
      <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap', marginTop: 6 }}>
        {series.map((s, si) => <span key={s.name} style={{ fontSize: 12, color: 'var(--mut)' }}><i style={{ display: 'inline-block', width: 9, height: 9, borderRadius: 2, background: SERIES[si], marginRight: 6 }} />{s.name}</span>)}
      </div>
    </div>
  );
};

/** Rows x columns of shares (0..1), one hue light -> dark; every cell carries its value. */
export const Heatmap: React.FC<{ rows: string[]; cols: string[]; values: number[][]; format?: (v: number) => string; rowNote?: string[] }> = ({ rows, cols, values, format = v => fmtPct(v, 0), rowNote }) => {
  const max = Math.max(0.0001, ...values.flat());
  return (
    <div style={{ overflowX: 'auto' }}>
      <table style={{ borderCollapse: 'separate', borderSpacing: 3, width: '100%', fontSize: 12 }}>
        <thead><tr><th />{cols.map(c => <th key={c} style={{ fontWeight: 500, color: 'var(--mut)', fontSize: 11, textAlign: 'center', padding: '0 2px 4px' }}>{c}</th>)}</tr></thead>
        <tbody>{rows.map((r, ri) => (
          <tr key={r}>
            <td style={{ color: 'var(--fg2)', whiteSpace: 'nowrap', paddingRight: 8 }}>{r}{rowNote && <span className="mono" style={{ color: 'var(--faint)', marginLeft: 6, fontSize: 11 }}>{rowNote[ri]}</span>}</td>
            {cols.map((c, ci) => {
              const v = values[ri][ci] || 0;
              const a = v / max;
              return (
                <td key={c} title={`${r} · ${c}: ${format(v)}`} className="mono"
                    style={{ textAlign: 'center', padding: '7px 4px', borderRadius: 4, fontSize: 11.5,
                      background: `color-mix(in srgb, var(--c1) ${Math.round(8 + a * 82)}%, var(--s2))`, color: a > 0.55 ? '#fff' : 'var(--fg2)' }}>
                  {format(v)}
                </td>
              );
            })}
          </tr>
        ))}</tbody>
      </table>
    </div>
  );
};

/** Two-column flow (Sankey-style): where users came from (left) and went to (right); band width = volume. */
export const Flows: React.FC<{ flows: { from: string; to: string; value: number }[]; maxNodes?: number; height?: number }> = ({ flows, maxNodes = 7, height = 300 }) => {
  const [hover, setHover] = useState<string | null>(null);
  const pick = (key: 'from' | 'to') => {
    const tot = new Map<string, number>();
    flows.forEach(f => tot.set(f[key], (tot.get(f[key]) || 0) + f.value));
    const top = [...tot.entries()].sort((a, b) => b[1] - a[1]).slice(0, maxNodes - 1).map(e => e[0]);
    return (n: string) => (top.includes(n) ? n : 'Other');
  };
  const nf = pick('from'), nt = pick('to');
  const agg = new Map<string, number>();
  flows.forEach(f => { const k = `${nf(f.from)}→${nt(f.to)}`; agg.set(k, (agg.get(k) || 0) + f.value); });
  const links = [...agg.entries()].map(([k, v]) => { const [a, b] = k.split('→'); return { a, b, v }; });
  const total = links.reduce((s, l) => s + l.v, 0) || 1;
  const order = (side: 'a' | 'b') => {
    const t = new Map<string, number>();
    links.forEach(l => t.set(l[side], (t.get(l[side]) || 0) + l.v));
    return [...t.entries()].sort((x, y) => (x[0] === 'Other' ? 1 : y[0] === 'Other' ? -1 : y[1] - x[1]));
  };
  const L = order('a'), R = order('b');
  const W = 680, H = height, nodeW = 10, gapN = 6, xL = 150, xR = W - 150;
  const scale = (H - gapN * (Math.max(L.length, R.length) - 1)) / total;
  const brandColor = new Map<string, string>();
  [...new Set([...L.map(x => x[0]), ...R.map(x => x[0])])].forEach((n, i) => brandColor.set(n, n === 'Other' ? 'var(--faint)' : SERIES[i % SERIES.length]));
  const place = (nodes: [string, number][]) => {
    let y = 0;
    const pos = new Map<string, { y: number; h: number; off: number }>();
    nodes.forEach(([n, v]) => { const h = Math.max(2, v * scale); pos.set(n, { y, h, off: 0 }); y += h + gapN; });
    return pos;
  };
  const pl = place(L), pr = place(R);
  const sorted = [...links].sort((x, y) => y.v - x.v);
  return (
    <div>
      <svg viewBox={`0 0 ${W} ${H}`} style={{ width: '100%', height: 'auto' }} role="img" aria-label="Brand switching flows" onMouseLeave={() => setHover(null)}>
        {sorted.map(l => {
          const a = pl.get(l.a)!, b = pr.get(l.b)!;
          const h = Math.max(1, l.v * scale);
          const y0 = a.y + a.off + h / 2, y1 = b.y + b.off + h / 2;
          a.off += h; b.off += h;
          const key = `${l.a}→${l.b}`;
          const on = hover == null || hover === key || hover === l.a || hover === `>${l.b}`;
          return (
            <path key={key} d={`M ${xL + nodeW} ${y0} C ${(xL + xR) / 2} ${y0}, ${(xL + xR) / 2} ${y1}, ${xR} ${y1}`} fill="none"
                  stroke={brandColor.get(l.a)} strokeWidth={h} strokeOpacity={on ? (l.a === l.b ? 0.18 : 0.42) : 0.06}
                  onMouseEnter={() => setHover(key)}>
              <title>{`${l.a} → ${l.b}: ${l.v.toLocaleString()} (${fmtPct(l.v / total)})`}</title>
            </path>
          );
        })}
        {L.map(([n, v]) => { const p = pl.get(n)!; return (
          <g key={`l${n}`} onMouseEnter={() => setHover(n)} style={{ cursor: 'default' }}>
            <rect x={xL} y={p.y} width={nodeW} height={p.h} rx={2} fill={brandColor.get(n)} />
            <text x={xL - 8} y={p.y + p.h / 2 + 4} fontSize={11.5} textAnchor="end" fill="var(--fg2)">{n} <tspan fill="var(--faint)" fontSize={10}>{fmtN(v)}</tspan></text>
          </g>); })}
        {R.map(([n, v]) => { const p = pr.get(n)!; return (
          <g key={`r${n}`} onMouseEnter={() => setHover(`>${n}`)} style={{ cursor: 'default' }}>
            <rect x={xR} y={p.y} width={nodeW} height={p.h} rx={2} fill={brandColor.get(n)} />
            <text x={xR + nodeW + 8} y={p.y + p.h / 2 + 4} fontSize={11.5} fill="var(--fg2)">{n} <tspan fill="var(--faint)" fontSize={10}>{fmtN(v)}</tspan></text>
          </g>); })}
        <text x={xL + nodeW / 2} y={H - 2} fontSize={10} textAnchor="middle" fill="var(--faint)" />
      </svg>
      <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 11, color: 'var(--mut)', padding: '0 110px' }}><span>PREVIOUS HANDSET</span><span>NEW HANDSET</span></div>
    </div>
  );
};

/** "Capable vs using": two bars per capability. */
export const Adoption: React.FC<{ rows: { label: string; capable: number; used?: number | null }[]; total: number }> = ({ rows, total }) => (
  <div style={{ display: 'grid', gap: 12 }}>
    {rows.map(r => (
      <div key={r.label}>
        <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12.5, marginBottom: 5 }}>
          <span style={{ color: 'var(--fg2)' }}>{r.label}</span>
          <span className="mono" style={{ fontSize: 12, color: 'var(--mut)' }}>
            {fmtPct(r.capable / total)} capable{r.used != null ? ` · ${fmtPct(r.used / Math.max(1, r.capable))} of them using it` : ''}
          </span>
        </div>
        <div style={{ position: 'relative', height: 10, borderRadius: 5, background: 'var(--s3)' }} title={`${r.label}: ${fmtN(r.capable)} capable${r.used != null ? `, ${fmtN(r.used)} using` : ''}`}>
          <div style={{ position: 'absolute', inset: 0, width: `${(100 * r.capable) / total}%`, borderRadius: 5, background: 'color-mix(in srgb, var(--c1) 35%, transparent)' }} />
          {r.used != null && <div style={{ position: 'absolute', inset: 0, width: `${(100 * r.used) / total}%`, borderRadius: 5, background: 'var(--c1)' }} />}
        </div>
      </div>
    ))}
    <div style={{ display: 'flex', gap: 14, fontSize: 11.5, color: 'var(--mut)' }}>
      <span><i style={{ display: 'inline-block', width: 9, height: 9, borderRadius: 2, background: 'color-mix(in srgb, var(--c1) 35%, transparent)', marginRight: 6 }} />device capable</span>
      <span><i style={{ display: 'inline-block', width: 9, height: 9, borderRadius: 2, background: 'var(--c1)', marginRight: 6 }} />seen using it (30 days)</span>
    </div>
  </div>
);

/** Tiny trend line for a KPI tile (no axes; the tile's number is the read-out). */
export const Spark: React.FC<{ values: number[]; color?: string; height?: number }> = ({ values, color = 'var(--c1)', height = 34 }) => {
  if (values.length < 2) return <div style={{ height }} />;
  const W = 160, max = Math.max(1, ...values), min = Math.min(...values);
  const px = (i: number) => (i * W) / (values.length - 1);
  const py = (v: number) => height - 3 - ((v - min) / Math.max(1, max - min)) * (height - 6);
  const line = values.map((v, i) => `${px(i)},${py(v)}`).join(' ');
  return (
    <svg viewBox={`0 0 ${W} ${height}`} preserveAspectRatio="none" style={{ width: '100%', height }} aria-hidden="true">
      <polygon points={`0,${height} ${line} ${W},${height}`} fill={color} opacity={0.12} />
      <polyline points={line} fill="none" stroke={color} strokeWidth={1.8} strokeLinejoin="round" vectorEffect="non-scaling-stroke" />
    </svg>
  );
};
