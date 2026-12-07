import React, { useState, useEffect } from 'react';
import { useParams, Link } from 'react-router-dom';
import { api } from '../../api/client';
import { Campaign, CampaignDelivery, PagedList } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Skeleton } from '../../components/common/Skeleton';
import { useToast } from '../../context/ToastContext';
import { useAuth } from '../../context/AuthContext';
import { Pager } from '../../components/common/Pager';

type Action = 'submit' | 'approve' | 'start' | 'pause' | 'stop';
const ACTIONS: { key: Action; label: string; cls: string; done: string }[] = [
  { key: 'submit', label: 'Submit for approval', cls: 'btn pri', done: 'Sent for approval. A second person must approve it before it can start.' },
  { key: 'approve', label: 'Approve', cls: 'btn pri', done: 'Approved. It can now be started.' },
  { key: 'start', label: 'Start sending', cls: 'btn pri', done: 'Sending has started.' },
  { key: 'pause', label: 'Pause', cls: 'btn', done: 'Paused. No new messages go out until you resume.' },
  { key: 'stop', label: 'Stop for good', cls: 'btn danger', done: 'Stopped. This cannot be resumed.' }
];

export const CampaignDetailPage: React.FC = () => {
  const { id } = useParams<{ id: string }>();
  const { addToast } = useToast();
  const { user } = useAuth();
  const [busy, setBusy] = useState<Action | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [confirmStop, setConfirmStop] = useState(false);
  const [segmentName, setSegmentName] = useState('');
  const [page, setPage] = useState(1);

  const [campaign, setCampaign] = useState<Campaign | null>(null);
  const [deliveries, setDeliveries] = useState<PagedList<CampaignDelivery>>({ items: [], total: 0, page: 1, size: 15 });
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    if (id) {
      loadCampaign(id);
    }
  }, [id]);

  const loadCampaign = async (campId: string) => {
    try {
      setLoading(true);
      setError(null);
      const [cRes, dRes] = await Promise.all([
        api.getCampaign(campId),
        api.getCampaignDeliveries(campId, 1)
      ]);
      setCampaign(cRes);
      setDeliveries(dRes);
      setPage(1);
      if (cRes.segmentId && !cRes.segmentName) {
        api.getSegments().then((all) => setSegmentName(all.find((x) => x.id === cRes.segmentId)?.name || '')).catch(() => undefined);
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not load the campaign');
    } finally {
      setLoading(false);
    }
  };

  const loadPage = async (p: number) => {
    if (!campaign) return;
    setPage(p);
    setDeliveries(await api.getCampaignDeliveries(campaign.id, p));
  };

  const handleAction = async (action: Action) => {
    if (!campaign) return;
    if (action === 'stop' && !confirmStop) { setConfirmStop(true); return; }
    setConfirmStop(false);
    setBusy(action);
    try {
      const updated = await api.campaignAction(campaign.id, action);
      setCampaign(updated);
      addToast({ type: 'success', title: `Campaign ${updated.status.toLowerCase().replace('_', ' ')}`, message: ACTIONS.find((a) => a.key === action)?.done });
    } catch (e) {
      addToast({ type: 'error', title: 'Action not done', message: e instanceof Error ? e.message : String(e) });
    } finally {
      setBusy(null);
    }
  };

  if (error) {
    return (
      <div>
        <PageHeader title="Campaign" subtitle="This campaign could not be loaded." />
        <div className="panel" style={{ padding: 20, marginTop: 16 }}>
          <p style={{ margin: '0 0 12px' }}>{error}</p>
          <button className="btn" onClick={() => id && loadCampaign(id)}>Try again</button>{' '}
          <Link className="btn" to="/engage/campaigns">Back to campaigns</Link>
        </div>
      </div>
    );
  }

  if (loading || !campaign) {
    return (
      <div>
        <PageHeader title="Campaign Details" subtitle="Loading campaign funnel..." />
        <Skeleton height={200} style={{ marginTop: 20 }} />
      </div>
    );
  }

  const targeted = campaign.stats.targeted;
  const sent = campaign.stats.sent;
  const delivered = campaign.stats.delivered;
  const failed = campaign.stats.failed;

  const pct = (n: number) => (targeted > 0 ? Math.round((n / targeted) * 100) : 0);
  const sentPct = pct(sent);
  const deliveredPct = pct(delivered);
  const failedPct = pct(failed);
  const links = campaign.links || {};
  const allowed = ACTIONS.filter((a) => links[a.key]);
  const ownDraftAwaiting = campaign.status === 'PENDING_APPROVAL' && !links.approve;
  const cohort = campaign.segmentName || segmentName;

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: "Engage" }, { label: "Campaigns" }, { label: campaign.name }]}
        title={campaign.name}
        badges={
          <>
            <span className={`chip ${campaign.status === 'ACTIVE' ? 'ok' : 'acc'}`}>
              <i />
              Status: {campaign.status}
            </span>
            <span className="chip">
              <i />
              Channel: {campaign.channel}
            </span>
            <span className="chip">
              <i />
              Audience: {cohort ? <Link to="/engage/segments">{cohort}</Link> : '—'}
            </span>
          </>
        }
        actions={
          <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap', justifyContent: 'flex-end' }}>
            {ownDraftAwaiting && (
              <span style={{ fontSize: 12.5, color: 'var(--mut)' }}>
                {campaign.createdBy && campaign.createdBy === user?.username
                  ? 'Waiting for someone else to approve (you created it).'
                  : 'Waiting for approval by an admin.'}
              </span>
            )}
            {campaign.status === 'COMPLETED' && <span style={{ fontSize: 12.5, color: 'var(--mut)' }}>Finished. No further actions.</span>}
            {confirmStop && (
              <>
                <span style={{ fontSize: 12.5, color: 'var(--bad)' }}>Stop for good? It cannot be resumed.</span>
                <button className="btn" onClick={() => setConfirmStop(false)}>Keep it</button>
              </>
            )}
            {allowed.map((a) => (
              <button key={a.key} className={a.cls} disabled={busy !== null} onClick={() => handleAction(a.key)}>
                {busy === a.key ? 'Working…' : confirmStop && a.key === 'stop' ? 'Yes, stop' : a.label}
              </button>
            ))}
          </div>
        }
      />

      {/* Funnel Visualization */}
      <div className="sec">
        <div className="sec-h">
          <div>
            <h2>Delivery Funnel &amp; Conversion</h2>
            <span className="sub">Target audience size, outbound submissions, delivery receipts and suppressor drops</span>
          </div>
        </div>

        <div className="g g-4">
          <div className="panel" style={{ padding: '16px 20px', borderLeft: '4px solid var(--acc)' }}>
            <div className="eyebrow">1. Targeted Base</div>
            <div className="mono" style={{ fontSize: 26, fontWeight: 700, margin: '6px 0 2px' }}>
              {targeted.toLocaleString()}
            </div>
            <div style={{ fontSize: 12, color: 'var(--mut)' }}>{targeted > 0 ? 'people in the audience' : campaign.status === 'DRAFT' ? 'counted when it starts' : 'nobody matched'}</div>
          </div>

          <div className="panel" style={{ padding: '16px 20px', borderLeft: '4px solid var(--acc2)' }}>
            <div className="eyebrow">2. Dispatched via SMSC</div>
            <div className="mono" style={{ fontSize: 26, fontWeight: 700, margin: '6px 0 2px' }}>
              {sent.toLocaleString()}
            </div>
            <div style={{ fontSize: 12, color: 'var(--mut)' }}>{sentPct}% dispatched</div>
          </div>

          <div className="panel" style={{ padding: '16px 20px', borderLeft: '4px solid var(--ok)' }}>
            <div className="eyebrow">3. Confirmed Delivered</div>
            <div className="mono" style={{ fontSize: 26, fontWeight: 700, margin: '6px 0 2px', color: 'var(--ok)' }}>
              {delivered.toLocaleString()}
            </div>
            <div style={{ fontSize: 12, color: 'var(--ok)' }}>{deliveredPct}% DLR receipt</div>
          </div>

          <div className="panel" style={{ padding: '16px 20px', borderLeft: '4px solid var(--bad)' }}>
            <div className="eyebrow">4. Failed / Suppressed</div>
            <div className="mono" style={{ fontSize: 26, fontWeight: 700, margin: '6px 0 2px', color: 'var(--bad)' }}>
              {failed.toLocaleString()}
            </div>
            <div style={{ fontSize: 12, color: 'var(--bad)' }}>{failedPct}% DND / Unreachable</div>
          </div>
        </div>
      </div>

      {/* Campaign Details & Message Template Card */}
      <div className="panel sec" style={{ padding: '20px 24px' }}>
        <h3 style={{ margin: '0 0 12px' }}>Configuration Summary</h3>
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 16 }}>
          <div>
            <span className="eyebrow">Throughput Limit</span>
            <div className="mono" style={{ fontSize: 15, fontWeight: 600, marginTop: 2 }}>
              {campaign.rateLimitPerSec} messages / sec
            </div>
          </div>
          <div>
            <span className="eyebrow">Quiet Hours Gate</span>
            <div style={{ fontSize: 13, marginTop: 2 }}>
              {campaign.quietHours.enabled ? `${campaign.quietHours.start} – ${campaign.quietHours.end} (Strictly Enforced)` : 'Disabled (24h Send)'}
            </div>
          </div>
          <div>
            <span className="eyebrow">Creation Date</span>
            <div style={{ fontSize: 13, marginTop: 2 }}>
              {new Date(campaign.createdAt).toLocaleString()}
            </div>
          </div>
        </div>

        <div style={{ marginTop: 18, borderTop: '1px solid var(--line)', paddingTop: 14 }}>
          <span className="eyebrow">Message Body</span>
          <div style={{ background: 'var(--s2)', padding: '12px 16px', borderRadius: 8, marginTop: 6, fontSize: 13.5, color: 'var(--fg)' }}>
            {campaign.messageTemplate}
          </div>
        </div>
      </div>

      {/* Deliveries Table */}
      <div className="sec">
        <div className="sec-h">
          <div>
            <h2>Individual Deliveries Log</h2>
            <span className="sub">SMPP submit_sm results and delivery receipts</span>
          </div>
        </div>

        <div className="panel tbl">
          <table className="src-table">
            <thead>
              <tr>
                <th style={{ width: '22%' }}>Recipient MSISDN</th>
                <th style={{ width: '16%' }}>Delivery Status</th>
                <th style={{ width: '38%' }}>Status Reason</th>
                <th style={{ width: '24%' }}>Timestamp</th>
              </tr>
            </thead>
            <tbody>
              {deliveries.items.length === 0 && (
                <tr><td colSpan={4} style={{ padding: 28, textAlign: 'center', color: 'var(--mut)' }}>
                  {campaign.status === 'DRAFT' || campaign.status === 'PENDING_APPROVAL' || campaign.status === 'APPROVED'
                    ? 'No messages yet. Deliveries appear here once the campaign starts sending.'
                    : 'No deliveries recorded for this campaign.'}
                </td></tr>
              )}
              {deliveries.items.map(d => (
                <tr key={d.id}>
                  <td className="mono" style={{ fontWeight: 600 }}>{d.msisdn}</td>
                  <td>
                    <span className={`chip sm ${d.status === 'DELIVERED' ? 'ok' : d.status === 'SENT' ? 'acc' : 'bad'}`}>
                      <i />
                      {d.status}
                    </span>
                  </td>
                  <td style={{ fontSize: 12.5, color: 'var(--fg2)' }}>{d.reason || 'Delivered successfully'}</td>
                  <td style={{ fontSize: 12, color: 'var(--mut)' }}>{d.at ? new Date(d.at).toLocaleString() : '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {deliveries.total > deliveries.size && (
          <Pager page={page - 1} size={deliveries.size} total={deliveries.total} onPage={(p) => loadPage(p + 1)} />
        )}
      </div>
    </div>
  );
};
