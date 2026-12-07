import React from 'react';
import { SubscriberView } from '../../types/contracts';

interface IdentityTripletProps {
  subscriber: SubscriberView;
}

export const IdentityTriplet: React.FC<IdentityTripletProps> = ({ subscriber }) => {
  const formatImsi = (imsi: string) => {
    if (imsi.length >= 14) {
      return `${imsi.slice(0, 3)} ${imsi.slice(3, 5)} ${imsi.slice(5)}`;
    }
    return imsi;
  };

  const formatMsisdn = (msisdn?: string) => {
    if (!msisdn) return 'No number bound';
    if (msisdn.startsWith('+999') && msisdn.length === 13) {
      return `+999 ${msisdn.slice(4, 6)} ${msisdn.slice(6, 9)} ${msisdn.slice(9)}`;
    }
    return msisdn;
  };

  const formatImei = (imei?: string) => {
    if (!imei) return 'No device recorded';
    if (imei.length >= 14) {
      return `${imei.slice(0, 8)} ${imei.slice(8, 10)} ${imei.slice(10, 14)} ${imei.slice(14) || '·'}`;
    }
    return imei;
  };

  return (
    <div
      className="panel"
      style={{
        display: 'grid',
        gridTemplateColumns: 'repeat(auto-fit, minmax(240px, 1fr))',
        position: 'relative',
        marginTop: 20
      }}
      aria-label="Identity triplet"
    >
      {/* Node 1: SIM · IMSI */}
      <div style={{ position: 'relative', padding: '16px 20px', borderRight: '1px solid var(--line)' }}>
        <div style={{
          width: 32,
          height: 32,
          borderRadius: 8,
          display: 'grid',
          placeItems: 'center',
          background: 'var(--s2)',
          border: '1px solid var(--line)',
          marginBottom: 10
        }}>
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="var(--fg2)" strokeWidth="1.8">
            <path d="M7 3h7l4 4v14H7z" />
            <rect x="9.5" y="11" width="5" height="5" rx="1" />
          </svg>
        </div>
        <div className="eyebrow" style={{ fontSize: 10 }}>SIM · IMSI</div>
        <div className="mono" style={{ fontSize: 16, fontWeight: 600, marginTop: 3 }}>
          {formatImsi(subscriber.imsi)}
        </div>
        <div style={{ marginTop: 8, color: 'var(--mut)', fontSize: 12, display: 'flex', flexDirection: 'column', gap: 2 }}>
          <span>ICCID {subscriber.iccid || 'Not reported'}</span>
          <span>Since {new Date(subscriber.firstSeen).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' })} · provisioning</span>
        </div>

        {/* Checkmark link connector */}
        <span
          style={{
            position: 'absolute',
            top: 28,
            right: -10,
            width: 20,
            height: 20,
            borderRadius: '50%',
            background: 'var(--s1)',
            border: '1px solid var(--line2)',
            display: 'grid',
            placeItems: 'center',
            zIndex: 2
          }}
          aria-hidden="true"
        >
          <svg width="10" height="10" viewBox="0 0 12 12" fill="none" stroke="var(--ok)" strokeWidth="2.2">
            <path d="M2.5 6.3 5 8.6 9.5 3.6" />
          </svg>
        </span>
      </div>

      {/* Node 2: Number · MSISDN */}
      <div style={{ position: 'relative', padding: '16px 20px', borderRight: '1px solid var(--line)' }}>
        <div style={{
          width: 32,
          height: 32,
          borderRadius: 8,
          display: 'grid',
          placeItems: 'center',
          background: 'var(--s2)',
          border: '1px solid var(--line)',
          marginBottom: 10
        }}>
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="var(--fg2)" strokeWidth="1.8">
            <path d="M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2z" />
          </svg>
        </div>
        <div className="eyebrow" style={{ fontSize: 10 }}>Number · MSISDN</div>
        <div className="mono" style={{ fontSize: 16, fontWeight: 600, marginTop: 3 }}>
          {formatMsisdn(subscriber.msisdn)}
        </div>
        <div style={{ marginTop: 8, color: 'var(--mut)', fontSize: 12, display: 'flex', flexDirection: 'column', gap: 2 }}>
          <span>Binding {subscriber.bindingState.toLowerCase()}</span>
          <span>Confidence {Math.round(subscriber.bindingConfidence * 100)}% · {subscriber.bindingSources.length} sources agree</span>
        </div>

        {/* Checkmark link connector */}
        <span
          style={{
            position: 'absolute',
            top: 28,
            right: -10,
            width: 20,
            height: 20,
            borderRadius: '50%',
            background: 'var(--s1)',
            border: '1px solid var(--line2)',
            display: 'grid',
            placeItems: 'center',
            zIndex: 2
          }}
          aria-hidden="true"
        >
          <svg width="10" height="10" viewBox="0 0 12 12" fill="none" stroke="var(--ok)" strokeWidth="2.2">
            <path d="M2.5 6.3 5 8.6 9.5 3.6" />
          </svg>
        </span>
      </div>

      {/* Node 3: Device · IMEI */}
      <div style={{ position: 'relative', padding: '16px 20px' }}>
        <div style={{
          width: 32,
          height: 32,
          borderRadius: 8,
          display: 'grid',
          placeItems: 'center',
          background: 'var(--s2)',
          border: '1px solid var(--line)',
          marginBottom: 10
        }}>
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="var(--fg2)" strokeWidth="1.8">
            <rect x="7" y="2.5" width="10" height="19" rx="2.5" />
            <path d="M11 18.5h2" />
          </svg>
        </div>
        <div className="eyebrow" style={{ fontSize: 10 }}>Device · IMEI</div>
        <div className="mono" style={{ fontSize: 16, fontWeight: 600, marginTop: 3 }}>
          {formatImei(subscriber.imei)}
        </div>
        <div style={{ marginTop: 8, color: 'var(--mut)', fontSize: 12, display: 'flex', flexDirection: 'column', gap: 2 }}>
          <span>{subscriber.device ? `${subscriber.device.name} · TAC ${subscriber.device.tac}` : 'Unknown Model'}</span>
          <span>Since {subscriber.deviceSince ? new Date(subscriber.deviceSince).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : 'recently'} · {subscriber.lastSource?.adapter || 'Diameter S6a'}</span>
        </div>
      </div>
    </div>
  );
};
