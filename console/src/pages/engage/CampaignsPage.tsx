import React, { useState, useEffect } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { api } from '../../api/client';
import { Campaign, Segment } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Pager } from '../../components/common/Pager';
import { BarList, Card, Stat, fmtN, fmtPct } from '../../components/charts/Charts';
import { Modal } from '../../components/common/Modal';
import { useToast } from '../../context/ToastContext';

export const CampaignsPage: React.FC = () => {
  const { addToast } = useToast();
  const [campaigns, setCampaigns] = useState<Campaign[]>([]);
  const [segments, setSegments] = useState<Segment[]>([]);
  const [loading, setLoading] = useState(true);
  const [campPage, setCampPage] = useState(0);
  const [wizardOpen, setWizardOpen] = useState(false);

  // Wizard state
  const [campName, setCampName] = useState('');
  const [campSegmentId, setCampSegmentId] = useState('');
  const location = useLocation();
  const presetSegment = (location.state as { segmentId?: string } | null)?.segmentId;
  const [campType, setCampType] = useState<'ONE_OFF' | 'TRIGGERED'>('TRIGGERED');
  const [campTrigger, setCampTrigger] = useState('DEVICE_CHANGE');
  const [campChannel, setCampChannel] = useState<'SMS' | 'OTA_SETTINGS' | 'USSD' | 'WEBHOOK'>('SMS');
  const [campTemplate, setCampTemplate] = useState('Your {model} supports 5G on our network. Reply STOP to opt out.');
  const [campRateLimit, setCampRateLimit] = useState('50');

  useEffect(() => {
    loadAll();
  }, []);

  const loadAll = async () => {
    try {
      setLoading(true);
      const [cRes, sRes] = await Promise.all([
        api.getCampaigns(),
        api.getSegments()
      ]);
      setCampaigns(cRes);
      setSegments(sRes);
      if (presetSegment) { setCampSegmentId(presetSegment); setCampType('ONE_OFF'); setWizardOpen(true); }
      else if (sRes.length > 0) setCampSegmentId(sRes[0].id);
    } finally {
      setLoading(false);
    }
  };

  const handleCreateSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!campName.trim()) return;
    try {
      const seg = segments.find(s => s.id === campSegmentId);
      const created = await api.createCampaign({
        name: campName.trim(),
        segmentId: campSegmentId,
        segmentName: seg?.name || 'Targeted segment',
        type: campType,
        triggerEvent: campType === 'TRIGGERED' ? campTrigger : undefined,
        channel: campChannel,
        messageTemplate: campTemplate,
        rateLimitPerSec: parseInt(campRateLimit, 10) || 50
      });
      setCampaigns(prev => [created, ...prev]);
      setWizardOpen(false);
      setCampName('');
      addToast({
        type: 'success',
        title: 'Campaign Created',
        message: `Created "${created.name}" in DRAFT mode.`
      });
    } catch {
      addToast({ type: 'error', title: 'Failed to create campaign' });
    }
  };

  const getStatusBadge = (status: Campaign['status']) => {
    if (status === 'ACTIVE') return 'chip sm ok';
    if (status === 'COMPLETED') return 'chip sm';
    if (status === 'PAUSED') return 'chip sm warn';
    return 'chip sm acc';
  };

  return (
    <div>
      <PageHeader
        breadcrumbs={[{ label: "Engage" }, { label: "Campaigns" }]}
        title="Campaigns"
        subtitle="Event-triggered and batch notification workflows with hard consent enforcement and SMSC rate-limiting"
        badges={
          <>
            <span className={`chip ${campaigns.some(c => c.status === 'ACTIVE') ? 'ok' : ''}`}><i />{campaigns.filter(c => c.status === 'ACTIVE').length} running</span>
            <span className="chip"><i />{campaigns.length} campaigns</span>
            {campaigns.some(c => c.status === 'PENDING_APPROVAL') && <span className="chip warn"><i />{campaigns.filter(c => c.status === 'PENDING_APPROVAL').length} awaiting approval</span>}
          </>
        }
        actions={
          <button className="btn pri" onClick={() => setWizardOpen(true)}>
            New Campaign
          </button>
        }
      />

      {loading && campaigns.length === 0 ? (
        <div className="g g-4" style={{ marginTop: 18 }}>{[0, 1, 2, 3].map(k => <div key={k} className="skeleton" style={{ height: 96 }} />)}</div>
      ) : campaigns.length > 0 && (() => {
        const sum = (k: 'targeted' | 'sent' | 'delivered' | 'failed') => campaigns.reduce((a, c) => a + (c.stats?.[k] || 0), 0);
        const sent = sum('sent'), delivered = sum('delivered'), failed = sum('failed'), targeted = sum('targeted');
        const top = [...campaigns].filter(c => c.stats?.sent).sort((a, b) => (b.stats.sent || 0) - (a.stats.sent || 0)).slice(0, 8);
        return (
          <>
            <div className="g g-4" style={{ marginTop: 18 }}>
              <Stat label="Targeted" value={fmtN(targeted)} note="subscribers across all campaigns" />
              <Stat label="Sent" value={fmtN(sent)} note={targeted ? `${fmtPct(sent / targeted, 0)} of targeted` : ''} />
              <Stat label="Delivery rate" value={sent ? fmtPct(delivered / sent, 1) : '—'} note={`${fmtN(delivered)} delivery receipts`} tone={sent && delivered / sent < 0.9 ? 'warn' : 'ok'} />
              <Stat label="Failed" value={fmtN(failed)} note={sent ? `${fmtPct(failed / sent, 1)} of sent` : ''} tone={failed ? 'bad' : 'ok'} />
            </div>
            <div className="g" style={{ gridTemplateColumns: 'minmax(0, 1fr) minmax(0, 1.4fr)', gap: 14, marginTop: 14 }}>
              <Card title="Delivery funnel" sub="All campaigns · targeted → sent → delivered">
                <BarList data={[{ label: 'Targeted', value: targeted }, { label: 'Sent', value: sent }, { label: 'Delivered', value: delivered }, { label: 'Failed', value: failed }]} total={targeted} color="var(--c1)" />
              </Card>
              <Card title="Largest campaigns" sub="Messages sent, with delivery rate">
                <BarList data={top.map(c => ({ label: `${c.name} (${(c.createdAt || "").slice(5, 16).replace("T", " ")}) · ${c.stats.sent ? fmtPct(c.stats.delivered / c.stats.sent, 0) : "—"} delivered`, value: c.stats.sent }))} color="var(--c3)" />
              </Card>
            </div>
          </>
        );
      })()}

      {/* Campaigns Table */}
      <div className="sec">
        <div className="panel tbl">
          <table className="src-table">
            <thead>
              <tr>
                <th style={{ width: '26%' }}>Campaign Name</th>
                <th style={{ width: '18%' }}>Target Segment</th>
                <th style={{ width: '12%' }}>Type</th>
                <th style={{ width: '12%' }}>Channel</th>
                <th style={{ width: '12%' }}>Progress (Delivered)</th>
                <th style={{ width: '10%' }}>Status</th>
                <th style={{ width: '10%' }}>Action</th>
              </tr>
            </thead>
            <tbody>
              {campaigns.slice(campPage * 15, (campPage + 1) * 15).map(camp => {
                const deliveredPct = camp.stats.targeted > 0
                  ? Math.round((camp.stats.delivered / camp.stats.targeted) * 100)
                  : 0;
                return (
                  <tr key={camp.id}>
                    <td>
                      <Link
                        to={`/engage/campaigns/${camp.id}`}
                        style={{ color: 'var(--fg)', textDecoration: 'none', fontWeight: 600 }}
                      >
                        {camp.name}
                      </Link>
                      {camp.triggerEvent && (
                        <div className="mono" style={{ fontSize: 11, color: 'var(--faint)' }}>
                          Trigger: {camp.triggerEvent}
                        </div>
                      )}
                    </td>
                    <td style={{ fontSize: 13, color: 'var(--fg2)' }}>{camp.segmentName}</td>
                    <td>
                      <span className="chip sm">
                        {camp.type === 'TRIGGERED' ? 'Event Triggered' : 'One-Off Batch'}
                      </span>
                    </td>
                    <td>
                      <span className="chip sm acc">
                        {camp.channel === 'OTA_SETTINGS' ? 'OTA Settings (OMA-CP)' : camp.channel}
                      </span>
                    </td>
                    <td>
                      <div style={{ display: 'grid', gap: 4 }}>
                        <span className="mono" style={{ fontSize: 12 }}>
                          {camp.stats.delivered.toLocaleString()} / {camp.stats.targeted.toLocaleString()}
                        </span>
                        <div style={{ height: 5, background: 'var(--s3)', borderRadius: 3, overflow: 'hidden' }}>
                          <div style={{ width: `${deliveredPct}%`, height: '100%', background: 'var(--ok)' }} />
                        </div>
                      </div>
                    </td>
                    <td>
                      <span className={getStatusBadge(camp.status)}>
                        {camp.status}
                      </span>
                    </td>
                    <td>
                      <Link to={`/engage/campaigns/${camp.id}`} className="btn sm">
                        Manage
                      </Link>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
            <Pager page={campPage} size={15} total={campaigns.length} onPage={setCampPage} />
        </div>
      </div>

      {/* Campaign Creation Wizard Dialog */}
      <Modal
        open={wizardOpen}
        onOpenChange={setWizardOpen}
        title="Launch Engagement Campaign"
        description="Configure audience criteria, channel protocol, message body and safety throughput throttles."
        maxWidth={620}
      >
        <form onSubmit={handleCreateSubmit} style={{ display: 'grid', gap: 14 }}>
          <div className="form-group">
            <label>Campaign Name</label>
            <input
              className="input-text"
              required
              placeholder="Campaign name"
              value={campName}
              onChange={e => setCampName(e.target.value)}
            />
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
            <div className="form-group">
              <label>Target Audience Segment</label>
              <select
                className="input-select"
                value={campSegmentId}
                onChange={e => setCampSegmentId(e.target.value)}
              >
                {segments.map(s => (
                  <option key={s.id} value={s.id}>
                    {s.name} ({s.count.toLocaleString()} subs)
                  </option>
                ))}
              </select>
            </div>

            <div className="form-group">
              <label>Campaign Type</label>
              <select
                className="input-select"
                value={campType}
                onChange={e => setCampType(e.target.value as 'ONE_OFF' | 'TRIGGERED')}
              >
                <option value="TRIGGERED">Triggered (Live on Event)</option>
                <option value="ONE_OFF">One-off Scheduled Batch</option>
              </select>
            </div>
          </div>

          {campType === 'TRIGGERED' && (
            <div className="form-group">
              <label>Trigger Event Trigger</label>
              <select
                className="input-select"
                value={campTrigger}
                onChange={e => setCampTrigger(e.target.value)}
              >
                <option value="DEVICE_CHANGE">DEVICE_CHANGE (New Handset Inserted)</option>
                <option value="NEW_SUBSCRIBER">NEW_SUBSCRIBER (First Activation)</option>
                <option value="SIM_SWAP">SIM_SWAP (Card Replacement)</option>
              </select>
            </div>
          )}

          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
            <div className="form-group">
              <label>Delivery Channel</label>
              <select
                className="input-select"
                value={campChannel}
                onChange={e => setCampChannel(e.target.value as 'SMS' | 'OTA_SETTINGS' | 'USSD' | 'WEBHOOK')}
              >
                <option value="SMS">Binary / Text SMS (SMPP)</option>
                <option value="OTA_SETTINGS">OTA Settings (OMA-CP WAP Push)</option>
                <option value="USSD">Network-Initiated USSD</option>
                <option value="WEBHOOK">External Webhook Gateway</option>
              </select>
            </div>

            <div className="form-group">
              <label>Throttling (Messages / sec)</label>
              <input
                type="number"
                className="input-text mono"
                value={campRateLimit}
                onChange={e => setCampRateLimit(e.target.value)}
              />
            </div>
          </div>

          <div className="form-group">
            <label>Message Content / Payload</label>
            <textarea
              className="input-textarea"
              required
              value={campTemplate}
              onChange={e => setCampTemplate(e.target.value)}
            />
            <span className="hint">Variable placeholders supported: {"{{subscriber.msisdn}}"}, {"{{device.name}}"}, {"{{device.brand}}"}</span>
          </div>

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 10 }}>
            <button type="button" className="btn" onClick={() => setWizardOpen(false)}>Cancel</button>
            <button type="submit" className="btn pri">Save as Draft</button>
          </div>
        </form>
      </Modal>
    </div>
  );
};
