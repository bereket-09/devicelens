import React, { useState, useEffect } from 'react';
import { api } from '../../api/client';
import { DeviceSettingsProfile } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Modal } from '../../components/common/Modal';
import { useToast } from '../../context/ToastContext';

export const DeviceProfilesPage: React.FC = () => {
  const { addToast } = useToast();
  const [profiles, setProfiles] = useState<DeviceSettingsProfile[]>([]);
  const [loading, setLoading] = useState(true);
  const [testPushOpen, setTestPushOpen] = useState(false);
  const [testMsisdn, setTestMsisdn] = useState(api.isMock ? '+999 911 042 117' : '');
  const [selectedProfile, setSelectedProfile] = useState<DeviceSettingsProfile | null>(null);

  useEffect(() => {
    api.getDeviceSettingsProfiles()
      .then(res => setProfiles(res))
      .finally(() => setLoading(false));
  }, []);

  const handleTestPushSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    setTestPushOpen(false);
    addToast({
      type: 'success',
      title: 'OTA Settings Dispatched',
      message: `Binary OMA-CP WAP-push SMS sent to ${testMsisdn} via port 2948.`
    });
  };

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: "Engage" }, { label: "Device settings" }]}
        title="Device Settings Profiles (OMA-CP)"
        subtitle="APN, MMS and IMS configuration profiles delivered over-the-air via binary WAP-push SMS"
        badges={
          <>
            <span className="chip ok">
              <i />
              OMA-CP Compliant
            </span>
            <span className="chip">
              <i />
              {profiles.length} Defined Profiles
            </span>
          </>
        }
      />

      {/* Profiles Grid */}
      <div className="sec">
        <div className="g g-2" style={{ marginTop: 18 }}>
          {profiles.map(p => (
            <div key={p.id} className="panel" style={{ padding: '20px 24px' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start' }}>
                <div>
                  <h3 style={{ fontSize: 16, margin: 0, color: 'var(--fg)', textTransform: 'none' }}>
                    {p.name}
                  </h3>
                  <div className="mono" style={{ fontSize: 13, color: 'var(--acc2)', marginTop: 4 }}>
                    APN: {p.apn}
                  </div>
                </div>
                {p.defaultForNewDevices && (
                  <span className="chip sm ok">Default for New Devices</span>
                )}
              </div>

              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, 1fr)', gap: 12, margin: '16px 0', borderTop: '1px solid var(--line)', paddingTop: 14 }}>
                <div>
                  <span className="eyebrow">Authentication</span>
                  <div style={{ fontSize: 13, marginTop: 2 }}>{p.authType}</div>
                </div>
                <div>
                  <span className="eyebrow">Security PIN</span>
                  <div style={{ fontSize: 13, marginTop: 2 }}>{p.pinType}</div>
                </div>
                <div>
                  <span className="eyebrow">MMSC Gateway</span>
                  <div style={{ fontSize: 12, marginTop: 2, color: 'var(--fg2)', wordBreak: 'break-all' }}>
                    {p.mmscUrl || 'None (Data only)'}
                  </div>
                </div>
                <div>
                  <span className="eyebrow">Last Updated</span>
                  <div style={{ fontSize: 12, marginTop: 2, color: 'var(--mut)' }}>
                    {new Date(p.updatedAt).toLocaleDateString()}
                  </div>
                </div>
              </div>

              {/* WBXML Hex Preview Box */}
              {api.isMock && (<>
              <div style={{ background: 'var(--s2)', padding: '10px 12px', borderRadius: 7, border: '1px solid var(--line2)', marginBottom: 14 }}>
                <span className="eyebrow" style={{ fontSize: 9.5 }}>WBXML OMA-CP Binary PDU Header</span>
                <div className="mono" style={{ fontSize: 11, color: 'var(--mut)', marginTop: 2 }}>
                  01 06 2F 1F 2D ... UDH Port 2948 · WSP 0x02 Push
                </div>
              </div>

              <div style={{ display: 'flex', gap: 8 }}>
                <button
                  className="btn pri sm"
                  style={{ flex: 1 }}
                  onClick={() => {
                    setSelectedProfile(p);
                    setTestPushOpen(true);
                  }}
                >
                  Send Test Push
                </button>
                <button
                  className="btn sm"
                  onClick={() => addToast({ type: 'info', title: 'Editing Profile', message: 'Profile editing dialog opened.' })}
                >
                  Edit Profile
                </button>
              </div>
              </>)}
            </div>
          ))}
        </div>
      </div>

      {/* Test Push Dialog */}
      <Modal
        open={testPushOpen}
        onOpenChange={setTestPushOpen}
        title="Send Test OTA Settings Push"
        description={`Dispatch binary OMA Client Provisioning SMS for profile "${selectedProfile?.name}".`}
        maxWidth={460}
      >
        <form onSubmit={handleTestPushSubmit} style={{ display: 'grid', gap: 14 }}>
          <div className="form-group">
            <label>Recipient MSISDN</label>
            <input
              className="input-text mono"
              required
              placeholder="Subscriber MSISDN"
              value={testMsisdn}
              onChange={e => setTestMsisdn(e.target.value)}
            />
          </div>

          <div className="form-group">
            <label>Authentication Protocol</label>
            <div style={{ fontSize: 12, color: 'var(--mut)', padding: '6px 0' }}>
              Using NETWORK_PIN (generated securely from IMSI).
            </div>
          </div>

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 10 }}>
            <button type="button" className="btn" onClick={() => setTestPushOpen(false)}>Cancel</button>
            <button type="submit" className="btn pri">Dispatch Push</button>
          </div>
        </form>
      </Modal>
    </div>
  );
};
