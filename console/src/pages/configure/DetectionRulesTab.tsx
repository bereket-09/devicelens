import { CustomRulesPanel } from '../../components/rules/CustomRulesPanel';
import { CaseScoringPanel } from '../../components/rules/CaseScoringPanel';
import React, { useState, useEffect } from 'react';
import { api } from '../../api/client';
import { DetectionRule, BacktestResult, Severity } from '../../types/contracts';
import { Modal } from '../../components/common/Modal';
import { useToast } from '../../context/ToastContext';

const MODE_LABEL: Record<string, string> = { OFF: 'Off', SHADOW: 'Shadow · measure only', ALERT: 'Signal', CASE: 'Signal + case engine', ENFORCE: 'Enforce · also blocks' };
const PARAM_LABEL: Record<string, string> = {
  distinctImsis: 'SIMs', distinctImeis: 'phones', windowHours: 'window h', recycleGapDays: 'idle days', minDwellMinutes: 'min dwell', baselineDays: 'baseline days'
};

export const DetectionRulesTab: React.FC = () => {
  const { addToast } = useToast();
  const [rules, setRules] = useState<DetectionRule[]>([]);
  const [loading, setLoading] = useState(true);

  // Edit Rule Modal State
  const [editRule, setEditRule] = useState<DetectionRule | null>(null);
  const [paramDistinctImsis, setParamDistinctImsis] = useState('5');
  const [paramWindowHours, setParamWindowHours] = useState('24');
  const [ruleMode, setRuleMode] = useState<DetectionRule['mode']>('CASE');
  const [ruleSeverity, setRuleSeverity] = useState<Severity>('CRITICAL');

  // Backtest Modal State
  const [backtestOpen, setBacktestOpen] = useState(false);
  const [backtestRuleId, setBacktestRuleId] = useState('');
  const [backtestDays, setBacktestDays] = useState(7);
  const [backtestResult, setBacktestResult] = useState<BacktestResult | null>(null);
  const [backtesting, setBacktesting] = useState(false);

  useEffect(() => {
    loadRules();
  }, []);

  const loadRules = async () => {
    try {
      setLoading(true);
      const res = await api.getRules();
      setRules(res);
    } finally {
      setLoading(false);
    }
  };

  const handleOpenEdit = (rule: DetectionRule) => {
    setEditRule(rule);
    setParamDistinctImsis(String(rule.parameters.distinctImsis || '5'));
    setParamWindowHours(String(rule.parameters.windowHours || '24'));
    setRuleMode(rule.mode);
    setRuleSeverity(rule.severity);
  };

  const handleSaveRule = async () => {
    if (!editRule) return;
    try {
      const updated = await api.updateRule(editRule.id, {
        mode: ruleMode,
        severity: ruleSeverity,
        parameters: {
          ...editRule.parameters,
          distinctImsis: parseInt(paramDistinctImsis, 10) || 5,
          windowHours: parseInt(paramWindowHours, 10) || 24
        }
      });
      setRules(prev => prev.map(r => r.id === updated.id ? updated : r));
      setEditRule(null);
      addToast({
        type: 'success',
        title: 'Detection updated',
        message: `Rule set v${updated.version} is live.`
      });
    } catch {
      addToast({ type: 'error', title: 'Failed to update rule' });
    }
  };

  const handleRunBacktest = async (ruleId: string) => {
    setBacktestRuleId(ruleId);
    setBacktestOpen(true);
    setBacktesting(true);
    setBacktestResult(null);
    try {
      const res = await api.backtestRule(ruleId, backtestDays);
      setBacktestResult(res);
    } finally {
      setBacktesting(false);
    }
  };

  return (
    <div>
      <CaseScoringPanel />

      <div className="sec-h" style={{ marginTop: 26 }}>
        <div>
          <h2>Detections</h2>
          <span className="sub">What the detector looks for. Each detection produces signals; the case engine above decides which patterns reach an analyst.</span>
        </div>
      </div>

      {loading && <div className="rule-grid">{[0, 1, 2, 3, 4, 5].map((i) => <div key={i} className="rule-card flow-skeleton" style={{ height: 150 }} />)}</div>}
      <div className="rule-grid">
        {rules.map(rule => {
          const params = Object.entries(rule.parameters || {}).filter(([, v]) => v !== undefined && v !== null && v !== '');
          return (
            <div key={rule.id} className={`rule-card mode-${rule.mode.toLowerCase()}`}>
              <div className="rule-top">
                <span className={`rule-mode ${rule.mode.toLowerCase()}`}>{MODE_LABEL[rule.mode] || rule.mode}</span>
                <span className={`chip sm ${rule.severity === 'CRITICAL' ? 'bad' : rule.severity === 'HIGH' ? 'warn' : ''}`}>{rule.severity.toLowerCase()}</span>
              </div>
              <h4>{rule.name}</h4>
              <p>{rule.description}</p>
              {params.length > 0 && (
                <div className="rule-params">
                  {params.map(([k, v]) => <span key={k} className="mono">{PARAM_LABEL[k] || k}: <b>{String(v)}</b></span>)}
                </div>
              )}
              <div className="rule-foot">
                <span className="flow-dim mono">v{rule.version}</span>
                <span style={{ display: 'flex', gap: 6 }}>
                  <button className="btn sm" onClick={() => handleOpenEdit(rule)}>Adjust</button>
                  <button className="btn sm" onClick={() => handleRunBacktest(rule.id)}>Backtest</button>
                </span>
              </div>
            </div>
          );
        })}
      </div>

      {/* Edit Rule Knobs Modal */}
      {editRule && (
        <Modal
          open={!!editRule}
          onOpenChange={(open) => !open && setEditRule(null)}
          title={`Configure Rule: ${editRule.name}`}
          description={`Version ${editRule.version} · Template ${editRule.template}`}
          maxWidth={560}
        >
          <div style={{ display: 'grid', gap: 14 }}>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
              <div className="form-group">
                <label>Execution Mode</label>
                <select
                  className="input-select"
                  value={ruleMode}
                  onChange={e => setRuleMode(e.target.value as DetectionRule['mode'])}
                >
                  <option value="OFF">OFF (Disabled)</option>
                  <option value="SHADOW">SHADOW (Evaluate, no action)</option>
                  <option value="ALERT">ALERT (Emit Kafka event)</option>
                  <option value="CASE">CASE (Open fraud case)</option>
                  <option value="ENFORCE">ENFORCE (Also push to EIR blocklist)</option>
                </select>
              </div>

              <div className="form-group">
                <label>Severity Level</label>
                <select
                  className="input-select"
                  value={ruleSeverity}
                  onChange={e => setRuleSeverity(e.target.value as Severity)}
                >
                  <option value="CRITICAL">CRITICAL</option>
                  <option value="HIGH">HIGH</option>
                  <option value="MEDIUM">MEDIUM</option>
                  <option value="LOW">LOW</option>
                  <option value="INFO">INFO</option>
                </select>
              </div>
            </div>

            {editRule.parameters.distinctImsis !== undefined && (
              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
                <div className="form-group">
                  <label>Distinct IMSIs Threshold</label>
                  <input
                    type="number"
                    className="input-text mono"
                    value={paramDistinctImsis}
                    onChange={e => setParamDistinctImsis(e.target.value)}
                  />
                  <span className="hint">Lower values detect more SIM boxes but increase false alarms.</span>
                </div>

                <div className="form-group">
                  <label>Evaluation Window (Hours)</label>
                  <input
                    type="number"
                    className="input-text mono"
                    value={paramWindowHours}
                    onChange={e => setParamWindowHours(e.target.value)}
                  />
                  <span className="hint">Rolling evaluation window in Detection Engine.</span>
                </div>
              </div>
            )}

            {editRule.celExpression && (
              <div className="form-group">
                <label>CEL Condition Expression</label>
                <div style={{ background: 'var(--s2)', padding: '10px 12px', borderRadius: 7, fontFamily: 'var(--m)', fontSize: 12, color: 'var(--acc2)' }}>
                  {editRule.celExpression}
                </div>
              </div>
            )}

            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 14 }}>
              <button className="btn" onClick={() => setEditRule(null)}>Cancel</button>
              <button className="btn pri" onClick={handleSaveRule}>Publish New Version</button>
            </div>
          </div>
        </Modal>
      )}

      {/* Backtest Result Modal */}
      <Modal
        open={backtestOpen}
        onOpenChange={setBacktestOpen}
        title="Rule Backtest Runner"
        description="Replaying historical raw observations from Kafka to evaluate subject hit differential."
        maxWidth={640}
      >
        <div style={{ display: 'grid', gap: 16 }}>
          <div style={{ display: 'flex', gap: 10, alignItems: 'center' }}>
            <span style={{ fontSize: 12.5, color: 'var(--mut)' }}>Historical Replay Window:</span>
            <select
              className="input-select"
              style={{ width: 140, height: 30, fontSize: 12 }}
              value={backtestDays}
              onChange={e => {
                const days = parseInt(e.target.value, 10);
                setBacktestDays(days);
                handleRunBacktest(backtestRuleId);
              }}
            >
              <option value="3">Last 3 Days</option>
              <option value="7">Last 7 Days</option>
              <option value="14">Last 14 Days</option>
              <option value="30">Last 30 Days</option>
            </select>
          </div>

          {backtesting ? (
            <div style={{ padding: '36px 0', textAlign: 'center', color: 'var(--mut)', fontSize: 13 }}>
              Replaying historical Kafka stream...
            </div>
          ) : backtestResult ? (
            <div style={{ display: 'grid', gap: 14 }}>
              {/* Diff summary stats */}
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 12, background: 'var(--s2)', padding: '14px', borderRadius: 8 }}>
                <div style={{ textAlign: 'center' }}>
                  <span className="eyebrow">Observations Replayed</span>
                  <div className="mono" style={{ fontSize: 18, fontWeight: 700, color: 'var(--fg)', marginTop: 2 }}>
                    {backtestResult.observationsReplayed.toLocaleString()}
                  </div>
                </div>
                <div style={{ textAlign: 'center' }}>
                  <span className="eyebrow">Current Version Hits</span>
                  <div className="mono" style={{ fontSize: 18, fontWeight: 700, color: 'var(--mut)', marginTop: 2 }}>
                    {backtestResult.matchesCurrent}
                  </div>
                </div>
                <div style={{ textAlign: 'center' }}>
                  <span className="eyebrow">Candidate Version Hits</span>
                  <div className="mono" style={{ fontSize: 18, fontWeight: 700, color: 'var(--ok)', marginTop: 2 }}>
                    {backtestResult.matchesNew} (+{backtestResult.differenceCount})
                  </div>
                </div>
              </div>

              {/* Sample hits diff */}
              <div>
                <h4 style={{ margin: '0 0 8px', fontSize: 13, color: 'var(--fg)' }}>Sample Subjects Triggered</h4>
                <div className="panel tbl">
                  <table className="src-table">
                    <thead>
                      <tr>
                        <th>Subject</th>
                        <th>Condition Matched</th>
                        <th>Location Cell</th>
                        <th>Comparison Delta</th>
                      </tr>
                    </thead>
                    <tbody>
                      {backtestResult.sampleHits.map((hit, i) => (
                        <tr key={i}>
                          <td className="mono" style={{ fontWeight: 600 }}>{hit.subject}</td>
                          <td className="mono" style={{ fontSize: 11.5 }}>{hit.matchedBy}</td>
                          <td style={{ fontSize: 12 }}>{hit.details.cell}</td>
                          <td>
                            <span className="chip sm acc">{hit.details.deltaVsCurrent}</span>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            </div>
          ) : null}

          <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 10 }}>
            <button className="btn" onClick={() => setBacktestOpen(false)}>Close Backtest</button>
          </div>
        </div>
      </Modal>
      <CustomRulesPanel />
    </div>
  );
};
