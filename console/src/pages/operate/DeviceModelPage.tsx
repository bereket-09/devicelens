import React, { useState, useEffect } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import { api } from '../../api/client';
import { ModelView } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { CapabilityMatrix } from '../../components/device/CapabilityMatrix';
import { BandChart } from '../../components/device/BandChart';
import { SpecSheet } from '../../components/device/SpecSheet';
import { SourcesTable } from '../../components/device/SourcesTable';
import { Sparkline } from '../../components/device/Sparkline';
import { Skeleton } from '../../components/common/Skeleton';
import { useToast } from '../../context/ToastContext';

export const DeviceModelPage: React.FC = () => {
  const { modelId } = useParams<{ modelId?: string }>();
  const navigate = useNavigate();
  const { addToast } = useToast();

  const [currentId, setCurrentId] = useState(modelId || (api.isMock ? 'samsung-galaxy-a34-5g' : ''));
  const [model, setModel] = useState<ModelView | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');

  useEffect(() => {
    if (modelId) {
      setCurrentId(modelId);
    }
  }, [modelId]);

  useEffect(() => {
    loadModel(currentId);
  }, [currentId]);

  const loadModel = async (id: string) => {
    if (!id) {
      setModel(null);
      setError('Select a device model from the catalog.');
      setLoading(false);
      return;
    }
    try {
      setLoading(true);
      setError('');
      let data: ModelView;
      try {
        data = await api.getModel(id);
      } catch (e) {
        // The id may be a TAC rather than a model id
        if (api.isMock || !/^\d{8}$/.test(id)) throw e;
        const tacView = await api.getTac(id);
        data = await api.getModel(tacView.modelId || id);
      }
      setModel(data);
    } catch (e) {
      setModel(null);
      setError(String((e as Error).message || 'Model not found'));
    } finally {
      setLoading(false);
    }
  };

  const handleBuildSegment = () => {
    if (!model) return;
    navigate('/engage/segments', { state: { filterModel: model.name, filterBrand: model.brand } });
  };

  const handleBlocklist = async () => {
    if (!model) return;
    try {
      await api.addEirEntry({
        kind: 'TAC',
        value: model.tac,
        list: 'BLACK',
        origin: 'MANUAL',
        reason: `Operator manual TAC block for ${model.brand} ${model.name}`
      });
      addToast({
        type: 'success',
        title: 'Model Added to Blocklist',
        message: `TAC ${model.tac} (${model.name}) policy set to Black-list.`
      });
    } catch {
      addToast({ type: 'error', title: 'Failed to update EIR list' });
    }
  };

  if (!loading && !model) {
    return (
      <div>
        <PageHeader title="Device Models" subtitle={error || 'Model not found'} />
      </div>
    );
  }

  if (loading || !model) {
    return (
      <div>
        <PageHeader title="Device Models" subtitle="Loading device specifications..." />
        <Skeleton height={280} style={{ marginTop: 20 }} />
        <Skeleton height={200} style={{ marginTop: 20 }} />
      </div>
    );
  }

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: "Devices" }, { label: model.brand || "Unknown brand" }]}
        title={model.name || model.tac}
        badges={
          <>
            <span className="chip">
              <i />
              {model.deviceType || "Smartphone"}
            </span>
            <span className="chip">
              <i />
              {model.tacs?.length ?? 0} TACs Assigned
            </span>
            {model.supportsOurNr !== null && model.supportsOurNr !== undefined && (
              <span className={`chip ${model.supportsOurNr ? 'ok' : ''}`}>
                <i />
                {model.supportsOurNr ? 'Supports our 5G band' : 'No support for our 5G band'}
              </span>
            )}
            {api.isMock && (
              <span className="chip warn">
                <i />
                1 source conflict
              </span>
            )}
          </>
        }
        actions={
          <>
            <button className="btn" onClick={handleBuildSegment}>
              Build segment from model
            </button>
            <button className="btn danger" onClick={handleBlocklist}>
              Add to blocklist
            </button>
          </>
        }
      />

      {/* Device Hero Stage */}
      <div
        className="panel sec"
        style={{
          display: 'grid',
          gridTemplateColumns: 'minmax(260px, 340px) minmax(0, 1fr)',
          overflow: 'hidden',
          marginTop: 18
        }}
      >
        <div
          style={{
            position: 'relative',
            display: 'grid',
            placeItems: 'center',
            padding: '28px 0',
            background: 'radial-gradient(120% 90% at 50% 18%, var(--stage1), var(--stage2))',
            borderRight: '1px solid var(--line)',
            minHeight: 440
          }}
        >
          {/* Handset mockup illustration */}
          <div
            style={{
              position: 'relative',
              width: 'min(210px, 72%)',
              aspectRatio: '9 / 19',
              borderRadius: '30px',
              background: '#12161f',
              border: '3.5px solid #2a313d',
              boxShadow: '0 26px 36px rgba(0,0,0,0.5), 0 4px 8px rgba(0,0,0,0.3)',
              display: 'flex',
              flexDirection: 'column',
              overflow: 'hidden',
              padding: 5
            }}
          >
            <div
              style={{
                flex: 1,
                borderRadius: '24px',
                position: 'relative',
                overflow: 'hidden',
                background: 'radial-gradient(90% 60% at 20% 15%, #9fd0c3 0%, transparent 60%), radial-gradient(80% 70% at 85% 80%, #4d6fe0 0%, transparent 65%), linear-gradient(160deg, #2c4b6e, #162238 60%, #0f1626)'
              }}
            >
              <div
                style={{
                  position: 'absolute',
                  top: 10,
                  left: '50%',
                  transform: 'translateX(-50%)',
                  width: 10,
                  height: 10,
                  borderRadius: '50%',
                  background: '#05070b'
                }}
              />
              <div
                style={{
                  position: 'absolute',
                  top: '25%',
                  left: 0,
                  right: 0,
                  textAlign: 'center',
                  color: '#f2f6ff',
                  fontFamily: 'var(--f)',
                  fontWeight: 300,
                  fontSize: 26,
                  letterSpacing: '-0.02em',
                  textShadow: '0 1px 8px rgba(0,0,0,0.4)'
                }}
              >
                12:45
              </div>
            </div>
          </div>
          <div style={{ position: 'absolute', left: 14, bottom: 10, right: 14, fontSize: 10.5, color: 'var(--faint)', textAlign: 'center' }}>
            {api.isMock ? 'Production render · GSMA TS.06 confirmed specs' : 'Illustrative render'}
          </div>
        </div>

        {/* Hero details */}
        <div style={{ padding: '24px 28px' }}>
          <div className="eyebrow">{model.brand}{model.releaseYear ? ` · Released ${model.releaseYear}` : ''}</div>
          <h2 style={{ fontSize: 24, letterSpacing: '-0.02em', marginTop: 6, color: 'var(--fg)' }}>
            {model.name}
          </h2>

          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, margin: '12px 0 0' }}>
            {model.modelCodes?.map(code => (
              <span
                key={code}
                className="mono"
                style={{
                  fontSize: 11.5,
                  color: 'var(--mut)',
                  background: 'var(--s2)',
                  border: '1px solid var(--line)',
                  borderRadius: 6,
                  padding: '3px 7px'
                }}
              >
                {code}
              </span>
            ))}
          </div>

          {(model.highlights && model.highlights.length > 0) ? (
            <div
              style={{
                display: 'grid',
                gridTemplateColumns: 'repeat(auto-fit, minmax(130px, 1fr))',
                gap: 16,
                margin: '20px 0 16px',
                borderTop: '1px solid var(--line)',
                paddingTop: 16
              }}
            >
              {model.highlights.map((h, k) => (
                <div key={k}>
                  <b style={{ display: 'block', fontSize: 16, fontWeight: 600 }}>{h.value}</b>
                  <span style={{ fontSize: 12, color: 'var(--mut)' }}>{h.sub || h.label}</span>
                </div>
              ))}
            </div>
          ) : api.isMock ? (
            <>
          <div
            style={{
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fit, minmax(130px, 1fr))',
              gap: 16,
              margin: '20px 0 16px',
              borderTop: '1px solid var(--line)',
              paddingTop: 16
            }}
          >
            <div>
              <b style={{ display: 'block', fontSize: 16, fontWeight: 600 }}>Dimensity 1080</b>
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>2×A78 + 6×A55</span>
            </div>
            <div>
              <b style={{ display: 'block', fontSize: 16, fontWeight: 600 }}>6.6″ 120 Hz</b>
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>1080 × 2340 AMOLED</span>
            </div>
            <div>
              <b style={{ display: 'block', fontSize: 16, fontWeight: 600 }}>5,000 mAh</b>
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>25 W wired</span>
            </div>
            <div>
              <b style={{ display: 'block', fontSize: 16, fontWeight: 600 }}>IP67</b>
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>161.3 × 78.1 × 8.2 mm</span>
            </div>
          </div>

          <div
            style={{
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fit, minmax(130px, 1fr))',
              gap: 16,
              borderTop: '1px solid var(--line)',
              paddingTop: 16
            }}
          >
            <div>
              <b style={{ display: 'block', fontSize: 16, fontWeight: 600 }}>6 / 8 GB</b>
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>RAM memory</span>
            </div>
            <div>
              <b style={{ display: 'block', fontSize: 16, fontWeight: 600 }}>128 / 256 GB</b>
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>storage + microSD</span>
            </div>
            <div>
              <b style={{ display: 'block', fontSize: 16, fontWeight: 600 }}>48 + 8 + 5 MP</b>
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>rear camera</span>
            </div>
            <div>
              <b style={{ display: 'block', fontSize: 16, fontWeight: 600 }}>199 g</b>
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>weight</span>
            </div>
          </div>

            </>
          ) : null}

          {/* Evidence legend matching preview */}
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 14, fontSize: 12, color: 'var(--mut)', marginTop: 22 }}>
            <span style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <em style={{ width: 9, height: 9, borderRadius: 3, border: '1.5px solid var(--ok)', background: 'var(--okw)' }} />
              Confirmed (GSMA)
            </span>
            <span style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <em style={{ width: 9, height: 9, borderRadius: 3, border: '1.5px solid var(--acc2)', background: 'var(--accw)' }} />
              Observed on our network
            </span>
            <span style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <em style={{ width: 9, height: 9, borderRadius: 3, border: '1.5px solid var(--fg2)' }} />
              Specification
            </span>
            <span style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <em style={{ width: 9, height: 9, borderRadius: 3, border: '1.5px dashed var(--faint)' }} />
              Unknown
            </span>
          </div>
        </div>
      </div>

      {/* 2-Column: Capabilities Matrix + On Our Network Stats */}
      <div className="g g-hero sec">
        <div>
          <div className="sec-h">
            <h2>Capabilities</h2>
            <span className="sub">Each value indicates how the fact was verified</span>
          </div>
          <CapabilityMatrix device={model} />
        </div>

        <div>
          <div className="sec-h">
            <h2>On Our Network</h2>
            <span className="sub">Active fleet deployment</span>
          </div>
          <div className="panel" style={{ padding: '20px 22px' }}>
            <div
              style={{
                display: 'grid',
                gridTemplateColumns: 'repeat(auto-fit, minmax(100px, 1fr))',
                gap: 14
              }}
            >
              <div>
                <b style={{ display: 'block', fontSize: 18, fontWeight: 700, color: 'var(--fg)' }}>
                  {model.network.subscribers.toLocaleString()}
                </b>
                <span style={{ fontSize: 12, color: 'var(--mut)' }}>subscribers</span>
              </div>
              <div>
                <b style={{ display: 'block', fontSize: 18, fontWeight: 700, color: 'var(--ok)' }}>
                  +{model.network.growth90d}%
                </b>
                <span style={{ fontSize: 12, color: 'var(--mut)' }}>in 90 days</span>
              </div>
              <div>
                <b style={{ display: 'block', fontSize: 18, fontWeight: 700, color: 'var(--fg)' }}>
                  {model.network.usedNrShare}%
                </b>
                <span style={{ fontSize: 12, color: 'var(--mut)' }}>used 5G</span>
              </div>
              <div>
                <b style={{ display: 'block', fontSize: 18, fontWeight: 700, color: 'var(--fg)' }}>
                  {model.network.fraudEvents30d}
                </b>
                <span style={{ fontSize: 12, color: 'var(--mut)' }}>fraud events</span>
              </div>
            </div>

            <h3 style={{ marginTop: 22, marginBottom: 8 }}>
              <span>Subscribers on this model · {model.network.weekly.length} weeks</span>
            </h3>
            <Sparkline
              data={model.network.weekly.map(w => w.subscribers)}
              width={340}
              height={70}
            />
          </div>
        </div>
      </div>

      {/* 5G NR Bands Chart */}
      <div className="sec">
        <div className="sec-h">
          <div>
            <h2>5G NR bands</h2>
            <span className="sub">Placed on the logarithmic frequency axis · our band highlighted when known</span>
          </div>
        </div>
        <BandChart supportedBands={model.nrBands} operatorBands={api.isMock ? ["n78"] : (model.ourNrBands || [])} />
      </div>

      {/* Technical Specifications Sheet */}
      <div className="sec">
        <div className="sec-h">
          <div>
            <h2>Specifications</h2>
            <span className="sub">Technical characteristics from GSMA TS.06 authoritative registry</span>
          </div>
        </div>
        <SpecSheet specs={model.specs} />
      </div>

      {/* Sources & Evidence */}
      <div className="sec">
        <div className="sec-h">
          <div>
            <h2>Sources &amp; Evidence</h2>
            <span className="sub">Full audit trail of where each specification and radio fact was ingested</span>
          </div>
        </div>
        <SourcesTable sources={model.sources} />
      </div>
    </div>
  );
};
