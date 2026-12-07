import React, { useState, useEffect } from 'react';
import { api } from '../../api/client';
import { ConnectorClient } from '../../types/contracts';
import { Modal } from '../../components/common/Modal';
import { useToast } from '../../context/ToastContext';

export const ConnectorsTab: React.FC = () => {
  const { addToast } = useToast();
  const [connectors, setConnectors] = useState<ConnectorClient[]>([]);
  const [addOpen, setAddOpen] = useState(false);

  // New connector form
  const [connName, setConnName] = useState('');
  const [connType, setConnType] = useState<ConnectorClient['type']>('DEVICE_DATA_API');
  const [targetUrl, setTargetUrl] = useState('');

  useEffect(() => {
    api.getConnectors().then(res => setConnectors(res.filter(c => c.status !== 'REVOKED')));
  }, []);

  const handleTestCall = (c: ConnectorClient) => {
    if (!api.isMock) return;
    addToast({
      type: 'success',
      title: 'Connector Health Check OK',
      message: `200 OK received from ${c.targetUrl || 'Device Data API Gateway'}.`
    });
  };

  const handleAddSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!connName.trim()) return;
    if (!api.isMock) {
      try {
        const created = await api.createConnector({ name: connName.trim(), type: connType, targetUrl: targetUrl.trim() || undefined, scopes: ["sim-change", "device-change"] });
        setConnectors(prev => [created, ...prev]);
        setAddOpen(false);
        setConnName('');
        setTargetUrl('');
        addToast({ type: 'success', title: 'Connector Created', message: `Created ${created.name}.` });
      } catch (err) {
        addToast({ type: 'error', title: 'Connector not created', message: String((err as Error).message) });
      }
      return;
    }
    const newConn: ConnectorClient = {
      id: `conn-${Date.now().toString(36)}`,
      name: connName.trim(),
      type: connType,
      apiKeyPrefix: `dl_key_${Math.random().toString(36).substring(2, 6)}`,
      scopes: ["sim-change", "device-change"],
      status: "ACTIVE",
      targetUrl: targetUrl.trim() || undefined,
      requests24h: 0,
      createdAt: new Date().toISOString()
    };
    setConnectors(prev => [newConn, ...prev]);
    setAddOpen(false);
    setConnName('');
    setTargetUrl('');
    addToast({
      type: 'success',
      title: 'Connector Created',
      message: `Provisioned API credentials for ${newConn.name}.`
    });
  };

  return (
    <div>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 14 }}>
        <div>
          <h3 style={{ margin: 0, fontSize: 15, color: 'var(--fg)', textTransform: 'none' }}>
            External Connectors &amp; Device Data API
          </h3>
          <span style={{ fontSize: 12.5, color: 'var(--mut)' }}>
            Expose CAMARA standard SIM-swap &amp; device verification APIs or stream security alerts to enterprise SIEM/SOC
          </span>
        </div>
        <button className="btn pri" onClick={() => setAddOpen(true)}>
          Add Connector
        </button>
      </div>

      <div className="panel tbl">
        <table className="src-table">
          <thead>
            <tr>
              <th style={{ width: '24%' }}>Client Name</th>
              <th style={{ width: '18%' }}>Integration Type</th>
              <th style={{ width: '16%' }}>API Key Prefix</th>
              <th style={{ width: '18%' }}>Granted Scopes</th>
              <th style={{ width: '12%' }}>24h Requests</th>
              <th style={{ width: '12%' }}>Actions</th>
            </tr>
          </thead>
          <tbody>
            {connectors.map(c => (
              <tr key={c.id}>
                <td>
                  <b style={{ color: 'var(--fg)' }}>{c.name}</b>
                  {c.targetUrl && (
                    <div style={{ fontSize: 11, color: 'var(--faint)', wordBreak: 'break-all' }}>{c.targetUrl}</div>
                  )}
                </td>
                <td>
                  <span className="chip sm acc">{c.type}</span>
                </td>
                <td className="mono" style={{ fontSize: 12 }}>
                  {c.apiKeyPrefix}••••
                </td>
                <td>
                  <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap' }}>
                    {c.scopes.map(s => (
                      <span key={s} className="chip sm">{s}</span>
                    ))}
                  </div>
                </td>
                <td className="mono" style={{ fontWeight: 600 }}>{c.requests24h.toLocaleString()}</td>
                <td>
                  {api.isMock && (
                    <button className="btn sm" onClick={() => handleTestCall(c)}>
                      Test Ping
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {/* Add Connector Dialog */}
      <Modal
        open={addOpen}
        onOpenChange={setAddOpen}
        title="Add Connector / API Client"
        description="Provision programmatic credentials for a NAP / CAMARA gateway, external bank fraud gateway or SIEM."
        maxWidth={500}
      >
        <form onSubmit={handleAddSubmit} style={{ display: 'grid', gap: 14 }}>
          <div className="form-group">
            <label>Client Name</label>
            <input
              className="input-text"
              required
              placeholder="Connector name"
              value={connName}
              onChange={e => setConnName(e.target.value)}
            />
          </div>

          <div className="form-group">
            <label>Integration Type</label>
            <select
              className="input-select"
              value={connType}
              onChange={e => setConnType(e.target.value as ConnectorClient['type'])}
            >
              <option value="DEVICE_DATA_API">Device Data API (REST / JSON)</option>
              <option value="NAP_CAMARA">NAP / CAMARA connector (SIM Swap)</option>
              <option value="WEBHOOK">Webhook Push (Outbound Events)</option>
              <option value="BI_EXPORT">ClickHouse / BI Data Pipeline</option>
            </select>
          </div>

          <div className="form-group">
            <label>Target Webhook / Endpoint URL (Optional)</label>
            <input
              className="input-text"
              placeholder="https://partner.example/callbacks"
              value={targetUrl}
              onChange={e => setTargetUrl(e.target.value)}
            />
          </div>

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 8 }}>
            <button type="button" className="btn" onClick={() => setAddOpen(false)}>Cancel</button>
            <button type="submit" className="btn pri">Generate Credentials</button>
          </div>
        </form>
      </Modal>
    </div>
  );
};
