import { eventName } from '../../lib/eventNames';
import React, { useState, useEffect } from 'react';
import { api } from '../../api/client';
import { FraudCase, EirEntry, EirSiteStatus } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Modal } from '../../components/common/Modal';
import { useToast } from '../../context/ToastContext';
import { Link } from 'react-router-dom';
import { Pager } from '../../components/common/Pager';
import { BarList, Card, Columns, Donut, fmtN } from '../../components/charts/Charts';

const pretty = (s: string) => s.replace(/_/g, ' ').toLowerCase().replace(/^\w/, c => c.toUpperCase());
const ageOf = (iso: string) => { const h = (Date.now() - Date.parse(iso)) / 3600000; return h < 1 ? `${Math.max(1, Math.round(h * 60))}m` : h < 48 ? `${Math.round(h)}h` : `${Math.round(h / 24)}d`; };
const SEV_TONE: Record<string, string> = { CRITICAL: 'bad', HIGH: 'bad', MEDIUM: 'warn', LOW: 'acc', INFO: '' };

const ScorePill: React.FC<{ score: number; threshold?: number }> = ({ score, threshold = 80 }) => {
  const pct = Math.min(100, (score / (threshold * 2)) * 100);
  return (
    <span className="score-pill" title={`${score} points; cases open at ${threshold}`}>
      <span className="mono">{score}</span>
      <span className="score-track"><i style={{ width: `${pct}%`, background: score >= threshold * 2 ? 'var(--bad)' : score >= threshold * 1.25 ? 'var(--warn)' : 'var(--acc)' }} /></span>
    </span>
  );
};

/** Why the case engine opened this case: each signal's points, pattern bonuses, against the threshold. */
const WhyThisCase: React.FC<{ c: FraudCase }> = ({ c }) => {
  const s = c.scoring;
  if (!s || !s.reasons?.length) {
    return <p style={{ fontSize: 12.5, color: 'var(--mut)', margin: 0 }}>Opened before risk scoring existed (one event, one case). {c.note || ''}</p>;
  }
  const max = Math.max(s.score, s.threshold);
  return (
    <div className="why">
      <div className="why-head">
        <span className="eyebrow">Why this case</span>
        <span className="mono">{s.score} points within {s.windowDays} days · threshold {s.threshold}</span>
      </div>
      <div className="why-stack" aria-label="Score by signal">
        {s.reasons.filter((r) => r.points > 0).map((r, i) => (
          <i key={i} title={`${r.combo || eventName(r.type)}: ${r.points} points`} style={{ width: `${(r.points / max) * 100}%`, background: r.combo ? 'var(--c4)' : `var(--c${(i % 6) + 1})` }} />
        ))}
        <em style={{ left: `${(s.threshold / max) * 100}%` }} />
      </div>
      <ul>
        {s.reasons.map((r, i) => (
          <li key={i}>
            <span>{r.combo ? <><b>Pattern:</b> {r.combo}</> : <>{eventName(r.type)}{r.count && r.count > 1 ? ` ×${r.count}` : ''}{r.last ? <span className="flow-dim"> · last {new Date(r.last).toLocaleString()}</span> : null}</>}
              {r.note ? <span className="flow-dim"> · {r.note}</span> : null}</span>
            <b className="mono">{r.points > 0 ? `+${r.points}` : '0'}</b>
          </li>
        ))}
      </ul>
    </div>
  );
};

export const FraudEirPage: React.FC = () => {
  const { addToast } = useToast();
  const [activeTab, setActiveTab] = useState<'cases' | 'blocklists' | 'status'>('cases');

  // Cases state
  const [cases, setCases] = useState<FraudCase[]>([]);
  const [selectedCase, setSelectedCase] = useState<FraudCase | null>(null);
  const [caseNoteInput, setCaseNoteInput] = useState('');
  const [stats, setStats] = useState<any>(null);
  const [qStatus, setQStatus] = useState('OPEN');
  const [qType, setQType] = useState('ALL');
  const [qSev, setQSev] = useState('ALL');
  const [qPage, setQPage] = useState(0);
  const [qTotal, setQTotal] = useState(0);
  const [qLoading, setQLoading] = useState(false);

  // Blocklists state
  const [eirEntries, setEirEntries] = useState<EirEntry[]>([]);
  const [listFilter, setListFilter] = useState('ALL');
  const [eirPage, setEirPage] = useState(0);
  const [eirTotal, setEirTotal] = useState(0);
  const [eirCounts, setEirCounts] = useState<Record<string, number>>({});
  const loadEir = React.useCallback(() => {
    api.getEirPage(listFilter, eirPage, 25).then(r => { setEirEntries(r.items); setEirTotal(r.total); setEirCounts(r.counts); }).catch(() => undefined);
  }, [listFilter, eirPage]);
  useEffect(() => { loadEir(); }, [loadEir]);
  const [addEntryOpen, setAddEntryOpen] = useState(false);

  // Add entry form
  const [entryKind, setEntryKind] = useState<'IMEI' | 'IMSI' | 'TAC' | 'RANGE'>('IMEI');
  const [entryValue, setEntryValue] = useState('');
  const [entryList, setEntryList] = useState<'BLACK' | 'GREY' | 'WHITE'>('BLACK');
  const [entryReason, setEntryReason] = useState('');
  const [entryExpiryHours, setEntryExpiryHours] = useState('48');

  // Site status state
  const [sites, setSites] = useState<EirSiteStatus[]>([]);

  useEffect(() => {
    loadAll();
  }, []);

  const loadAll = async () => {
    api.getCaseStats().then(setStats).catch(() => undefined);
    api.getEirStatus().then(r => setSites(r.sites)).catch(() => undefined);
  };

  // case queue: server-side filters and paging (the queue can hold thousands of cases)
  useEffect(() => {
    let live = true;
    setQLoading(true);
    api.getCasesPage({ status: qStatus, type: qType, severity: qSev, page: qPage, size: 25 })
      .then(r => { if (live) { setCases(r.items); setQTotal(r.total); } })
      .catch(() => undefined)
      .finally(() => live && setQLoading(false));
    return () => { live = false; };
  }, [qStatus, qType, qSev, qPage]);

  const handleUpdateCaseStatus = async (status: FraudCase['status']) => {
    if (!selectedCase) return;
    try {
      const updated = await api.updateCase(selectedCase.id, {
        status,
        note: caseNoteInput || selectedCase.note
      });
      setSelectedCase(updated);
      setCases(prev => prev.map(c => c.id === updated.id ? updated : c));
      addToast({
        type: 'success',
        title: 'Case Status Updated',
        message: `Case ${selectedCase.id} changed to ${status}.`
      });
    } catch {
      addToast({ type: 'error', title: 'Failed to update case' });
    }
  };

  const handleAddEirSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!entryValue.trim()) return;
    try {
      const expiresAt = entryExpiryHours !== '0'
        ? new Date(Date.now() + parseInt(entryExpiryHours, 10) * 3600000).toISOString()
        : undefined;

      const created = await api.addEirEntry({
        kind: entryKind,
        value: entryValue.trim(),
        list: entryList,
        origin: 'MANUAL',
        reason: entryReason.trim() || 'Manual EIR policy enforcement',
        expiresAt
      });
      setEirEntries(prev => [created, ...prev]);
      setAddEntryOpen(false);
      setEntryValue('');
      setEntryReason('');
      addToast({
        type: 'success',
        title: 'Entry Added to EIR Policy',
        message: `${entryKind} ${entryValue} added to ${entryList} list.`
      });
    } catch {
      addToast({ type: 'error', title: 'Failed to add EIR entry' });
    }
  };

  const handleDeleteEir = async (id: string, value: string) => {
    try {
      await api.deleteEirEntry(id);
      setEirEntries(prev => prev.filter(e => e.id !== id));
      addToast({
        type: 'info',
        title: 'Entry Removed',
        message: `Removed ${value} from EIR policy.`
      });
    } catch {
      addToast({ type: 'error', title: 'Failed to remove entry' });
    }
  };

  const filteredEntries = eirEntries;   // filtered and paged by the server
  const eirAll = Object.values(eirCounts).reduce((a, b) => a + Number(b), 0);

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: "Operate" }, { label: "Fraud & EIR" }]}
        title="Fraud & EIR"
        subtitle="Active fraud investigation cases, multi-site EIR check policy enforcement and CEIR synchronization"
        badges={
          <>
            <span className="chip bad">
              <i />
              {stats ? fmtN(Number(stats.byStatus.find((x: any) => x.k === 'OPEN')?.v || 0)) : '…'} open cases
            </span>
            <span className="chip">
              <i />
              {eirAll.toLocaleString()} listed devices / ranges
            </span>
            <span className="chip ok">
              <i />
              {sites.length} EIR {sites.length === 1 ? 'Site' : 'Sites'} Reporting
            </span>
          </>
        }
      />

      {/* Tabs navigation */}
      <div className="switch" style={{ width: 'fit-content', marginTop: 18 }}>
        <button
          className={activeTab === 'cases' ? 'active' : ''}
          onClick={() => setActiveTab('cases')}
        >
          Case desk
        </button>
        <button
          className={activeTab === 'blocklists' ? 'active' : ''}
          onClick={() => setActiveTab('blocklists')}
        >
          EIR lists ({eirAll.toLocaleString()})
        </button>
        <button
          className={activeTab === 'status' ? 'active' : ''}
          onClick={() => setActiveTab('status')}
        >
          EIR Site Latency &amp; Roles
        </button>
      </div>

      {/* TAB 1: CASES */}
      {activeTab === 'cases' && (
        <>
          {stats && (() => {
            const open = (stats.openBySeverity as any[]).reduce((a, x) => a + Number(x.v), 0);
            const age = stats.age;
            const days = stats.byDay as any[];
            return (
              <>
                <div className="g g-4" style={{ marginTop: 16 }}>
                  <div className="panel" style={{ padding: '14px 16px' }}><div className="eyebrow">Open queue</div><div className="metric" style={{ marginTop: 6 }}>{fmtN(open)}</div>
                    <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 4 }}>{fmtN(Number(age.under1d))} opened in the last 24 h</div></div>
                  <div className="panel" style={{ padding: '14px 16px' }}><div className="eyebrow">Critical</div><div className="metric" style={{ marginTop: 6, color: Number(age.critical) ? 'var(--bad)' : undefined }}>{fmtN(Number(age.critical))}</div>
                    <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 4 }}>work these first</div></div>
                  <div className="panel" style={{ padding: '14px 16px' }}><div className="eyebrow">Unassigned</div><div className="metric" style={{ marginTop: 6 }}>{fmtN(Number(age.unassigned))}</div>
                    <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 4 }}>{open ? Math.round((100 * Number(age.unassigned)) / open) : 0}% of the open queue</div></div>
                  <div className="panel" style={{ padding: '14px 16px' }}><div className="eyebrow">Older than 7 days</div><div className="metric" style={{ marginTop: 6, color: Number(age.over7d) ? 'var(--warn)' : undefined }}>{fmtN(Number(age.over7d))}</div>
                    <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 4 }}>{fmtN(Number(age.d1to7))} between 1 and 7 days</div></div>
                </div>
                <div className="g" style={{ gridTemplateColumns: 'minmax(0, 1fr) minmax(0, 1.2fr) minmax(0, 1fr)', gap: 14, marginTop: 14 }}>
                  <Card title="Open cases by detection" sub="What the queue is made of">
                    <Donut data={(stats.openByType as any[]).map(x => ({ label: pretty(x.k), value: Number(x.v) }))} centerLabel="open cases" size={150} />
                  </Card>
                  <Card title="Opened vs. resolved" sub="Last 14 days · resolved = confirmed, dismissed or closed">
                    <Columns labels={days.map(d => d.d.slice(5))} stacked={false} series={[
                      { name: 'Opened', values: days.map(d => Number(d.opened)), color: 'var(--c2)' },
                      { name: 'Resolved', values: days.map(d => Number(d.resolved)), color: 'var(--c3)' }]} height={180} />
                  </Card>
                  <Card title="Open cases by severity" sub="Click a severity to filter the queue">
                    <BarList data={(stats.openBySeverity as any[]).map(x => ({ label: pretty(x.k), value: Number(x.v) }))} total={open} color="var(--c8)" />
                    <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', marginTop: 12 }}>
                      {(stats.openBySeverity as any[]).map(x => <button key={x.k} className={`chip sm ${qSev === x.k ? 'acc' : ''}`} style={{ cursor: 'pointer' }}
                        onClick={() => { setQSev(qSev === x.k ? 'ALL' : x.k); setQPage(0); }}>{pretty(x.k)}</button>)}
                    </div>
                  </Card>
                </div>
              </>
            );
          })()}

          <div className="sec">
            <div className="sec-h">
              <div><h2>Case queue</h2><span className="sub">Most urgent first. Open a case to work it; the subscriber link opens the full history.</span></div>
            </div>
            <div className="panel" style={{ padding: '10px 14px', marginBottom: 10, display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
              {[['OPEN', 'Open'], ['INVESTIGATING', 'Investigating'], ['CONFIRMED', 'Confirmed'], ['DISMISSED', 'Dismissed'], ['ALL', 'All']].map(([v, l]) => (
                <button key={v} className={`chip sm ${qStatus === v ? 'acc' : ''}`} style={{ cursor: 'pointer' }} onClick={() => { setQStatus(v); setQPage(0); }}>
                  {l}{stats && v !== 'ALL' ? ` · ${fmtN(Number((stats.byStatus as any[]).find(x => x.k === v)?.v || 0))}` : ''}
                </button>
              ))}
              <span style={{ flex: 1 }} />
              <select className="input-select" style={{ height: 30, fontSize: 12, width: 190 }} value={qType} onChange={e => { setQType(e.target.value); setQPage(0); }}>
                <option value="ALL">Every detection</option>
                {stats && (stats.openByType as any[]).map(x => <option key={x.k} value={x.k}>{pretty(x.k)}</option>)}
              </select>
              <select className="input-select" style={{ height: 30, fontSize: 12, width: 140 }} value={qSev} onChange={e => { setQSev(e.target.value); setQPage(0); }}>
                <option value="ALL">Any severity</option>
                {['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'].map(v => <option key={v} value={v}>{pretty(v)}</option>)}
              </select>
            </div>
            <div className="panel tbl" style={{ opacity: qLoading ? 0.65 : 1, transition: 'opacity .15s' }}>
              <table className="src-table">
                <thead><tr><th>Detection</th><th>Severity</th><th>Subject</th><th>Risk score</th><th>Age</th><th>Assignee</th><th>Status</th></tr></thead>
                <tbody>
                  {cases.length === 0 && !qLoading && <tr><td colSpan={7} style={{ padding: 26, textAlign: 'center', color: 'var(--mut)' }}>No cases match these filters.</td></tr>}
                  {cases.map(c => (
                    <tr key={c.id} style={{ cursor: 'pointer' }} onClick={() => { setSelectedCase(c); setCaseNoteInput(c.note || ''); }}>
                      <td><div style={{ color: 'var(--fg)', fontWeight: 600 }}>{pretty(c.type)}</div><div className="mono" style={{ fontSize: 11, color: 'var(--faint)' }}>{c.id}</div></td>
                      <td><span className={`chip sm ${SEV_TONE[c.severity] || ''}`}><i />{pretty(c.severity)}</span></td>
                      <td className="mono" onClick={e => e.stopPropagation()}>
                        {c.subjectType === 'IMSI'
                          ? <Link to={`/operate/subscribers/${encodeURIComponent(c.subject)}`} style={{ color: 'var(--acc2)', textDecoration: 'none' }}>{c.subject}</Link>
                          : <Link to={`/operate/devices/imei/${encodeURIComponent(c.subject)}`} style={{ color: 'var(--acc2)', textDecoration: 'none' }}>{c.subject}</Link>}
                      </td>
                      <td>{c.score ? <ScorePill score={c.score} threshold={c.scoring?.threshold} /> : <span style={{ color: 'var(--faint)', fontSize: 12 }}>legacy</span>}</td>
                      <td style={{ whiteSpace: 'nowrap' }} title={c.openedAt}>{ageOf(c.openedAt)}</td>
                      <td style={{ color: c.assignee ? 'var(--fg2)' : 'var(--faint)' }}>{c.assignee || 'Unassigned'}</td>
                      <td><span className={`chip sm ${c.status === 'OPEN' ? 'bad' : c.status === 'INVESTIGATING' ? 'warn' : 'ok'}`}>{pretty(c.status)}</span></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 10, fontSize: 12, color: 'var(--mut)' }}>
              <span>{qTotal ? `${qPage * 25 + 1}–${Math.min(qTotal, (qPage + 1) * 25)} of ${qTotal.toLocaleString()}` : ''}</span>
              <span style={{ display: 'flex', gap: 6 }}>
                <button className="btn sm" disabled={qPage === 0 || qLoading} onClick={() => setQPage(p => p - 1)}>Previous</button>
                <button className="btn sm" disabled={(qPage + 1) * 25 >= qTotal || qLoading} onClick={() => setQPage(p => p + 1)}>Next</button>
              </span>
            </div>
          </div>
        </>
      )}

      {/* TAB 2: BLOCKLISTS */}
      {activeTab === 'blocklists' && (
        <div className="sec">
          <div
            className="panel"
            style={{
              padding: '12px 18px',
              marginBottom: 16,
              display: 'flex',
              justifyContent: 'space-between',
              alignItems: 'center'
            }}
          >
            <div style={{ display: 'flex', gap: 10, alignItems: 'center' }}>
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>Filter List:</span>
              <select
                className="input-select"
                style={{ width: 140, height: 30, fontSize: 12 }}
                value={listFilter}
                onChange={e => { setListFilter(e.target.value); setEirPage(0); }}
              >
                <option value="ALL">All Lists</option>
                <option value="BLACK">Blacklist (Reject)</option>
                <option value="GREY">Greylist (Monitor)</option>
                <option value="WHITE">Whitelist (Allow)</option>
              </select>
            </div>

            <button className="btn pri" onClick={() => setAddEntryOpen(true)}>
              Add Entry
            </button>
          </div>

          <div className="panel tbl">
            <table className="src-table">
              <thead>
                <tr>
                  <th style={{ width: '10%' }}>Kind</th>
                  <th style={{ width: '22%' }}>Identifier / Range</th>
                  <th style={{ width: '12%' }}>List</th>
                  <th style={{ width: '12%' }}>Origin</th>
                  <th style={{ width: '24%' }}>Enforcement Reason</th>
                  <th style={{ width: '12%' }}>Expires</th>
                  <th style={{ width: '8%' }}>Action</th>
                </tr>
              </thead>
              <tbody>
                {filteredEntries.map(e => (
                  <tr key={e.id}>
                    <td><span className="chip sm">{e.kind}</span></td>
                    <td className="mono" style={{ fontWeight: 600, color: 'var(--fg)' }}>{e.value}</td>
                    <td>
                      <span className={`chip sm ${e.list === 'BLACK' ? 'bad' : e.list === 'GREY' ? 'warn' : 'ok'}`}>
                        {e.list}
                      </span>
                    </td>
                    <td>{e.origin}</td>
                    <td style={{ fontSize: 12.5, color: 'var(--fg2)' }}>{e.reason}</td>
                    <td style={{ fontSize: 12, color: 'var(--mut)' }}>
                      {e.expiresAt ? new Date(e.expiresAt).toLocaleDateString() : 'Permanent'}
                    </td>
                    <td>
                      <button
                        className="btn sm danger"
                        onClick={() => handleDeleteEir(e.id, e.value)}
                      >
                        Remove
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager page={eirPage} size={25} total={eirTotal} onPage={setEirPage} />
        </div>
      )}

      {/* TAB 3: SITE LATENCY & ROLE STATUS */}
      {activeTab === 'status' && (
        <div className="sec">
          <div className="panel tbl">
            <table className="src-table">
              <thead>
                <tr>
                  <th style={{ width: '22%' }}>Core / Edge Site</th>
                  <th style={{ width: '14%' }}>Role</th>
                  <th style={{ width: '12%' }}>Mode</th>
                  <th style={{ width: '14%' }}>Throughput</th>
                  <th style={{ width: '12%' }}>p99 Latency</th>
                  <th style={{ width: '14%' }}>Decisions Today</th>
                  <th style={{ width: '12%' }}>Safety Guard</th>
                </tr>
              </thead>
              <tbody>
                {sites.map(s => (
                  <tr key={s.site}>
                    <td><b style={{ color: 'var(--fg)' }}>{s.site}</b></td>
                    <td>
                      <span className="chip sm acc">
                        {s.role === 'FULL' ? 'Full EIR Gateway' : s.role === 'PRE_FILTER' ? 'Pre-Filter Proxy' : 'Passive Observer'}
                      </span>
                    </td>
                    <td>
                      <span className={`chip sm ${s.mode === 'LIVE' ? 'ok' : 'warn'}`}>
                        <i /> {s.mode}
                      </span>
                    </td>
                    <td className="mono" style={{ fontWeight: 600 }}>{s.answersPerSec.toLocaleString()} req/s</td>
                    <td className="mono" style={{ color: s.p99Ms < 10 ? 'var(--ok)' : 'var(--warn)' }}>{s.p99Ms} ms</td>
                    <td style={{ fontSize: 12 }}>
                      <span style={{ color: 'var(--ok)' }}>{s.white} W</span> · <span style={{ color: 'var(--warn)' }}>{s.grey} G</span> · <span style={{ color: 'var(--bad)' }}>{s.black} B</span>
                    </td>
                    <td>
                      <span className={`chip sm ${s.failOpen ? 'ok' : 'warn'}`}>{s.failOpen ? 'Fail-Open Active' : 'Fail-Open Off'}</span>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {/* Case Investigation Drawer / Modal */}
      {selectedCase && (
        <Modal
          open={!!selectedCase}
          onOpenChange={(open) => !open && setSelectedCase(null)}
          title={`Investigation Case · ${selectedCase.id}`}
          description={`${eventName(selectedCase.type)} on ${selectedCase.subjectType} ${selectedCase.subject}`}
          maxWidth={620}
        >
          <div style={{ display: 'grid', gap: 16 }}>
            <WhyThisCase c={selectedCase} />
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 12, padding: '10px 0', borderBottom: '1px solid var(--line)' }}>
              <div>
                <span className="eyebrow">Status</span>
                <div style={{ marginTop: 4 }}>
                  <span className={`chip ${selectedCase.status === 'OPEN' ? 'bad' : 'warn'}`}>
                    {selectedCase.status}
                  </span>
                </div>
              </div>
              <div>
                <span className="eyebrow">Severity</span>
                <div style={{ marginTop: 4 }}>
                  <span className={`chip ${selectedCase.severity === 'CRITICAL' ? 'bad' : 'warn'}`}>
                    {selectedCase.severity}
                  </span>
                </div>
              </div>
              <div>
                <span className="eyebrow">Assignee</span>
                <div style={{ marginTop: 4, fontWeight: 500, fontSize: 13 }}>
                  {selectedCase.assignee || 'Unassigned'}
                </div>
              </div>
            </div>

            <div>
              <label style={{ fontSize: 12, color: 'var(--mut)', display: 'block', marginBottom: 4 }}>
                Analyst Investigation Notes
              </label>
              <textarea
                className="input-textarea"
                value={caseNoteInput}
                onChange={e => setCaseNoteInput(e.target.value)}
                placeholder="Document verification findings, customer contact logs, or forensic evidence..."
              />
            </div>

            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 10 }}>
              <div style={{ display: 'flex', gap: 8 }}>
                <button
                  className="btn sm"
                  onClick={() => handleUpdateCaseStatus('INVESTIGATING')}
                  disabled={selectedCase.status === 'INVESTIGATING'}
                >
                  Mark In Progress
                </button>
                <button
                  className="btn sm"
                  onClick={() => handleUpdateCaseStatus('CLOSED')}
                  disabled={selectedCase.status === 'CLOSED'}
                >
                  Close Case
                </button>
              </div>

              <button className="btn pri sm" onClick={() => handleUpdateCaseStatus(selectedCase.status)}>
                Save Notes
              </button>
            </div>
          </div>
        </Modal>
      )}

      {/* Add EIR Entry Modal */}
      <Modal
        open={addEntryOpen}
        onOpenChange={setAddEntryOpen}
        title="Add Entry to EIR Policy"
        description="Quarantine or blacklist specific TAC, IMEI, or IMSI range across all core Diameter S13 and MAP CheckIMEI gateways."
        maxWidth={500}
      >
        <form onSubmit={handleAddEirSubmit} style={{ display: 'grid', gap: 14 }}>
          <div className="form-group">
            <label>Identifier Kind</label>
            <select
              className="input-select"
              value={entryKind}
              onChange={e => setEntryKind(e.target.value as 'IMEI' | 'IMSI' | 'TAC' | 'RANGE')}
            >
              <option value="IMEI">IMEI (Single Device)</option>
              <option value="TAC">TAC (Device Model Range)</option>
              <option value="IMSI">IMSI (SIM Card)</option>
              <option value="RANGE">IMSI Range (Prefix)</option>
            </select>
          </div>

          <div className="form-group">
            <label>Identifier Value</label>
            <input
              className="input-text mono"
              required
              placeholder={entryKind === 'IMEI' ? '15-digit IMEI' : entryKind === 'TAC' ? '8-digit TAC' : 'IMSI'}
              value={entryValue}
              onChange={e => setEntryValue(e.target.value)}
            />
          </div>

          <div className="form-group">
            <label>Target Policy List</label>
            <select
              className="input-select"
              value={entryList}
              onChange={e => setEntryList(e.target.value as 'BLACK' | 'GREY' | 'WHITE')}
            >
              <option value="BLACK">Blacklist (Reject Attach / CheckIMEI)</option>
              <option value="GREY">Greylist (Allow with Audit Alarm)</option>
              <option value="WHITE">Whitelist (Bypass All Checks)</option>
            </select>
          </div>

          <div className="form-group">
            <label>Expiry Period</label>
            <select
              className="input-select"
              value={entryExpiryHours}
              onChange={e => setEntryExpiryHours(e.target.value)}
            >
              <option value="24">24 Hours</option>
              <option value="48">48 Hours (Standard Quarantine)</option>
              <option value="168">7 Days</option>
              <option value="720">30 Days</option>
              <option value="0">Permanent (No Expiry)</option>
            </select>
          </div>

          <div className="form-group">
            <label>Reason &amp; Reference Ticket</label>
            <input
              className="input-text"
              required
              placeholder="Reason"
              value={entryReason}
              onChange={e => setEntryReason(e.target.value)}
            />
          </div>

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 8 }}>
            <button type="button" className="btn" onClick={() => setAddEntryOpen(false)}>Cancel</button>
            <button type="submit" className="btn pri">Save Policy Entry</button>
          </div>
        </form>
      </Modal>
    </div>
  );
};
