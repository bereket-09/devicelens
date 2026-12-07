import React, { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { api } from '../../api/client';
import { PageHeader } from '../../components/layout/PageHeader';
import { useToast } from '../../context/ToastContext';

export const SetupWizardPage: React.FC = () => {
  const navigate = useNavigate();
  const { addToast } = useToast();
  const [step, setStep] = useState(1);

  // Form states
  const [orgName, setOrgName] = useState(api.isMock ? 'Northwind Mobile' : '');
  const [tenantName, setTenantName] = useState(api.isMock ? 'Addis Core MNO' : '');
  const [edition, setEdition] = useState<'MNO' | 'MVNO' | 'AGGREGATOR'>('MNO');
  const [firstSource, setFirstSource] = useState('DIAMETER_S6A');
  const [identityMinimum, setIdentityMinimum] = useState('TWO_WAY');
  const [privacyMasking, setPrivacyMasking] = useState(true);
  const [adminUsername, setAdminUsername] = useState(api.isMock ? 'admin' : '');

  const handleFinish = () => {
    if (!api.isMock) {
      addToast({
        type: 'info',
        title: 'Setup is not applied from the console',
        message: 'First-run provisioning is not available through the Control Center API yet; nothing was saved.'
      });
      navigate('/operate/overview');
      return;
    }
    addToast({
      type: 'success',
      title: 'First-Run Setup Completed',
      message: `${orgName} initialized successfully in ${edition} edition.`
    });
    navigate('/operate/overview');
  };

  return (
    <div className="rise" style={{ maxWidth: 760, margin: '0 auto' }}>
      <PageHeader
        breadcrumbs={[{ label: "System" }, { label: "Setup wizard" }]}
        title="DeviceLens DMC First-Run Setup"
        subtitle="Initial cluster onboarding: organization identity, data sources, identity minimums and security defaults"
      />

      <div className="panel sec" style={{ padding: '28px 32px', marginTop: 18 }}>
        {/* Step indicator */}
        <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 28, position: 'relative' }}>
          <div style={{ position: 'absolute', top: 12, left: 10, right: 10, height: 2, background: 'var(--line2)', zIndex: 1 }} />
          {[1, 2, 3, 4, 5, 6].map(s => (
            <div
              key={s}
              style={{
                position: 'relative',
                zIndex: 2,
                display: 'flex',
                flexDirection: 'column',
                alignItems: 'center',
                gap: 6
              }}
            >
              <div
                style={{
                  width: 26,
                  height: 26,
                  borderRadius: '50%',
                  background: step >= s ? 'var(--acc)' : 'var(--s2)',
                  color: step >= s ? 'var(--accink)' : 'var(--mut)',
                  display: 'grid',
                  placeItems: 'center',
                  fontSize: 12,
                  fontWeight: 600,
                  border: '2px solid var(--s1)'
                }}
              >
                {s}
              </div>
              <span style={{ fontSize: 11, color: step === s ? 'var(--fg)' : 'var(--faint)' }}>
                {s === 1 ? 'Org' : s === 2 ? 'Edition' : s === 3 ? 'Source' : s === 4 ? 'Identity' : s === 5 ? 'Privacy' : 'Start'}
              </span>
            </div>
          ))}
        </div>

        {/* Step 1: Organisation & Tenant */}
        {step === 1 && (
          <div style={{ display: 'grid', gap: 16 }}>
            <h3 style={{ margin: 0, textTransform: 'none', fontSize: 16, color: 'var(--fg)' }}>
              1. Organization &amp; Primary Tenant
            </h3>
            <div className="form-group">
              <label>Telecommunications Operator Name</label>
              <input
                className="input-text"
                value={orgName}
                onChange={e => setOrgName(e.target.value)}
              />
            </div>
            <div className="form-group">
              <label>First Tenant Partition Identifier</label>
              <input
                className="input-text"
                value={tenantName}
                onChange={e => setTenantName(e.target.value)}
              />
            </div>
          </div>
        )}

        {/* Step 2: Edition */}
        {step === 2 && (
          <div style={{ display: 'grid', gap: 16 }}>
            <h3 style={{ margin: 0, textTransform: 'none', fontSize: 16, color: 'var(--fg)' }}>
              2. Operating Edition
            </h3>
            <div style={{ display: 'grid', gap: 10 }}>
              {[
                { id: 'MNO', title: 'Mobile Network Operator (MNO)', desc: 'Full Diameter S6a/S13 and SS7 MAP core integration, local EIR Gateway enforcement.' },
                { id: 'MVNO', title: 'Mobile Virtual Network Operator (MVNO)', desc: 'Passive identity mirror via host MNO Diameter links and BSS provisioning sync.' },
                { id: 'AGGREGATOR', title: 'SMS / API Aggregator', desc: 'Lightweight handset intelligence and CAMARA SIM-swap connector gateway.' }
              ].map(item => (
                <label
                  key={item.id}
                  style={{
                    display: 'flex',
                    alignItems: 'flex-start',
                    gap: 12,
                    padding: '12px 16px',
                    borderRadius: 8,
                    background: edition === item.id ? 'var(--s2)' : 'transparent',
                    border: `1px solid ${edition === item.id ? 'var(--acc2)' : 'var(--line)'}`,
                    cursor: 'pointer'
                  }}
                >
                  <input
                    type="radio"
                    name="edition"
                    checked={edition === item.id}
                    onChange={() => setEdition(item.id as 'MNO' | 'MVNO' | 'AGGREGATOR')}
                    style={{ marginTop: 3 }}
                  />
                  <div>
                    <b style={{ color: 'var(--fg)', fontSize: 13.5 }}>{item.title}</b>
                    <div style={{ color: 'var(--mut)', fontSize: 12, marginTop: 2 }}>{item.desc}</div>
                  </div>
                </label>
              ))}
            </div>
          </div>
        )}

        {/* Step 3: First Data Source */}
        {step === 3 && (
          <div style={{ display: 'grid', gap: 16 }}>
            <h3 style={{ margin: 0, textTransform: 'none', fontSize: 16, color: 'var(--fg)' }}>
              3. First Core Signalling Data Source
            </h3>
            <div className="form-group">
              <label>Select Ingestion Adapter</label>
              <select
                className="input-select"
                value={firstSource}
                onChange={e => setFirstSource(e.target.value)}
              >
                <option value="DIAMETER_S6A">Diameter S6a / S13 Mirror (Port 3868)</option>
                <option value="SS7_MAP">SS7 MAP Mirror via M3UA / SIGTRAN (Port 2905)</option>
                <option value="OCS_FEED">Diameter Gy / OCS Feed</option>
              </select>
            </div>
            <div style={{ background: 'var(--s2)', padding: '12px 16px', borderRadius: 8, fontSize: 12.5, color: 'var(--mut)' }}>
              You will be able to add secondary collectors and file feeds at any time in Configure → Data sources.
            </div>
          </div>
        )}

        {/* Step 4: Identity Minimum */}
        {step === 4 && (
          <div style={{ display: 'grid', gap: 16 }}>
            <h3 style={{ margin: 0, textTransform: 'none', fontSize: 16, color: 'var(--fg)' }}>
              4. Identity Binding Minimum Agreement
            </h3>
            <div className="form-group">
              <label>Resolution Rule</label>
              <select
                className="input-select"
                value={identityMinimum}
                onChange={e => setIdentityMinimum(e.target.value)}
              >
                <option value="TWO_WAY">Two-Way Signalling Mirror (S6a + Gy agreement)</option>
                <option value="PROVISIONING_SYNC">Provisioning Feed Authoritative (CRM overrides all)</option>
                <option value="SINGLE_SOURCE">Single Authoritative Source (Highest Confidence)</option>
              </select>
            </div>
          </div>
        )}

        {/* Step 5: Privacy Defaults */}
        {step === 5 && (
          <div style={{ display: 'grid', gap: 16 }}>
            <h3 style={{ margin: 0, textTransform: 'none', fontSize: 16, color: 'var(--fg)' }}>
              5. Privacy &amp; Operator Access Defaults
            </h3>
            <label style={{ display: 'flex', alignItems: 'center', gap: 10, cursor: 'pointer' }}>
              <input
                type="checkbox"
                checked={privacyMasking}
                onChange={e => setPrivacyMasking(e.target.checked)}
              />
              <span style={{ fontSize: 13, color: 'var(--fg)' }}>
                Enforce middle-digit IMEI &amp; IMSI masking for general operator viewers
              </span>
            </label>
            <div className="form-group">
              <label>Default Admin Operator Account</label>
              <input
                className="input-text"
                value={adminUsername}
                onChange={e => setAdminUsername(e.target.value)}
              />
            </div>
          </div>
        )}

        {/* Step 6: Summary & Launch */}
        {step === 6 && (
          <div style={{ display: 'grid', gap: 16 }}>
            <h3 style={{ margin: 0, textTransform: 'none', fontSize: 16, color: 'var(--fg)' }}>
              6. Configuration Summary
            </h3>
            <div style={{ background: 'var(--s2)', padding: '16px 20px', borderRadius: 8, display: 'grid', gap: 10, fontSize: 13 }}>
              <div><b>Operator:</b> {orgName} ({edition} Edition)</div>
              <div><b>First Tenant:</b> {tenantName}</div>
              <div><b>Primary Ingestion Link:</b> {firstSource}</div>
              <div><b>Identity Policy:</b> {identityMinimum}</div>
              <div><b>Privacy Masking:</b> {privacyMasking ? 'Active' : 'Disabled'}</div>
              <div><b>Initial Admin:</b> {adminUsername}</div>
            </div>
          </div>
        )}

        {/* Navigation buttons */}
        <div style={{ display: 'flex', justifyContent: 'space-between', marginTop: 24, borderTop: '1px solid var(--line)', paddingTop: 18 }}>
          <button
            className="btn"
            disabled={step === 1}
            onClick={() => setStep(s => Math.max(1, s - 1))}
          >
            Previous
          </button>

          {step < 6 ? (
            <button
              className="btn pri"
              onClick={() => setStep(s => Math.min(6, s + 1))}
            >
              Continue
            </button>
          ) : (
            <button
              className="btn pri"
              onClick={handleFinish}
            >
              Initialize DeviceLens DMC
            </button>
          )}
        </div>
      </div>
    </div>
  );
};
