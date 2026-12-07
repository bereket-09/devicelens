import React, { useState, useEffect } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import { api } from '../../api/client';
import { SettingDefinition, SettingsSection } from '../../types/configuration';
import { PageHeader } from '../../components/layout/PageHeader';
import { Skeleton } from '../../components/common/Skeleton';
import { useToast } from '../../context/ToastContext';

import { DataSourcesTab } from './DataSourcesTab';
import { IdentityTab } from './IdentityTab';
import { DetectionRulesTab } from './DetectionRulesTab';
import { ConnectorsTab } from './ConnectorsTab';
import { UsersRolesTab } from './UsersRolesTab';
import { FlowMap } from '../../components/flow/FlowMap';

export const ConfigureLayout: React.FC = () => {
  const { section = 'sources' } = useParams<{ section?: string }>();
  const navigate = useNavigate();
  const { addToast } = useToast();

  const [sections, setSections] = useState<SettingsSection[]>([]);
  const [settings, setSettings] = useState<SettingDefinition[]>([]);
  const [activeTabId, setActiveTabId] = useState<string>('');
  const [searchQuery, setSearchQuery] = useState('');
  const [pendingChanges, setPendingChanges] = useState<Record<string, unknown>>({});
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    loadSectionsAndSettings(section);
  }, [section]);

  const loadSectionsAndSettings = async (secId: string) => {
    try {
      setLoading(true);
      const [secList, setList] = await Promise.all([
        api.getSettingsSections(),
        api.getSettings(secId)
      ]);
      setSections(secList);
      setSettings(setList);

      const currentSec = secList.find((s: SettingsSection) => s.id === secId);
      if (currentSec && currentSec.tabs.length > 0) {
        setActiveTabId(currentSec.tabs[0].id);
      }
    } finally {
      setLoading(false);
    }
  };

  const currentSection = sections.find(s => s.id === section) || sections[0];

  const handleSettingChange = (key: string, value: unknown) => {
    setPendingChanges(prev => ({
      ...prev,
      [key]: value
    }));
  };

  const handleSavePending = async () => {
    try {
      const updated = await api.updateSettings(pendingChanges);
      setSettings(updated.filter(s => s.section === section));
      setPendingChanges({});
      addToast({
        type: 'success',
        title: 'Settings Saved',
        message: 'Updated settings published to dmc.rules / hot reloaded.'
      });
    } catch {
      addToast({ type: 'error', title: 'Failed to update settings' });
    }
  };

  const handleRevertPending = () => {
    setPendingChanges({});
    addToast({ type: 'info', title: 'Changes Reverted' });
  };

  if (loading || !currentSection) {
    return (
      <div>
        <PageHeader title="Configuration" subtitle="Loading settings registry..." />
        <Skeleton height={200} style={{ marginTop: 20 }} />
      </div>
    );
  }

  const pendingCount = Object.keys(pendingChanges).length;
  const hasRestartSetting = Object.keys(pendingChanges).some(k => {
    const s = settings.find(item => item.key === k);
    return s?.applies === 'restart';
  });

  // Filter settings for current tab and search query
  const displayedSettings = settings.filter(s => {
    const matchesTab = s.tab === activeTabId || !activeTabId;
    const matchesSearch = !searchQuery ||
      s.label.toLowerCase().includes(searchQuery.toLowerCase()) ||
      s.key.toLowerCase().includes(searchQuery.toLowerCase()) ||
      s.help.toLowerCase().includes(searchQuery.toLowerCase());
    return matchesTab && matchesSearch;
  });

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: "Configure" }, { label: currentSection.title }]}
        title={currentSection.title}
        subtitle={currentSection.description}
        badges={
          <>
            <span className="chip ok">
              <i />
              Live Hot Reload
            </span>
            <span className="chip">
              <i />
              Registry Version 1.4
            </span>
          </>
        }
      />

      {/* Section Switcher Navigation */}
      <div style={{ overflowX: 'auto', paddingBottom: 6, marginTop: 14 }}>
        <div className="switch" style={{ width: 'max-content' }}>
          {sections.map(s => (
            <button
              key={s.id}
              className={s.id === section ? 'active' : ''}
              onClick={() => {
                setPendingChanges({});
                navigate(`/configure/${s.id}`);
              }}
            >
              {s.title}
            </button>
          ))}
        </div>
      </div>

      {/* Sub-tabs bar */}
      <div
        className="panel"
        style={{
          padding: '10px 16px',
          marginTop: 14,
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          flexWrap: 'wrap',
          gap: 12
        }}
      >
        <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
          {currentSection.tabs.map(tab => (
            <button
              key={tab.id}
              className={`btn sm ${activeTabId === tab.id ? 'pri' : ''}`}
              onClick={() => setActiveTabId(tab.id)}
            >
              {tab.label}
            </button>
          ))}
        </div>

        <div style={{ maxWidth: 260, width: '100%' }}>
          <input
            className="input-text"
            style={{ height: 28, fontSize: 12 }}
            placeholder="Search within settings..."
            value={searchQuery}
            onChange={e => setSearchQuery(e.target.value)}
          />
        </div>
      </div>

      {/* Pending Changes Save Bar */}
      {pendingCount > 0 && (
        <div
          style={{
            position: 'sticky',
            top: 60,
            zIndex: 40,
            margin: '14px 0',
            padding: '12px 18px',
            borderRadius: 8,
            background: 'var(--s2)',
            border: '1px solid var(--acc2)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            boxShadow: '0 8px 24px rgba(0,0,0,0.3)',
            animation: 'rise 0.2s var(--ease)'
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <span className="mono" style={{ fontWeight: 600, color: 'var(--fg)', fontSize: 13 }}>
              {pendingCount} unsaved {pendingCount === 1 ? 'change' : 'changes'}
            </span>
            <span className={`chip sm ${hasRestartSetting ? 'warn' : 'ok'}`}>
              <i />
              {hasRestartSetting ? 'NEEDS RESTART' : 'APPLIES LIVE'}
            </span>
          </div>

          <div style={{ display: 'flex', gap: 8 }}>
            <button className="btn sm" onClick={handleRevertPending}>
              Discard
            </button>
            <button className="btn pri sm" onClick={handleSavePending}>
              Save &amp; Apply Changes
            </button>
          </div>
        </div>
      )}

      {/* Tab Specific Content */}
      <div className="sec">
        {section === 'sources' && activeTabId === 'collectors' ? (
          <>
            <FlowMap title="Data path" subtitle="From the network links to storage. Moving dots are live records." />
            <DataSourcesTab />
          </>
        ) : section === 'identity' && activeTabId === 'sources' ? (
          <IdentityTab />
        ) : section === 'rules' ? (
          <DetectionRulesTab />
        ) : section === 'connectors' ? (
          <>
            <FlowMap title="Integration map" subtitle="Partners, network links and the services between them. Moving dots are live records." />
            <ConnectorsTab />
          </>
        ) : section === 'users' ? (
          <UsersRolesTab />
        ) : (
          /* Generic Settings Registry Form */
          <div className="panel" style={{ padding: '20px 24px' }}>
            {displayedSettings.length === 0 ? (
              <div style={{ padding: '32px 0', textAlign: 'center', color: 'var(--mut)', fontSize: 13 }}>
                No configurable items matching the selected tab or search query.
              </div>
            ) : (
              <div style={{ display: 'grid', gap: 20 }}>
                {displayedSettings.map(setting => {
                  const effectiveValue = pendingChanges[setting.key] !== undefined
                    ? pendingChanges[setting.key]
                    : setting.currentValue;
                  const isModified = pendingChanges[setting.key] !== undefined;

                  return (
                    <div
                      key={setting.key}
                      style={{
                        paddingBottom: 18,
                        borderBottom: '1px solid var(--line)',
                        display: 'grid',
                        gridTemplateColumns: 'minmax(0, 1.4fr) minmax(200px, 1fr)',
                        gap: 20,
                        alignItems: 'center'
                      }}
                    >
                      <div>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                          <span style={{ fontWeight: 600, fontSize: 13.5, color: 'var(--fg)' }}>
                            {setting.label}
                          </span>
                          <span className={`chip sm ${setting.applies === 'live' ? 'ok' : 'warn'}`}>
                            {setting.applies === 'live' ? 'LIVE' : 'RESTART'}
                          </span>
                          {setting.isLocked && (
                            <span className="chip sm">LOCKED BY STARTUP</span>
                          )}
                        </div>
                        <div style={{ fontSize: 12.5, color: 'var(--mut)', marginTop: 4 }}>
                          {setting.help}
                        </div>
                        <div className="mono" style={{ fontSize: 11, color: 'var(--faint)', marginTop: 4 }}>
                          Key: {setting.key} · Default: {String(setting.defaultValue)} {setting.unit || ''} · Layer: {setting.sourceLayer}
                        </div>
                      </div>

                      <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
                        {setting.type === 'boolean' ? (
                          <label style={{ display: 'flex', alignItems: 'center', gap: 8, cursor: 'pointer' }}>
                            <input
                              type="checkbox"
                              checked={!!effectiveValue}
                              disabled={setting.isLocked}
                              onChange={e => handleSettingChange(setting.key, e.target.checked)}
                            />
                            <span style={{ fontSize: 13 }}>{effectiveValue ? 'Enabled' : 'Disabled'}</span>
                          </label>
                        ) : setting.type === 'number' || setting.type === 'duration' ? (
                          <div style={{ display: 'flex', alignItems: 'center', gap: 8, width: '100%' }}>
                            <input
                              type="number"
                              className="input-text mono"
                              disabled={setting.isLocked}
                              value={String(effectiveValue)}
                              onChange={e => handleSettingChange(setting.key, parseFloat(e.target.value) || 0)}
                            />
                            {setting.unit && (
                              <span style={{ fontSize: 12, color: 'var(--mut)', whiteSpace: 'nowrap' }}>
                                {setting.unit}
                              </span>
                            )}
                          </div>
                        ) : (
                          <input
                            type="text"
                            className="input-text"
                            disabled={setting.isLocked}
                            value={String(effectiveValue)}
                            onChange={e => handleSettingChange(setting.key, e.target.value)}
                          />
                        )}

                        {isModified && (
                          <span className="chip sm acc" title="Modified value pending save">
                            Modified
                          </span>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        )}
      </div>
    </div>
  );
};
