import React, { useEffect, useState } from 'react';
import { useToast } from '../../context/ToastContext';
import { api } from '../../api/client';

const API = import.meta.env.VITE_API_BASE || '/api/v1';
const h = (json = false): HeadersInit => ({ Authorization: `Bearer ${localStorage.getItem('devicelens_token') || ''}`, ...(json ? { 'Content-Type': 'application/json' } : {}) });

type Leaf = { field: string; op: string; value: string };
interface CustomRule { id: string; name: string; version: number; mode: string; severity: string; trigger: string; when: Record<string, unknown>; updatedBy?: string; updatedAt?: string }

const OPS_LABEL: Record<string, string> = { eq: 'is', ne: 'is not', in: 'is one of', notIn: 'is none of', prefix: 'starts with', contains: 'contains',
  gt: '>', gte: '≥', lt: '<', lte: '≤', exists: 'is known' };
const EXAMPLE_FACTS = { imsi: '001010000000090', brand: 'Samsung', deviceType: 'SMARTPHONE', nr: true, lte: true, rat: 'EUTRAN', roaming: false, iot: false,
  area: '00f1100001', events: ['DEVICE_CHANGE'], deviceChanges12m: 3, releaseYear: 2023, source: 'S6A_ULR', hour: 14 };

function toValue(op: string, raw: string): unknown {
  const one = (v: string) => (v === 'true' ? true : v === 'false' ? false : v.trim() !== '' && !Number.isNaN(Number(v)) && !/^\d{6,}$/.test(v) ? Number(v) : v.trim());
  if (op === 'in' || op === 'notIn') return raw.split(',').map(x => one(x.trim())).filter(x => x !== '');
  if (op === 'exists') return raw === 'false' ? false : true;
  return one(raw);
}

/** Operator-defined rules: conditions over subscriber facts, applied live by the Detection Engine. */
export const CustomRulesPanel: React.FC = () => {
  const { addToast } = useToast();
  const [rules, setRules] = useState<CustomRule[]>([]);
  const [fields, setFields] = useState<string[]>([]);
  const [ops, setOps] = useState<string[]>([]);
  const [edit, setEdit] = useState<{ id?: string; name: string; mode: string; severity: string; trigger: string; join: 'all' | 'any'; leaves: Leaf[] } | null>(null);
  const [facts, setFacts] = useState(JSON.stringify(EXAMPLE_FACTS, null, 1));
  const [testResult, setTestResult] = useState<string | null>(null);

  const load = () => fetch(`${API}/rules/custom`, { headers: h() }).then(r => r.json()).then(d => {
    setRules(d.rules || []); setFields([...(d.fields || [])].sort()); setOps(d.ops || []);
  }).catch(() => undefined);
  useEffect(() => { if (!api.isMock) load(); }, []);

  if (api.isMock) return null;

  const when = () => edit ? { [edit.join]: edit.leaves.map(l => ({ field: l.field, op: l.op, value: toValue(l.op, l.value) })) } : {};
  const open = (r?: CustomRule) => {
    setTestResult(null);
    if (!r) { setEdit({ name: '', mode: 'SHADOW', severity: 'MEDIUM', trigger: 'CHANGE', join: 'all', leaves: [{ field: 'brand', op: 'in', value: '' }] }); return; }
    const join = (Object.keys(r.when)[0] === 'any' ? 'any' : 'all') as 'all' | 'any';
    const list = (r.when[join] as { field: string; op: string; value: unknown }[]) || [];
    setEdit({ id: r.id, name: r.name, mode: r.mode, severity: r.severity, trigger: r.trigger, join,
      leaves: list.map(l => ({ field: l.field, op: l.op, value: Array.isArray(l.value) ? l.value.join(', ') : String(l.value ?? '') })) });
  };
  const test = async () => {
    try {
      const r = await fetch(`${API}/rules/custom/test`, { method: 'POST', headers: h(true), body: JSON.stringify({ when: when(), facts: JSON.parse(facts) }) });
      const d = await r.json();
      setTestResult(r.ok ? (d.matches ? 'Matches these facts' : 'Does not match these facts') : d.detail || 'Invalid rule');
    } catch { setTestResult('Facts must be valid JSON'); }
  };
  const save = async () => {
    if (!edit) return;
    const body = { name: edit.name || 'Custom rule', mode: edit.mode, severity: edit.severity, trigger: edit.trigger, when: when() };
    const r = await fetch(`${API}/rules/custom${edit.id ? `/${edit.id}` : ''}`, { method: edit.id ? 'PUT' : 'POST', headers: h(true), body: JSON.stringify(body) });
    const d = await r.json().catch(() => ({}));
    if (!r.ok) { addToast({ type: 'error', title: 'Rule not saved', message: d.detail || String(r.status) }); return; }
    addToast({ type: 'success', title: 'Custom rule saved', message: `${body.name}: live in the Detection Engine within seconds (${edit.mode.toLowerCase()})` });
    setEdit(null); load();
  };

  return (
    <div className="panel" style={{ padding: 16, marginTop: 18 }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
        <div>
          <div className="eyebrow">Custom rules</div>
          <div style={{ fontSize: 13, color: 'var(--mut)', maxWidth: '70ch' }}>Your own conditions over device, SIM and network facts. Start in shadow mode, check the events, then switch to alert or case.</div>
        </div>
        <button className="btn pri" onClick={() => open()}>New custom rule</button>
      </div>
      <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 13, marginTop: 10 }}>
        <thead><tr>{['Rule', 'Mode', 'Severity', 'Evaluated on', 'Version', ''].map(x => <th key={x} style={{ textAlign: 'left', padding: 6 }}>{x}</th>)}</tr></thead>
        <tbody>{rules.map(r => (
          <tr key={r.id} style={{ borderTop: '1px solid var(--line)' }}>
            <td style={{ padding: 6 }}>{r.name} <span className="mono" style={{ color: 'var(--faint)' }}>{r.id}</span></td>
            <td style={{ padding: 6 }}>{r.mode}</td><td style={{ padding: 6 }}>{r.severity}</td>
            <td style={{ padding: 6 }}>{r.trigger === 'EVENT' ? 'built-in events' : r.trigger === 'ANY' ? 'every observation' : 'changes'}</td>
            <td className="mono" style={{ padding: 6 }}>v{r.version}</td>
            <td style={{ padding: 6, whiteSpace: 'nowrap' }}>
              <button className="btn sm" onClick={() => open(r)}>Edit</button>{' '}
              <button className="btn sm" onClick={async () => { await fetch(`${API}/rules/custom/${r.id}`, { method: 'DELETE', headers: h() }); load(); }}>Delete</button>
            </td>
          </tr>))}</tbody>
      </table>
      {rules.length === 0 && <div style={{ padding: 12, color: 'var(--mut)' }}>No custom rules yet.</div>}

      {edit && (
        <div style={{ borderTop: '1px solid var(--line)', marginTop: 14, paddingTop: 14 }}>
          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'end' }}>
            <div className="form-group" style={{ minWidth: 240 }}><label>Name</label>
              <input className="input-text" value={edit.name} onChange={e => setEdit({ ...edit, name: e.target.value })} placeholder="e.g. IoT range on a smartphone" /></div>
            <div className="form-group"><label>Mode</label><select className="input-text" value={edit.mode} onChange={e => setEdit({ ...edit, mode: e.target.value })}>
              {['SHADOW', 'ALERT', 'CASE', 'OFF'].map(m => <option key={m}>{m}</option>)}</select></div>
            <div className="form-group"><label>Severity</label><select className="input-text" value={edit.severity} onChange={e => setEdit({ ...edit, severity: e.target.value })}>
              {['INFO', 'LOW', 'MEDIUM', 'HIGH', 'CRITICAL'].map(m => <option key={m}>{m}</option>)}</select></div>
            <div className="form-group"><label>Evaluate on</label><select className="input-text" value={edit.trigger} onChange={e => setEdit({ ...edit, trigger: e.target.value })}>
              <option value="CHANGE">changes (device, number, network)</option><option value="EVENT">built-in events only</option><option value="ANY">every observation</option></select></div>
            <div className="form-group"><label>Match</label><select className="input-text" value={edit.join} onChange={e => setEdit({ ...edit, join: e.target.value as 'all' | 'any' })}>
              <option value="all">all conditions</option><option value="any">any condition</option></select></div>
          </div>
          <div style={{ display: 'grid', gap: 6, marginTop: 10 }}>
            {edit.leaves.map((l, i) => (
              <div key={i} style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                <select className="input-text" value={l.field} onChange={e => { const x = [...edit.leaves]; x[i] = { ...l, field: e.target.value }; setEdit({ ...edit, leaves: x }); }}>
                  {fields.map(f => <option key={f}>{f}</option>)}</select>
                <select className="input-text" value={l.op} onChange={e => { const x = [...edit.leaves]; x[i] = { ...l, op: e.target.value }; setEdit({ ...edit, leaves: x }); }}>
                  {ops.map(o => <option key={o} value={o}>{OPS_LABEL[o] || o}</option>)}</select>
                <input className="input-text mono" style={{ minWidth: 260 }} value={l.value} placeholder={l.op === 'in' || l.op === 'notIn' ? 'comma-separated values' : 'value'}
                  onChange={e => { const x = [...edit.leaves]; x[i] = { ...l, value: e.target.value }; setEdit({ ...edit, leaves: x }); }} />
                <button className="btn sm" onClick={() => setEdit({ ...edit, leaves: edit.leaves.filter((_, j) => j !== i) })} disabled={edit.leaves.length === 1}>Remove</button>
              </div>
            ))}
            <div><button className="btn sm" onClick={() => setEdit({ ...edit, leaves: [...edit.leaves, { field: 'deviceType', op: 'eq', value: '' }] })}>Add condition</button></div>
          </div>
          <details style={{ marginTop: 10 }}>
            <summary style={{ cursor: 'pointer', color: 'var(--mut)', fontSize: 13 }}>Test against example facts</summary>
            <textarea className="input-text mono" style={{ width: '100%', minHeight: 140, marginTop: 6 }} value={facts} onChange={e => setFacts(e.target.value)} />
            <div style={{ display: 'flex', gap: 8, alignItems: 'center', marginTop: 6 }}>
              <button className="btn sm" onClick={test}>Test</button>{testResult && <span>{testResult}</span>}
            </div>
          </details>
          <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 12 }}>
            <button className="btn" onClick={() => setEdit(null)}>Cancel</button>
            <button className="btn pri" onClick={save}>Save and publish</button>
          </div>
        </div>
      )}
    </div>
  );
};
