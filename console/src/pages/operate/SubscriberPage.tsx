import type { TimelineItem } from '../../types/contracts';
import React, { useState, useEffect } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import { api } from '../../api/client';
import { SubscriberView, SubscriberActivity, SubscriberRelated } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { IdentityTriplet } from '../../components/subscriber/IdentityTriplet';
import { DeviceStage } from '../../components/subscriber/DeviceStage';
import { NextBestAction } from '../../components/subscriber/NextBestAction';
import { RiskRing } from '../../components/common/RiskRing';
import { Lifeline } from '../../components/subscriber/Lifeline';
import { ActivityBars } from '../../components/subscriber/ActivityBars';
import { RatMixStack } from '../../components/subscriber/RatMixStack';
import { LocationsList } from '../../components/subscriber/LocationsList';
import { Skeleton } from '../../components/common/Skeleton';
import { ConfirmDialog } from '../../components/common/ConfirmDialog';
import { useToast } from '../../context/ToastContext';
import { SubscriberDirectory } from '../../components/subscriber/SubscriberDirectory';

/** "17 Nov, 08:44" (this year) or "3 Mar 2025". */
function when(iso?: string | null): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const sameYear = d.getFullYear() === new Date().getFullYear();
  return sameYear
    ? d.toLocaleString([], { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' })
    : d.toLocaleDateString([], { day: 'numeric', month: 'short', year: 'numeric' });
}

/** "Samsung Samsung Galaxy A34" -> "Samsung Galaxy A34" (brand repeated by the catalog name). */
function oneBrand(name?: string | null): string {
  if (!name) return '';
  const w = name.split(' ');
  return w.length > 1 && w[0].toLowerCase() === w[1].toLowerCase() ? w.slice(1).join(' ') : name;
}

export const SubscriberPage: React.FC = () => {
  const { id } = useParams<{ id?: string }>();
  const navigate = useNavigate();
  const { addToast } = useToast();

  const [subscriberId, setSubscriberId] = useState(id || (api.isMock ? '+999911042117' : ''));
  const [searchInput, setSearchInput] = useState(id || '');
  const [timeline, setTimeline] = useState<TimelineItem[]>([]);
  const [subscriber, setSubscriber] = useState<SubscriberView | null>(null);
  const [activity, setActivity] = useState<SubscriberActivity | null>(null);
  const [related, setRelated] = useState<SubscriberRelated | null>(null);
  const [loading, setLoading] = useState(true);
  const [notFound, setNotFound] = useState<string | null>(null);
  const [showAllSims, setShowAllSims] = useState(false);
  const [showAllDevices, setShowAllDevices] = useState(false);

  // Dialog states
  const [greylistConfirmOpen, setGreylistConfirmOpen] = useState(false);

  useEffect(() => {
    if (id) {
      setSubscriberId(id);
      setSearchInput(id);
    }
  }, [id]);

  useEffect(() => {
    if (subscriberId) loadSubscriber(subscriberId);
    else setLoading(false);
  }, [subscriberId]);

  const loadSubscriber = async (targetId: string) => {
    try {
      setLoading(true);
      setNotFound(null);
      setActivity(null);
      setRelated(null);
      setTimeline([]);
      // all four requests at once; the profile shows as soon as its main block is back and the
      // history panels fill in as they arrive (no request waits for another)
      const actP = api.getActivity(targetId, 30).then(setActivity).catch(() => undefined);
      const relP = api.getRelated(targetId).then(setRelated).catch(() => undefined);
      const tlP = api.getTimeline(targetId).then(setTimeline).catch(() => undefined);
      const sub = await api.getSubscriber(targetId);
      setSubscriber(sub);
      setLoading(false);
      await Promise.all([actP, relP, tlP]);
    } catch (e) {
      setSubscriber(null);
      setNotFound(String((e as Error).message || 'No subscriber matches this identifier'));
      addToast({ type: 'error', title: 'Not found', message: String((e as Error).message || 'No subscriber matches this identifier') });
    } finally {
      setLoading(false);
    }
  };

  const handleSearchSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (searchInput.trim()) {
      navigate(`/operate/subscribers/${encodeURIComponent(searchInput.trim())}`);
    }
  };

  const handleGreylistConfirm = async () => {
    if (!subscriber?.imei) return;
    try {
      if (api.isMock) {
        await api.addEirEntry({ kind: 'IMEI', value: subscriber.imei, list: 'GREY', origin: 'MANUAL', reason: 'Operator quarantine' });
      } else {
        // The server resolves the full IMEI from the IMSI (the screen may show it masked).
        const expires = new Date(Date.now() + 48 * 3600 * 1000).toISOString();
        const r = await fetch(`${import.meta.env.VITE_API_BASE || '/api/v1'}/eir/lists`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${localStorage.getItem('devicelens_token') || ''}` },
          body: JSON.stringify({ kind: 'IMEI', imsi: subscriber.imsi, list: 'GREY', reason: `Operator quarantine for ${subscriber.msisdn || subscriber.imsi}`, expiresAt: expires })
        });
        if (!r.ok) throw new Error((await r.json().catch(() => ({}))).detail || String(r.status));
      }
      addToast({ type: 'success', title: 'Device grey-listed', message: `Current device of ${subscriber.msisdn || subscriber.imsi} is grey-listed for 48 hours.` });
    } catch (e) {
      addToast({ type: 'error', title: 'Failed to update EIR list', message: String((e as Error).message) });
    }
  };

  const handleAddCampaign = async () => {
    navigate(`/engage/segments?brand=${encodeURIComponent(subscriber?.device?.brand || '')}&type=${encodeURIComponent(subscriber?.device?.deviceType || '')}`);
  };

  // No subscriber chosen: the directory (list, filters, search), not an endless skeleton.
  if (!id && !api.isMock) {
    return <SubscriberDirectory />;
  }

  if (!loading && !subscriber) {
    return (
      <div>
        <PageHeader title="Subscribers" subtitle={notFound || 'No subscriber matches this identifier'} />
        <button className="btn" style={{ marginTop: 16 }} onClick={() => navigate('/operate/subscribers')}>Back to all subscribers</button>
      </div>
    );
  }

  if (loading || !subscriber) {
    return (
      <div>
        <PageHeader title="Subscribers" subtitle="Retrieving identity triplet..." />
        <Skeleton height={140} style={{ marginTop: 20 }} />
        <div className="g g-hero" style={{ marginTop: 20 }}>
          <Skeleton height={340} />
          <Skeleton height={340} />
        </div>
      </div>
    );
  }

  return (
    <div className="rise">
      {/* Search Input Bar for fast subscriber hopping */}
      <form onSubmit={handleSearchSubmit} style={{ marginBottom: 16 }}>
        <div style={{ display: 'flex', gap: 10, maxWidth: 540 }}>
          <input
            className="input-text mono"
            placeholder="Search by MSISDN (+999...), IMSI (001...), IMEI, or ICCID..."
            value={searchInput}
            onChange={e => setSearchInput(e.target.value)}
          />
          <button type="submit" className="btn">
            Search
          </button>
        </div>
      </form>

      {/* Page Header */}
      <PageHeader
        breadcrumbs={[{ label: "Subscribers" }, { label: subscriber.tenant }]}
        title={subscriber.msisdn || subscriber.imsi}
        monoTitle={true}
        badges={
          <>
            <span className={`chip ${subscriber.bindingState === 'CONFIRMED' ? 'ok' : 'warn'}`}>
              <i />
              Binding {subscriber.bindingState.toLowerCase()}
            </span>
            <span className="chip">
              <i />
              {subscriber.roaming ? 'Roaming' : 'Home network'}
            </span>
            {subscriber.iot && (<span className="chip warn"><i />IoT SIM</span>)}
            {subscriber.lastRat && (<span className="chip"><i />Last seen on {({ GERAN: '2G', UTRAN: '3G', EUTRAN: '4G', NR: '5G' } as Record<string, string>)[subscriber.lastRat] || subscriber.lastRat}</span>)}
            {subscriber.deviceSince && (<span className="chip acc"><i />Device since {new Date(subscriber.deviceSince).toLocaleDateString()}</span>)}
          </>
        }
        actions={
          <>
            <button className="btn" onClick={() => setGreylistConfirmOpen(true)}>
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8">
                <path d="M12 3l8 4v5c0 4.5-3.4 8.3-8 9-4.6-.7-8-4.5-8-9V7z" />
              </svg>
              Grey-list device
            </button>
            <button className="btn pri" onClick={handleAddCampaign}>
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8">
                <path d="M3 11l16-7v16L3 13z" />
              </svg>
              Build segment from device
            </button>
          </>
        }
      />

      {/* Identity Triplet */}
      <IdentityTriplet subscriber={subscriber} />

      {/* Hero Grid: Current Device Stage + Side Panels (Next Best Action & Risk Ring) */}
      <div className="g g-hero sec" style={{ marginTop: 18 }}>
        <DeviceStage device={subscriber.device} ratMix={subscriber.ratMix30d} deviceSince={subscriber.deviceSince} />

        <div className="g" style={{ alignContent: 'start', gap: 16 }}>
          <NextBestAction recommendation={subscriber.recommendations[0]} />
          <RiskRing
            score={subscriber.risk.score}
            level={subscriber.risk.level}
            signals={subscriber.risk.signals}
          />
        </div>
      </div>

      {/* Lifeline Swimlanes */}
      <div className="sec">
        <div className="sec-h">
          <div>
            <h2>Lifeline</h2>
            <span className="sub">History of the SIM, number, device and network use with observed locations</span>
          </div>
        </div>
        <Lifeline timeline={timeline} related={related} firstSeen={subscriber.firstSeen} imsi={subscriber.imsi} msisdn={subscriber.msisdn} />
      </div>

      {/* Lower 3-column Grid: Activity 30d, RAT Mix 30d, Locations 30d */}
      {activity && (
        <div className="g g-3 sec">
          <ActivityBars days={activity.days} />
          <RatMixStack ratShare={activity.ratShare} activeDays={activity.activeDays} />
          <LocationsList locations={activity.locations} />
        </div>
      )}

      {/* Related Section: Historical Devices & SIMs */}
      {related && (
        <div className="sec">
          <div className="sec-h">
            <div>
              <h2>Related SIMs &amp; Handsets</h2>
              <span className="sub">Baseline relationships established across historical observation windows</span>
            </div>
          </div>

          <div className="g g-2">
            <div className="panel tbl">
              <div style={{ padding: '12px 16px', borderBottom: '1px solid var(--line2)', fontWeight: 600, fontSize: 13 }}>
                SIM Cards Used on This Device ({subscriber.device?.name})
              </div>
              <table className="src-table">
                <thead>
                  <tr>
                    <th>IMSI</th>
                    <th>Last Seen</th>
                    <th>Status</th>
                  </tr>
                </thead>
                <tbody>
                  {(showAllSims ? related.simsOnDevice : related.simsOnDevice.slice(0, 6)).map((sim, i) => (
                    <tr key={i}>
                      <td className="mono">{sim.imsi}</td>
                      <td>{when(sim.lastSeen)}</td>
                      <td>
                        <span className={`chip sm ${sim.isCurrent ? 'ok' : ''}`}>
                          {sim.isCurrent ? 'Active Binding' : 'Historical'}
                        </span>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {related.simsOnDevice.length > 6 && (
                <button className="btn sm" style={{ margin: 10 }} onClick={() => setShowAllSims(v => !v)}>
                  {showAllSims ? 'Show fewer' : `Show all ${related.simsOnDevice.length} SIMs`}
                </button>
              )}
            </div>

            <div className="panel tbl">
              <div style={{ padding: '12px 16px', borderBottom: '1px solid var(--line2)', fontWeight: 600, fontSize: 13 }}>
                Devices Used by This SIM ({subscriber.imsi})
              </div>
              <table className="src-table">
                <thead>
                  <tr>
                    <th>Handset</th>
                    <th>TAC / IMEI</th>
                    <th>Observed Period</th>
                  </tr>
                </thead>
                <tbody>
                  {(showAllDevices ? related.devicesForSim : related.devicesForSim.slice(0, 6)).map((d, i) => (
                    <tr key={i}>
                      <td><b>{oneBrand(d.name)}</b></td>
                      <td className="mono">{d.tac}</td>
                      <td style={{ fontSize: 12, color: 'var(--mut)', whiteSpace: 'nowrap' }}>
                        {when(d.from)} → {d.to ? when(d.to) : <span style={{ color: 'var(--ok)' }}>now</span>}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {related.devicesForSim.length > 6 && (
                <button className="btn sm" style={{ margin: 10 }} onClick={() => setShowAllDevices(v => !v)}>
                  {showAllDevices ? 'Show fewer' : `Show all ${related.devicesForSim.length} handsets`}
                </button>
              )}
            </div>
          </div>
        </div>
      )}

      {/* Grey-list Confirmation Modal */}
      <ConfirmDialog
        open={greylistConfirmOpen}
        onOpenChange={setGreylistConfirmOpen}
        title="Quarantine Device on EIR Grey-list"
        description={`Are you sure you want to add handset IMEI ${subscriber.imei} to the EIR Grey-list? The device will be monitored for 48 hours without dropping existing sessions.`}
        confirmLabel="Apply Greylist Policy"
        confirmDanger={true}
        onConfirm={handleGreylistConfirm}
      />

      
    </div>
  );
};
