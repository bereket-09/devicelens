import React, { useEffect, useMemo, useRef, useState } from 'react';
import { api, ScoringPreview } from '../../api/client';
import { ScoringConfig, EXAMPLES, scoreOf, SUPERSEDES } from '../../lib/caseScoring';
import { eventName, EVENT_HINTS } from '../../lib/eventNames';
import { useToast } from '../../context/ToastContext';
import { useAuth } from '../../context/AuthContext';
import { BarList, fmtN } from '../charts/Charts';

/*
 * "When does a subscriber reach an analyst?" Signals earn points, points add up per SIM (or device) over a
 * rolling window, known combinations earn a bonus, and a case opens at the threshold. Every slider shows its
 * effect twice: on worked examples (computed here with the same maths as the server) and on the last 14 days
 * of real events (estimated by the server).
 */

const ORDER = ['SIM_SWAP', 'SIM_HOPPING', 'IOT_SIM_IN_HANDSET', 'IMEI_SHARED', 'SIM_BOX_SUSPECT', 'BLOCKED_DEVICE', 'INVALID_IMEI',
  'MSISDN_CHANGE', 'NUMBER_RECYCLED', 'DEVICE_CHANGE', 'NEW_SIM_IN_DEVICE', 'CUSTOM_RULE'];

export const CaseScoringPanel: React.FC = () => {
  const { addToast } = useToast();
  const { hasRole } = useAuth();
  const canEdit = hasRole('fraud') || hasRole('admin');
  const [saved, setSaved] = useState<ScoringConfig | null>(null);
  const [cfg, setCfg] = useState<ScoringConfig | null>(null);
  const [meta, setMeta] = useState<{ ruleSetVersion?: number; updatedBy?: string; updatedAt?: string; custom?: boolean }>({});
  const [preview, setPreview] = useState<ScoringPreview | null>(null);
  const [previewing, setPreviewing] = useState(false);
  const [previewErr, setPreviewErr] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const timer = useRef<number | undefined>(undefined);
  const seq = useRef(0);

  useEffect(() => {
    api.getScoring().then((s) => {
      const c: ScoringConfig = { windowDays: s.windowDays, threshold: s.threshold, maxPerType: s.maxPerType, points: s.points, combos: s.combos };
      setSaved(c);
      setCfg(c);
      setMeta({ ruleSetVersion: s.ruleSetVersion, updatedBy: s.updatedBy, updatedAt: s.updatedAt, custom: s.custom });
    }).catch((e) => setError(e instanceof Error ? e.message : String(e)));
  }, []);

  // live impact on real history, debounced while dragging
  useEffect(() => {
    if (!cfg) return;
    window.clearTimeout(timer.current);
    timer.current = window.setTimeout(async () => {
      const mine = ++seq.current;
      setPreviewing(true);
      try {
        const p = await api.previewScoring(cfg);
        if (mine === seq.current) { setPreview(p); setPreviewErr(null); }
      } catch (e) {
        if (mine === seq.current) setPreviewErr(e instanceof Error ? e.message : String(e));
      } finally {
        if (mine === seq.current) setPreviewing(false);
      }
    }, 450);
    return () => window.clearTimeout(timer.current);
  }, [cfg]);

  const dirty = useMemo(() => !!cfg && !!saved && JSON.stringify(cfg) !== JSON.stringify(saved), [cfg, saved]);

  if (error) return <div className="panel" style={{ padding: 18 }}>Case scoring unavailable: {error}</div>;
  if (!cfg) return <div className="panel scoring"><div className="flow-skeleton" style={{ height: 320 }} /></div>;

  const setPoint = (t: string, v: number) => setCfg({ ...cfg, points: { ...cfg.points, [t]: v } });
  const setCombo = (i: number, v: number) => setCfg({ ...cfg, combos: cfg.combos.map((c, j) => (j === i ? { ...c, bonus: v } : c)) });
  const types = [...ORDER.filter((t) => t in cfg.points), ...Object.keys(cfg.points).filter((t) => !ORDER.includes(t))];
  const maxHist = Math.max(1, ...(preview?.histogram || []).map((h) => h.v));

  const save = async () => {
    setSaving(true);
    try {
      const s = await api.saveScoring(cfg);
      const c: ScoringConfig = { windowDays: s.windowDays, threshold: s.threshold, maxPerType: s.maxPerType, points: s.points, combos: s.combos };
      setSaved(c);
      setCfg(c);
      setMeta((m) => ({ ...m, ruleSetVersion: s.ruleSetVersion, custom: true }));
      addToast({ type: 'success', title: 'Case scoring published', message: `Rule set v${s.ruleSetVersion}. New events are scored with it now; open cases keep their history.` });
    } catch (e) {
      addToast({ type: 'error', title: 'Not saved', message: e instanceof Error ? e.message : String(e) });
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="panel scoring">
      <div className="scoring-head">
        <div>
          <div className="eyebrow">Case engine</div>
          <h3>When does a subscriber reach an analyst?</h3>
          <p className="sub">
            One SIM swap is ordinary: phones get lost. Risk is a <b>pattern over a few days</b>. Each signal earns points,
            points add up per SIM over <b>{cfg.windowDays} {cfg.windowDays === 1 ? 'day' : 'days'}</b>, and a case opens at <b>{cfg.threshold} points</b>.
          </p>
        </div>
        <div className="scoring-save">
          {meta.ruleSetVersion ? <span className="flow-dim">Rule set v{meta.ruleSetVersion}{meta.custom ? '' : ' · defaults'}</span> : null}
          {dirty && <button className="btn" onClick={() => saved && setCfg(saved)} disabled={saving}>Discard</button>}
          <button className="btn pri" onClick={save} disabled={!dirty || saving || !canEdit} title={canEdit ? '' : 'Needs the fraud or admin role'}>
            {saving ? 'Publishing…' : dirty ? 'Publish changes' : 'Published'}
          </button>
        </div>
      </div>

      <div className="scoring-grid">
        {/* ----------------------------------------------------------- the knobs */}
        <div className="scoring-knobs">
          <div className="scoring-dials">
            <Dial label="Window" unit="days" value={cfg.windowDays} min={1} max={14} onChange={(v) => setCfg({ ...cfg, windowDays: v })} disabled={!canEdit}
              hint="How far back signals still count." />
            <Dial label="Case threshold" unit="points" value={cfg.threshold} min={20} max={300} step={5} onChange={(v) => setCfg({ ...cfg, threshold: v })} disabled={!canEdit}
              hint="Score at which a case opens." />
            <Dial label="Repeats counted" unit="per signal" value={cfg.maxPerType} min={1} max={6} onChange={(v) => setCfg({ ...cfg, maxPerType: v })} disabled={!canEdit}
              hint="First occurrence full points, each repeat half." />
          </div>

          <div className="eyebrow" style={{ marginTop: 18 }}>Signals</div>
          <div className="signal-list">
            {types.map((t) => {
              const v = cfg.points[t] || 0;
              const alone = v >= cfg.threshold;
              const summary = SUPERSEDES[t];
              return (
                <div key={t} className={`signal ${v === 0 ? 'off' : ''}`}>
                  <div className="signal-name">
                    <b>{eventName(t)}</b>
                    <span>{EVENT_HINTS[t]}{summary ? ` Includes ${summary.map(eventName).join(' and ').toLowerCase()}.` : ''}</span>
                  </div>
                  <input type="range" min={0} max={150} step={5} value={v} disabled={!canEdit} aria-label={`${eventName(t)} points`}
                    onChange={(e) => setPoint(t, Number(e.target.value))}
                    style={{ ['--fill' as string]: `${(v / 150) * 100}%`, ['--th' as string]: `${Math.min(100, (cfg.threshold / 150) * 100)}%` }} />
                  <span className="signal-pts mono">{v}</span>
                  <span className={`chip sm ${alone ? 'bad' : v === 0 ? '' : 'acc'}`}>{v === 0 ? 'ignored' : alone ? 'case on its own' : 'adds up'}</span>
                </div>
              );
            })}
          </div>

          <div className="eyebrow" style={{ marginTop: 18 }}>Patterns worth more than their parts</div>
          <div className="signal-list">
            {cfg.combos.map((c, i) => (
              <div key={c.name} className="signal combo">
                <div className="signal-name">
                  <b>{c.name}</b>
                  <span>{c.types.map(eventName).join(' + ')} in the same window</span>
                </div>
                <input type="range" min={0} max={100} step={5} value={c.bonus} disabled={!canEdit} aria-label={`${c.name} bonus`}
                  onChange={(e) => setCombo(i, Number(e.target.value))} style={{ ['--fill' as string]: `${c.bonus}%` }} />
                <span className="signal-pts mono">+{c.bonus}</span>
                <span />
              </div>
            ))}
          </div>
        </div>

        {/* ----------------------------------------------------------- the effect */}
        <div className="scoring-effect">
          <div className={`impact ${previewing ? 'busy' : ''}`}>
            <div className="eyebrow">On the last 14 days of real events</div>
            {previewErr && <p className="flow-dim">{previewErr}</p>}
            {preview && (
              <>
                <div className="impact-big">
                  <span className="mono">{preview.perDay.toLocaleString()}</span>
                  <span>cases a day</span>
                </div>
                <div className="impact-compare">
                  <span>{fmtN(preview.cases)} cases in 14 days</span>
                  <span className="flow-dim">vs {fmtN(preview.oneEventOneCase)} if every high-severity event opened one</span>
                </div>
                <div className="impact-bar" aria-hidden="true">
                  <i style={{ width: `${Math.max(1.5, Math.min(100, (preview.cases / Math.max(1, preview.oneEventOneCase)) * 100))}%` }} />
                </div>
                <div className="eyebrow" style={{ marginTop: 14 }}>How subscribers score</div>
                <div className="hist">
                  {preview.histogram.map((h) => {
                    const cls = h.k >= cfg.threshold ? 'over' : h.k + 20 > cfg.threshold ? 'edge' : '';
                    return (
                      <div key={h.k} className={`hist-col ${cls}`}
                        title={`${h.k}${h.k >= 200 ? '+' : `–${h.k + 19}`} points: ${h.v.toLocaleString()} subscriber-windows`}>
                        <i style={{ height: `${Math.max(2, Math.sqrt(h.v / maxHist) * 100)}%` }} />
                        <span>{h.k >= 200 ? '200+' : h.k}</span>
                      </div>
                    );
                  })}
                </div>
                <p className="flow-dim" style={{ fontSize: 11.5, margin: '4px 0 0' }}>
                  Red columns open cases. Heights use a square-root scale so small groups stay visible. Estimate: windows are fixed {cfg.windowDays}-day blocks here.
                </p>
                {preview.byLead.length > 0 && (
                  <>
                    <div className="eyebrow" style={{ marginTop: 14 }}>Cases would be led by</div>
                    <BarList data={preview.byLead.map((x) => ({ label: eventName(x.k), value: x.v }))} total={preview.cases} max={6} color="var(--bad)" />
                  </>
                )}
              </>
            )}
            {!preview && !previewErr && <div className="flow-skeleton" style={{ height: 220 }} />}
          </div>

          <div className="examples">
            <div className="eyebrow">Worked examples within {cfg.windowDays} {cfg.windowDays === 1 ? 'day' : 'days'}</div>
            {EXAMPLES.map((ex) => {
              const sc = scoreOf(cfg, ex.signals);
              const pct = Math.min(100, (sc / Math.max(cfg.threshold * 1.6, 1)) * 100);
              const thPct = Math.min(100, (cfg.threshold / Math.max(cfg.threshold * 1.6, 1)) * 100);
              const isCase = sc >= cfg.threshold;
              return (
                <div key={ex.label} className="example">
                  <div className="example-top">
                    <span>{ex.label}</span>
                    <b className={isCase ? 'bad-ink' : ''}>{sc} · {isCase ? 'case' : 'watched'}</b>
                  </div>
                  <div className="example-bar">
                    <i className={isCase ? 'over' : ''} style={{ width: `${pct}%` }} />
                    <em style={{ left: `${thPct}%` }} />
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      </div>
    </div>
  );
};

const Dial: React.FC<{ label: string; unit: string; value: number; min: number; max: number; step?: number; hint: string; disabled?: boolean; onChange: (v: number) => void }> = ({ label, unit, value, min, max, step = 1, hint, disabled, onChange }) => (
  <div className="dial">
    <span className="eyebrow">{label}</span>
    <div className="dial-row">
      <button className="btn sm" disabled={disabled || value <= min} onClick={() => onChange(Math.max(min, value - step))} aria-label={`Lower ${label}`}>−</button>
      <span className="dial-val mono">{value}</span>
      <button className="btn sm" disabled={disabled || value >= max} onClick={() => onChange(Math.min(max, value + step))} aria-label={`Raise ${label}`}>+</button>
      <span className="dial-unit">{unit}</span>
    </div>
    <span className="dial-hint">{hint}</span>
  </div>
);
