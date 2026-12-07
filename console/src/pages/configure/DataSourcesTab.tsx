import React, { useEffect, useState } from 'react';
import { api } from '../../api/client';
import { MOCK_COLLECTORS } from '../../mocks/insights';
import { Modal } from '../../components/common/Modal';
import { useToast } from '../../context/ToastContext';

export const DataSourcesTab: React.FC = () => {
  const { addToast } = useToast();
  const [collectors, setCollectors] = useState(api.isMock ? MOCK_COLLECTORS : []);

  useEffect(() => {
    if (api.isMock) return;
    const load = () => api.getDataQuality().then(r => setCollectors(r.collectors as typeof MOCK_COLLECTORS)).catch(() => undefined);
    load();
    const t = setInterval(() => { if (!document.hidden) load(); }, 15000);
    return () => clearInterval(t);
  }, []);
  const [wizardOpen, setWizardOpen] = useState(false);
  const [step, setStep] = useState(1);

  // Wizard state
  const [sourceType, setSourceType] = useState('DIAMETER_S6A');
  const [collectorId, setCollectorId] = useState('');
  const [peerHost, setPeerHost] = useState('');
  const [peerPort, setPeerPort] = useState('3868');
  const [tested, setTested] = useState(false);

  const handleTestConnection = async () => {
    if (api.isMock) {
      setTested(true);
      addToast({ type: 'success', title: 'Connection Succeeded', message: 'Received 12 test observations (Diameter CER/CEA handshake OK).' });
      return;
    }
    // Real mode: a source is working when its collector reports traffic for this link in the last 5 minutes.
    const r = await api.getDataQuality();
    const hit = r.collectors.find(c => (collectorId && c.collectorId === collectorId) || (peerHost && String(c.link).includes(peerHost)));
    setTested(!!hit);
    addToast(hit
      ? { type: 'success', title: 'Traffic seen', message: `${hit.collectorId} · ${hit.link}: ${hit.ratePerSec}/s in the last 5 minutes.` }
      : { type: 'error', title: 'No traffic yet', message: 'No collector has reported this link in the last 5 minutes. Check the peer configuration and the collector config below.' });
  };

  const handleFinishWizard = () => {
    setWizardOpen(false);
    if (!api.isMock) {
      // Real mode: collectors register themselves when they start reporting; nothing is added locally.
      addToast({ type: 'info', title: 'Waiting for the collector', message: 'The source appears in the list once its collector reports traffic.' });
      setStep(1);
      setTested(false);
      return;
    }
    setCollectors(prev => [
      ...prev,
      {
        collectorId: collectorId || `dia-${Date.now().toString(36)}`,
        adapter: sourceType === 'DIAMETER_S6A' ? 'Diameter S6a / S13' : 'SS7 MAP Mirror',
        link: peerHost || 'mme-new-core.example.com',
        ratePerSec: 140,
        completeness: { imsi: 1.0, msisdn: 0.95, imei: 0.98 },
        dedupRatio: 1.02,
        errors: 0,
        lastHeartbeat: 'Just now'
      }
    ]);
    addToast({
      type: 'success',
      title: 'Data Source Added',
      message: `Collector ${collectorId} enabled and streaming.`
    });
    setStep(1);
    setTested(false);
  };

  return (
    <div>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 14 }}>
        <div>
          <h3 style={{ margin: 0, fontSize: 15, color: 'var(--fg)', textTransform: 'none' }}>
            Active Collector Links
          </h3>
          <span style={{ fontSize: 12.5, color: 'var(--mut)' }}>
            Mirrored signalling feeds forwarding mobility observations into Kafka topic dmc.obs.raw
          </span>
        </div>
        <button className="btn pri" onClick={() => setWizardOpen(true)}>
          Add Data Source (Wizard)
        </button>
      </div>

      <div className="panel tbl">
        <table className="src-table">
          <thead>
            <tr>
              <th>Collector ID</th>
              <th>Adapter Protocol</th>
              <th>Link / Peer Endpoint</th>
              <th>Throughput</th>
              <th>Completeness</th>
              <th>Status</th>
            </tr>
          </thead>
          <tbody>
            {collectors.map(c => (
              <tr key={c.collectorId}>
                <td className="mono" style={{ fontWeight: 600, color: 'var(--fg)' }}>{c.collectorId}</td>
                <td><span className="chip sm acc">{c.adapter}</span></td>
                <td className="mono" style={{ fontSize: 12 }}>{c.link}</td>
                <td className="mono">{c.ratePerSec} obs/s</td>
                <td>
                  <span style={{ fontSize: 12, color: 'var(--ok)' }}>
                    IMSI {Math.round(c.completeness.imsi * 100)}% · MSISDN {Math.round(c.completeness.msisdn * 100)}%
                  </span>
                </td>
                <td>
                  <span className="chip sm ok">
                    <i className="live" /> Connected
                  </span>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {/* Add Data Source 5-Step Wizard Dialog */}
      <Modal
        open={wizardOpen}
        onOpenChange={setWizardOpen}
        title="Add Data Source Wizard"
        description={`Step ${step} of 4: ${step === 1 ? 'Adapter Type' : step === 2 ? 'Connection Details' : step === 3 ? 'Identity Contribution' : 'Live Test & Enable'}`}
        maxWidth={540}
      >
        <div style={{ display: 'grid', gap: 16 }}>
          {step === 1 && (
            <div style={{ display: 'grid', gap: 12 }}>
              <label style={{ fontSize: 13, color: 'var(--fg)', fontWeight: 500 }}>Select Signalling Adapter</label>
              <div style={{ display: 'grid', gap: 8 }}>
                {[
                  { id: 'DIAMETER_S6A', name: 'Diameter S6a / S13 Mirror (MME / HSS)', desc: 'Provides IMSI, MSISDN via ULA, and 14-digit IMEI with check digit' },
                  { id: 'SS7_MAP', name: 'SS7 MAP Mirror (VLR / HLR)', desc: 'Passively monitors UpdateLocation, CheckIMEI, and InsertSubscriberData' },
                  { id: 'OCS_GY', name: 'Diameter Gy / OCS Feed', desc: 'Authoritative data session credit control reporting active MSISDN and IMEI' },
                  { id: 'PROV_API', name: 'BSS Provisioning Feed', desc: 'SIM inventory and subscriber creation events directly from CRM / BSS' }
                ].map(item => (
                  <label
                    key={item.id}
                    style={{
                      display: 'flex',
                      alignItems: 'flex-start',
                      gap: 10,
                      padding: '10px 14px',
                      borderRadius: 8,
                      background: sourceType === item.id ? 'var(--s2)' : 'transparent',
                      border: `1px solid ${sourceType === item.id ? 'var(--acc2)' : 'var(--line)'}`,
                      cursor: 'pointer'
                    }}
                  >
                    <input
                      type="radio"
                      name="adapterType"
                      checked={sourceType === item.id}
                      onChange={() => setSourceType(item.id)}
                      style={{ marginTop: 3 }}
                    />
                    <div>
                      <b style={{ display: 'block', fontSize: 13, color: 'var(--fg)' }}>{item.name}</b>
                      <span style={{ fontSize: 12, color: 'var(--mut)' }}>{item.desc}</span>
                    </div>
                  </label>
                ))}
              </div>
            </div>
          )}

          {step === 2 && (
            <div style={{ display: 'grid', gap: 12 }}>
              <div className="form-group">
                <label>Collector Identifier</label>
                <input
                  className="input-text mono"
                  placeholder="Collector ID"
                  value={collectorId}
                  onChange={e => setCollectorId(e.target.value)}
                />
              </div>

              <div style={{ display: 'grid', gridTemplateColumns: '2.5fr 1fr', gap: 10 }}>
                <div className="form-group">
                  <label>Peer Hostname or IP</label>
                  <input
                    className="input-text mono"
                    placeholder="peer.host.example"
                    value={peerHost}
                    onChange={e => setPeerHost(e.target.value)}
                  />
                </div>
                <div className="form-group">
                  <label>Port</label>
                  <input
                    className="input-text mono"
                    value={peerPort}
                    onChange={e => setPeerPort(e.target.value)}
                  />
                </div>
              </div>
            </div>
          )}

          {step === 3 && (
            <div style={{ display: 'grid', gap: 12 }}>
              <span className="eyebrow">Identity Fields Expected</span>
              <div style={{ background: 'var(--s2)', padding: '12px 16px', borderRadius: 8, fontSize: 13, display: 'grid', gap: 8 }}>
                <label style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                  <input type="checkbox" defaultChecked disabled />
                  <span>IMSI (Mandatory mobility identity)</span>
                </label>
                <label style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                  <input type="checkbox" defaultChecked />
                  <span>IMEI / IMEISV (Terminal-Information AVP)</span>
                </label>
                <label style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                  <input type="checkbox" defaultChecked />
                  <span>MSISDN (Subscription-Data AVP)</span>
                </label>
              </div>
            </div>
          )}

          {step === 4 && (
            <div style={{ display: 'grid', gap: 14 }}>
              <div style={{ padding: '16px', background: 'var(--s2)', borderRadius: 8, textAlign: 'center' }}>
                <p style={{ margin: '0 0 12px', fontSize: 13, color: 'var(--fg2)' }}>
                  Verify link connectivity and sample 10 live frames from {peerHost || 'the configured peer'}.
                </p>
                <button type="button" className="btn pri" onClick={handleTestConnection}>
                  Run Live Connection Test
                </button>
              </div>

              {tested && (
                <div style={{ padding: '10px 14px', background: 'var(--okw)', border: '1px solid var(--ok)', borderRadius: 7, fontSize: 12.5, color: 'var(--ok)' }}>
                  Handshake verified. Ingestion ready.
                </div>
              )}
            </div>
          )}

          {/* Wizard step actions */}
          <div style={{ display: 'flex', justifyContent: 'space-between', marginTop: 14, borderTop: '1px solid var(--line)', paddingTop: 14 }}>
            <button
              type="button"
              className="btn"
              disabled={step === 1}
              onClick={() => setStep(s => Math.max(1, s - 1))}
            >
              Previous
            </button>

            {step < 4 ? (
              <button
                type="button"
                className="btn pri"
                onClick={() => setStep(s => Math.min(4, s + 1))}
              >
                Next Step
              </button>
            ) : (
              <button
                type="button"
                className="btn pri"
                onClick={handleFinishWizard}
              >
                Enable &amp; Start Ingestion
              </button>
            )}
          </div>
        </div>
      </Modal>
    </div>
  );
};
