import React, { useState, useEffect } from 'react';
import { api } from '../../api/client';
import { DeviceEvent, Severity } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Modal } from '../../components/common/Modal';

export const LiveActivityPage: React.FC = () => {
  const [events, setEvents] = useState<DeviceEvent[]>([]);
  const [loading, setLoading] = useState(true);
  const [isLive, setIsLive] = useState(true);
  const [typeFilter, setTypeFilter] = useState('ALL');
  const [severityFilter, setSeverityFilter] = useState('ALL');
  const [selectedEvent, setSelectedEvent] = useState<DeviceEvent | null>(null);

  useEffect(() => {
    loadEvents();
  }, [typeFilter, severityFilter]);

  // Simulate real-time SSE event reception when live is active
  const [streamState, setStreamState] = useState<'connecting' | 'open' | 'error'>('connecting');
  const matchesFilters = (e: DeviceEvent) =>
    (typeFilter === 'ALL' || e.type === typeFilter) && (severityFilter === 'ALL' || e.severity === severityFilter);

  // Real mode: subscribe to the server-sent events stream and prepend events as they arrive
  useEffect(() => {
    if (api.isMock || !isLive) return;
    setStreamState('connecting');
    const es = new EventSource(api.eventStreamUrl());
    es.onopen = () => setStreamState('open');
    es.onerror = () => setStreamState('error');
    const onEvent = (m: MessageEvent) => {
      try {
        const evt = JSON.parse(m.data) as DeviceEvent;
        if (!evt || !evt.id || !matchesFilters(evt)) return;
        setStreamState('open');
        setEvents(prev => (prev.some(p => p.id === evt.id) ? prev : [evt, ...prev.slice(0, 49)]));
      } catch { /* ignore non-event messages (heartbeats) */ }
    };
    // the server names its messages "event"; unnamed messages are accepted too
    es.addEventListener('event', onEvent as EventListener);
    es.onmessage = onEvent;
    // start from the latest events so the page is never empty while the stream warms up
    api.getEvents(typeFilter === 'ALL' ? undefined : typeFilter, severityFilter === 'ALL' ? undefined : severityFilter, undefined, undefined, 1, 50)
      .then(r => setEvents(prev => {
        const ids = new Set(prev.map(p => p.id));
        return [...prev, ...r.items.filter(e => !ids.has(e.id))].slice(0, 50);
      }))
      .catch(() => { /* the stream alone still works */ });
    return () => es.close();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isLive, typeFilter, severityFilter]);

  // Mock mode only: simulate real-time event reception
  useEffect(() => {
    if (!api.isMock || !isLive) return;

    const interval = setInterval(() => {
      // Pick random event template and mutate timestamp to now
      const mockTypes = ["DEVICE_CHANGE", "SIM_SWAP", "NEW_SUBSCRIBER", "SOFTWARE_UPDATE", "IMEI_SHARED"];
      const randType = mockTypes[Math.floor(Math.random() * mockTypes.length)];
      const newEvt: DeviceEvent = {
        id: `evt-stream-${Date.now()}`,
        version: 1,
        at: new Date().toISOString(),
        type: randType,
        severity: randType === "SIM_SWAP" ? "HIGH" : randType === "IMEI_SHARED" ? "MEDIUM" : "INFO",
        imsi: `001010000${Math.floor(100000 + Math.random() * 900000)}`,
        msisdn: `+999911${Math.floor(100000 + Math.random() * 900000)}`,
        imei: `35947319${Math.floor(1000000 + Math.random() * 9000000)}`,
        tac: "35947319",
        device: "Samsung Galaxy A34 5G",
        confidence: 0.98,
        roaming: false,
        source: {
          collectorId: "dia-addis-1",
          site: "Addis Ababa Core",
          adapter: "Diameter S6a",
          interface: "S6a"
        },
        details: {
          reason: "Live observation stream",
          observedAt: new Date().toLocaleTimeString()
        }
      };

      setEvents(prev => [newEvt, ...prev.slice(0, 49)]);
    }, 4000);

    return () => clearInterval(interval);
  }, [isLive]);

  const loadEvents = async () => {
    try {
      setLoading(true);
      const res = await api.getEvents(typeFilter === 'ALL' ? undefined : typeFilter, severityFilter === 'ALL' ? undefined : severityFilter, undefined, undefined, 1, 30);
      setEvents(res.items);
    } catch {
      /* keep what is on screen; the stream continues */
    } finally {
      setLoading(false);
    }
  };

  const getSeverityBadge = (sev: Severity) => {
    if (sev === "CRITICAL") return "chip sm bad";
    if (sev === "HIGH" || sev === "MEDIUM") return "chip sm warn";
    return "chip sm";
  };

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: "Operate" }, { label: "Live activity" }]}
        title="Live Signalling Activity"
        subtitle="Real-time event stream evaluated by the detection core over incoming SS7 MAP and Diameter S6a/S13 frames"
        badges={
          <>
            <span className={`chip ${isLive ? 'ok' : ''}`}>
              <i className={isLive ? 'live' : ''} />
              {!isLive ? 'STREAM PAUSED' : api.isMock || streamState === 'open' ? 'STREAMING ACTIVE' : streamState === 'error' ? 'STREAM RECONNECTING' : 'CONNECTING'}
            </span>
            <span className="chip">
              <i />
              {events.length} Events In Buffer
            </span>
          </>
        }
        actions={
          <>
            <button
              className={`btn ${isLive ? '' : 'pri'}`}
              onClick={() => setIsLive(!isLive)}
            >
              {isLive ? 'Pause Stream' : 'Resume Live'}
            </button>
            <button className="btn" onClick={() => loadEvents()}>
              Refresh
            </button>
          </>
        }
      />

      {/* Filter Toolbar */}
      <div
        className="panel"
        style={{
          padding: '12px 18px',
          marginTop: 18,
          display: 'flex',
          flexWrap: 'wrap',
          gap: 12,
          alignItems: 'center'
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
          <span style={{ fontSize: 12, color: 'var(--mut)' }}>Rule Type:</span>
          <select
            className="input-select"
            style={{ width: 180, height: 30, fontSize: 12 }}
            value={typeFilter}
            onChange={e => setTypeFilter(e.target.value)}
          >
            <option value="ALL">All Event Types</option>
            <option value="DEVICE_CHANGE">DEVICE_CHANGE</option>
            <option value="SIM_SWAP">SIM_SWAP</option>
            <option value="SIM_BOX_SUSPECT">SIM_BOX_SUSPECT</option>
            <option value="IMEI_SHARED">IMEI_SHARED</option>
            <option value="IOT_SIM_IN_HANDSET">IOT_SIM_IN_HANDSET</option>
            <option value="NEW_SUBSCRIBER">NEW_SUBSCRIBER</option>
            <option value="SOFTWARE_UPDATE">SOFTWARE_UPDATE</option>
            <option value="BLOCKED_DEVICE">BLOCKED_DEVICE</option>
            <option value="INVALID_IMEI">INVALID_IMEI</option>
          </select>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
          <span style={{ fontSize: 12, color: 'var(--mut)' }}>Severity:</span>
          <select
            className="input-select"
            style={{ width: 140, height: 30, fontSize: 12 }}
            value={severityFilter}
            onChange={e => setSeverityFilter(e.target.value)}
          >
            <option value="ALL">All Severities</option>
            <option value="CRITICAL">Critical</option>
            <option value="HIGH">High</option>
            <option value="MEDIUM">Medium</option>
            <option value="LOW">Low</option>
            <option value="INFO">Info</option>
          </select>
        </div>
      </div>

      {/* Events Table */}
      <div className="sec">
        <div className="panel tbl">
          <table className="src-table">
            <thead>
              <tr>
                <th style={{ width: '13%' }}>Time</th>
                <th style={{ width: '18%' }}>Event Type</th>
                <th style={{ width: '10%' }}>Severity</th>
                <th style={{ width: '18%' }}>Subject (MSISDN / IMSI)</th>
                <th style={{ width: '21%' }}>Device Model</th>
                <th style={{ width: '12%' }}>Source</th>
                <th style={{ width: '8%' }}>Action</th>
              </tr>
            </thead>
            <tbody>
              {events.length === 0 && !loading && (
                <tr>
                  <td colSpan={7} style={{ padding: 24, textAlign: 'center', color: 'var(--mut)' }}>
                    No events yet{isLive && !api.isMock ? ' — waiting for the live stream' : ''}.
                  </td>
                </tr>
              )}
              {events.map((evt) => (
                <tr
                  key={evt.id}
                  style={{ cursor: 'pointer' }}
                  onClick={() => setSelectedEvent(evt)}
                >
                  <td className="mono" style={{ fontSize: 12, color: 'var(--mut)' }}>
                    {new Date(evt.at).toLocaleTimeString()}
                  </td>
                  <td>
                    <b className="mono" style={{ color: 'var(--fg)', fontSize: 12.5 }}>{evt.type}</b>
                    {evt.subkind && (
                      <div style={{ fontSize: 11, color: 'var(--faint)' }}>{evt.subkind}</div>
                    )}
                  </td>
                  <td>
                    <span className={getSeverityBadge(evt.severity)}>
                      <i />
                      {evt.severity}
                    </span>
                  </td>
                  <td>
                    <div className="mono" style={{ fontSize: 13, color: 'var(--fg)' }}>
                      {evt.msisdn || evt.imsi}
                    </div>
                    {evt.msisdn && (
                      <div className="mono" style={{ fontSize: 11, color: 'var(--faint)' }}>
                        IMSI {evt.imsi}
                      </div>
                    )}
                  </td>
                  <td>
                    <div style={{ fontSize: 13, color: 'var(--fg2)' }}>{evt.device || 'Unmapped TAC'}</div>
                    {evt.imei && (
                      <div className="mono" style={{ fontSize: 11, color: 'var(--faint)' }}>
                        IMEI {evt.imei}
                      </div>
                    )}
                  </td>
                  <td>
                    <div style={{ fontSize: 12, color: 'var(--mut)' }}>
                      {evt.source?.adapter || '—'}
                    </div>
                    <div style={{ fontSize: 11, color: 'var(--faint)' }}>
                      {evt.source?.site || '—'}
                    </div>
                  </td>
                  <td>
                    <button className="btn sm" onClick={(e) => { e.stopPropagation(); setSelectedEvent(evt); }}>
                      View
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      {/* Event Details Modal */}
      {selectedEvent && (
        <Modal
          open={!!selectedEvent}
          onOpenChange={(open) => !open && setSelectedEvent(null)}
          title={`Event Details · ${selectedEvent.type}`}
          description={`ID ${selectedEvent.id} · Evaluated at ${new Date(selectedEvent.at).toLocaleString()}`}
          maxWidth={640}
        >
          <div style={{ display: 'grid', gap: 16 }}>
            {/* Top facts row */}
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 12, padding: '12px 0', borderBottom: '1px solid var(--line)' }}>
              <div>
                <span className="eyebrow">Severity</span>
                <div style={{ marginTop: 4 }}>
                  <span className={getSeverityBadge(selectedEvent.severity)}>
                    <i />
                    {selectedEvent.severity}
                  </span>
                </div>
              </div>
              <div>
                <span className="eyebrow">Confidence</span>
                <div className="mono" style={{ fontSize: 15, fontWeight: 600, marginTop: 4 }}>
                  {Math.round((selectedEvent.confidence ?? 0) * 100)}%
                </div>
              </div>
              <div>
                <span className="eyebrow">Roaming State</span>
                <div style={{ fontSize: 13, marginTop: 4 }}>
                  {selectedEvent.roaming ? 'Foreign Roamer' : 'Home network'}
                </div>
              </div>
            </div>

            {/* Triplet Subject details */}
            <div>
              <h4 style={{ margin: '0 0 8px', fontSize: 13, color: 'var(--fg)' }}>Identity Triplet</h4>
              <div style={{ background: 'var(--s2)', padding: '10px 14px', borderRadius: 8, fontSize: 13, display: 'grid', gap: 6 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between' }}>
                  <span style={{ color: 'var(--mut)' }}>IMSI:</span>
                  <span className="mono">{selectedEvent.imsi}</span>
                </div>
                <div style={{ display: 'flex', justifyContent: 'space-between' }}>
                  <span style={{ color: 'var(--mut)' }}>MSISDN:</span>
                  <span className="mono">{selectedEvent.msisdn || 'None'}</span>
                </div>
                <div style={{ display: 'flex', justifyContent: 'space-between' }}>
                  <span style={{ color: 'var(--mut)' }}>IMEI:</span>
                  <span className="mono">{selectedEvent.imei || 'None'}</span>
                </div>
                <div style={{ display: 'flex', justifyContent: 'space-between' }}>
                  <span style={{ color: 'var(--mut)' }}>Device:</span>
                  <span>{selectedEvent.device || 'Unknown'} (TAC {selectedEvent.tac})</span>
                </div>
              </div>
            </div>

            {/* Rule Details dictionary */}
            <div>
              <h4 style={{ margin: '0 0 8px', fontSize: 13, color: 'var(--fg)' }}>Detector Details &amp; Parameters</h4>
              <div style={{ background: 'var(--s2)', padding: '10px 14px', borderRadius: 8, fontSize: 12.5, display: 'grid', gap: 6 }}>
                {Object.entries(selectedEvent.details || {}).map(([k, v]) => (
                  <div key={k} style={{ display: 'flex', justifyContent: 'space-between', gap: 10 }}>
                    <span style={{ color: 'var(--mut)' }}>{k}:</span>
                    <span style={{ color: 'var(--fg2)', textAlign: 'right' }}>{v}</span>
                  </div>
                ))}
              </div>
            </div>

            {/* Source Origin */}
            <div>
              <h4 style={{ margin: '0 0 8px', fontSize: 13, color: 'var(--fg)' }}>Collector Origin</h4>
              <div style={{ fontSize: 12.5, color: 'var(--mut)' }}>
                {selectedEvent.source?.collectorId} ({selectedEvent.source?.adapter}) via {selectedEvent.source?.node} · Site: {selectedEvent.source?.site}
              </div>
            </div>
          </div>
        </Modal>
      )}
    </div>
  );
};
