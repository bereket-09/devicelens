import React, { useState, useEffect } from 'react';
import { useParams, Link } from 'react-router-dom';
import { api } from '../../api/client';
import { SingleImeiView } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Skeleton } from '../../components/common/Skeleton';

export const SingleImeiPage: React.FC = () => {
  const { imei } = useParams<{ imei?: string }>();
  const [currentImei, setCurrentImei] = useState(imei || '359473194122763');
  const [data, setData] = useState<SingleImeiView | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    if (imei) setCurrentImei(imei);
  }, [imei]);

  useEffect(() => {
    api.getImei(currentImei)
      .then(res => setData(res))
      .finally(() => setLoading(false));
  }, [currentImei]);

  if (loading || !data) {
    return (
      <div>
        <PageHeader title="Handset Investigation" subtitle="Loading IMEI identity..." />
        <Skeleton height={200} style={{ marginTop: 20 }} />
      </div>
    );
  }

  const formatImei = (num: string) => {
    if (num.length >= 14) {
      return `${num.slice(0, 8)} ${num.slice(8, 10)} ${num.slice(10, 14)} ${num.slice(14) || '·'}`;
    }
    return num;
  };

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: "Operate" }, { label: "IMEI Investigation" }]}
        title={formatImei(data.imei)}
        monoTitle={true}
        badges={
          <>
            <span className="chip ok">
              <i />
              Luhn Check Digit Valid
            </span>
            <span className="chip">
              <i />
              TAC {data.device.tac} ({data.device.brand} {data.device.name})
            </span>
            <span className="chip acc">
              <i />
              {data.sims.length} Historical SIMs
            </span>
          </>
        }
        actions={
          <Link to={`/operate/devices/models/${data.device.modelId || data.device.tac}`} className="btn">
            Open Model Specs
          </Link>
        }
      />

      {/* Model Overview Card */}
      <div className="panel sec" style={{ padding: '20px 24px', marginTop: 18 }}>
        <div className="sec-h">
          <div>
            <div className="eyebrow">Catalog Identity</div>
            <h2 style={{ fontSize: 18, marginTop: 4 }}>{data.device.brand} {data.device.name}</h2>
            <div className="sub">{data.device.deviceType} · TAC {data.device.tac}</div>
          </div>
          <div>
            <Link to={`/operate/subscribers/${encodeURIComponent(data.currentSim?.msisdn || data.currentSim?.imsi || '')}`} className="btn pri">
              View Active Subscriber
            </Link>
          </div>
        </div>

        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 16, marginTop: 16, borderTop: '1px solid var(--line)', paddingTop: 14 }}>
          <div>
            <span className="eyebrow">Currently Bound IMSI</span>
            <div className="mono" style={{ fontSize: 15, fontWeight: 600, marginTop: 3 }}>
              {data.currentSim?.imsi || 'None'}
            </div>
          </div>
          <div>
            <span className="eyebrow">Currently Bound MSISDN</span>
            <div className="mono" style={{ fontSize: 15, fontWeight: 600, marginTop: 3 }}>
              {data.currentSim?.msisdn || 'None'}
            </div>
          </div>
          <div>
            <span className="eyebrow">Current Software Version (SVN)</span>
            <div className="mono" style={{ fontSize: 15, fontWeight: 600, marginTop: 3 }}>
              SV {data.softwareVersions[0]?.sv || '01'}
            </div>
          </div>
        </div>
      </div>

      {/* Historical SIMs Table */}
      <div className="sec">
        <div className="sec-h">
          <h2>SIM History on this Handset</h2>
          <span className="sub">Every SIM card observed in this IMEI</span>
        </div>

        <div className="panel tbl">
          <table className="src-table">
            <thead>
              <tr>
                <th>IMSI</th>
                <th>MSISDN</th>
                <th>First Seen</th>
                <th>Last Seen</th>
                <th>Status</th>
              </tr>
            </thead>
            <tbody>
              {data.sims.map((s, i) => (
                <tr key={i}>
                  <td className="mono" style={{ fontWeight: 600 }}>{s.imsi}</td>
                  <td className="mono">{s.msisdn || '—'}</td>
                  <td>{s.from ? new Date(s.from).toLocaleString() : '—'}</td>
                  <td>{s.to ? new Date(s.to).toLocaleString() : 'Present'}</td>
                  <td>
                    <span className={`chip sm ${s.isCurrent ? 'ok' : ''}`}>
                      <i />
                      {s.isCurrent ? 'Current SIM' : 'Historical'}
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      {/* Software Version (SVN) Transitions */}
      <div className="sec">
        <div className="sec-h">
          <h2>Software Version History (IMEISV)</h2>
          <span className="sub">Firmware and baseband updates reported via ADD-Info or Diameter S6a</span>
        </div>

        <div className="panel tbl">
          <table className="src-table">
            <thead>
              <tr>
                <th>Software Version (SV)</th>
                <th>Effective From</th>
                <th>Effective To</th>
                <th>Source Feed</th>
              </tr>
            </thead>
            <tbody>
              {data.softwareVersions.map((sv, i) => (
                <tr key={i}>
                  <td className="mono" style={{ fontWeight: 600 }}>SV {sv.sv}</td>
                  <td>{new Date(sv.from).toLocaleString()}</td>
                  <td>{sv.to ? new Date(sv.to).toLocaleString() : 'Active Version'}</td>
                  <td style={{ color: 'var(--mut)' }}>Diameter S6a Terminal-Information</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
};
