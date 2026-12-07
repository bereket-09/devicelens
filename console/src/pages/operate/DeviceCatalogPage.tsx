import React, { useState, useEffect } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import { DeviceSummary, PagedList } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { EvidenceBadge } from '../../components/common/Badge';
import { Modal } from '../../components/common/Modal';
import { useToast } from '../../context/ToastContext';

export const DeviceCatalogPage: React.FC = () => {
  const { addToast } = useToast();
  const importFileRef = React.useRef<HTMLInputElement>(null);
  const [data, setData] = useState<PagedList<DeviceSummary>>({ items: [], total: 0, page: 1, size: 15 });
  const [loading, setLoading] = useState(true);
  const [query, setQuery] = useState('');
  const [typeFilter, setTypeFilter] = useState('ALL');
  const [evidenceFilter, setEvidenceFilter] = useState('ALL');
  const [page, setPage] = useState(1);

  // Modals
  const [importOpen, setImportOpen] = useState(false);
  const [importFormat, setImportFormat] = useState<'gsma' | 'lab'>('gsma');
  const [overrideModel, setOverrideModel] = useState<DeviceSummary | null>(null);

  // Override Form State
  const [editBrand, setEditBrand] = useState('');
  const [editName, setEditName] = useState('');
  const [editType, setEditType] = useState('Smartphone');
  const [editNr, setEditNr] = useState(false);

  useEffect(() => {
    loadCatalog();
  }, [query, typeFilter, evidenceFilter, page]);

  const loadCatalog = async () => {
    try {
      setLoading(true);
      const res = await api.getCatalog(query, typeFilter, evidenceFilter, page, 15);
      setData(res);
    } finally {
      setLoading(false);
    }
  };

  const handleOpenOverride = (device: DeviceSummary) => {
    setOverrideModel(device);
    setEditBrand(device.brand || '');
    setEditName(device.name || '');
    setEditType(device.deviceType || 'Smartphone');
    setEditNr(!!device.caps.nr.value);
  };

  const handleSaveOverride = async () => {
    if (!overrideModel) return;
    try {
      await api.updateTacOverride(overrideModel.tac, {
        brand: editBrand,
        name: editName,
        deviceType: editType,
        caps: {
          ...overrideModel.caps,
          nr: { value: editNr, evidence: 'confirmed', source: 'Manual Console Override' }
        }
      });
      addToast({
        type: 'success',
        title: 'Override Saved',
        message: `Updated TAC ${overrideModel.tac} definition in catalog.`
      });
      setOverrideModel(null);
      loadCatalog();
    } catch {
      addToast({ type: 'error', title: 'Failed to update override' });
    }
  };

  const handleImportSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const file = importFileRef.current?.files?.[0] ?? (api.isMock ? new File(["mock"], "tac-import.csv", { type: "text/csv" }) : null);
    if (!file) return;
    setImportOpen(false);
    let res;
    try {
      res = await api.importCatalog(importFormat, file);
    } catch (err) {
      addToast({ type: 'error', title: 'Catalog import failed', message: String((err as Error).message) });
      return;
    }
    addToast({
      type: 'success',
      title: 'Catalog Import Completed',
      message: `Imported ${res.imported} new TACs, updated ${res.updated}, skipped ${res.skipped}.`
    });
    loadCatalog();
  };

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: "Operate" }, { label: "Device catalog" }]}
        title="Device Model Catalog"
        subtitle="Authoritative TAC database enriched with GSMA TS.06 specifications and observed live network capabilities"
        badges={
          <>
            <span className="chip ok">
              <i />
              GSMA Authoritative
            </span>
            <span className="chip">
              <i />
              {data.total} Models Matched
            </span>
          </>
        }
        actions={
          <button className="btn pri" onClick={() => setImportOpen(true)}>
            Import TAC File
          </button>
        }
      />

      {/* Search & Filter Toolbar */}
      <div
        className="panel"
        style={{
          padding: '12px 18px',
          marginTop: 18,
          display: 'flex',
          flexWrap: 'wrap',
          gap: 12,
          alignItems: 'center',
          justifyContent: 'space-between'
        }}
      >
        <div style={{ display: 'flex', gap: 10, flex: 1, maxWidth: 380 }}>
          <input
            className="input-text"
            placeholder="Search by TAC, brand, model..."
            value={query}
            onChange={e => {
              setQuery(e.target.value);
              setPage(1);
            }}
          />
        </div>

        <div style={{ display: 'flex', gap: 10, alignItems: 'center' }}>
          <select
            className="input-select"
            style={{ width: 150, height: 32, fontSize: 12 }}
            value={typeFilter}
            onChange={e => {
              setTypeFilter(e.target.value);
              setPage(1);
            }}
          >
            <option value="ALL">All Device Types</option>
            <option value="Smartphone">Smartphones</option>
            <option value="Feature phone">Feature phones</option>
            <option value="Router/CPE">Routers / CPE</option>
          </select>

          <select
            className="input-select"
            style={{ width: 150, height: 32, fontSize: 12 }}
            value={evidenceFilter}
            onChange={e => {
              setEvidenceFilter(e.target.value);
              setPage(1);
            }}
          >
            <option value="ALL">All Evidence Levels</option>
            <option value="confirmed">Confirmed (GSMA)</option>
            <option value="observed">Observed</option>
            <option value="spec">Specification</option>
          </select>
        </div>
      </div>

      {/* Catalog Table */}
      <div className="sec">
        <div className="panel tbl">
          <table className="src-table">
            <thead>
              <tr>
                <th style={{ width: '12%' }}>TAC</th>
                <th style={{ width: '24%' }}>Brand &amp; Model</th>
                <th style={{ width: '14%' }}>Device Type</th>
                <th style={{ width: '18%' }}>Radio &amp; Voice</th>
                <th style={{ width: '14%' }}>Our 5G band</th>
                <th style={{ width: '10%' }}>Evidence</th>
                <th style={{ width: '8%' }}>Action</th>
              </tr>
            </thead>
            <tbody>
              {data.items.map(item => (
                <tr key={item.tac}>
                  <td className="mono" style={{ fontWeight: 600, color: 'var(--fg)' }}>
                    {item.tac}
                  </td>
                  <td>
                    <Link
                      to={`/operate/devices/models/${item.modelId || item.tac}`}
                      style={{ color: 'var(--fg)', textDecoration: 'none', fontWeight: 600 }}
                    >
                      {item.brand} {item.name}
                    </Link>
                    {item.modelCode && (
                      <div className="mono" style={{ fontSize: 11, color: 'var(--mut)', marginTop: 2 }}>
                        {item.modelCode}
                      </div>
                    )}
                  </td>
                  <td>{item.deviceType || 'Smartphone'}</td>
                  <td>
                    <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap' }}>
                      {item.caps.lte.value && <span className="chip sm acc">LTE</span>}
                      {item.caps.volte.value && <span className="chip sm ok">VoLTE</span>}
                      {item.caps.nr.value && <span className="chip sm ok">5G NR</span>}
                    </div>
                  </td>
                  <td>
                    {item.supportsOurNr ? (
                      <span className="chip sm ok">
                        <i /> Supported
                      </span>
                    ) : (
                      <span className="chip sm" style={{ opacity: 0.6 }}>No</span>
                    )}
                  </td>
                  <td>
                    <EvidenceBadge evidence={item.caps.lte.evidence} size="sm" />
                  </td>
                  <td>
                    <button className="btn sm" onClick={() => handleOpenOverride(item)}>
                      Override
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>

        {/* Pagination bar */}
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 14 }}>
          <span style={{ fontSize: 12, color: 'var(--mut)' }}>
            Showing {data.items.length} of {data.total} devices
          </span>
          <div style={{ display: 'flex', gap: 6 }}>
            <button
              className="btn sm"
              disabled={page <= 1}
              onClick={() => setPage(p => Math.max(1, p - 1))}
            >
              Previous
            </button>
            <span className="mono" style={{ padding: '4px 10px', fontSize: 12, color: 'var(--fg)' }}>
              Page {page} of {Math.ceil(data.total / 15) || 1}
            </span>
            <button
              className="btn sm"
              disabled={page >= Math.ceil(data.total / 15)}
              onClick={() => setPage(p => p + 1)}
            >
              Next
            </button>
          </div>
        </div>
      </div>

      {/* Manual TAC Override Modal */}
      {overrideModel && (
        <Modal
          open={!!overrideModel}
          onOpenChange={(open) => !open && setOverrideModel(null)}
          title={`Override TAC ${overrideModel.tac}`}
          description="Override GSMA database fields for this TAC with immediate hot reload."
          maxWidth={500}
        >
          <div style={{ display: 'grid', gap: 14 }}>
            <div className="form-group">
              <label>Manufacturer / Brand</label>
              <input
                className="input-text"
                value={editBrand}
                onChange={e => setEditBrand(e.target.value)}
              />
            </div>

            <div className="form-group">
              <label>Model Marketing Name</label>
              <input
                className="input-text"
                value={editName}
                onChange={e => setEditName(e.target.value)}
              />
            </div>

            <div className="form-group">
              <label>Device Type</label>
              <select
                className="input-select"
                value={editType}
                onChange={e => setEditType(e.target.value)}
              >
                <option value="Smartphone">Smartphone</option>
                <option value="Feature phone">Feature phone</option>
                <option value="Router/CPE">Router/CPE</option>
                <option value="IoT Device">IoT Device</option>
                <option value="Tablet">Tablet</option>
              </select>
            </div>

            <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginTop: 4 }}>
              <input
                type="checkbox"
                id="editNr"
                checked={editNr}
                onChange={e => setEditNr(e.target.checked)}
              />
              <label htmlFor="editNr" style={{ fontSize: 13, color: 'var(--fg)' }}>
                Force 5G NR capability support
              </label>
            </div>

            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 16 }}>
              <button className="btn" onClick={() => setOverrideModel(null)}>Cancel</button>
              <button className="btn pri" onClick={handleSaveOverride}>Save Override</button>
            </div>
          </div>
        </Modal>
      )}

      {/* Import File Dialog */}
      <Modal
        open={importOpen}
        onOpenChange={setImportOpen}
        title="Import Device Catalog Feed"
        description="Ingest authoritative GSMA TS.06 format file or lab MoazEb TAC dataset."
        maxWidth={500}
      >
        <form onSubmit={handleImportSubmit} style={{ display: 'grid', gap: 16 }}>
          <div className="form-group">
            <label>File Format</label>
            <div style={{ display: 'flex', gap: 16, marginTop: 4 }}>
              <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 13 }}>
                <input
                  type="radio"
                  name="format"
                  checked={importFormat === 'gsma'}
                  onChange={() => setImportFormat('gsma')}
                />
                GSMA TS.06 Specification File
              </label>
              <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 13 }}>
                <input
                  type="radio"
                  name="format"
                  checked={importFormat === 'lab'}
                  onChange={() => setImportFormat('lab')}
                />
                Lab MoazEb / Osmocom TAC DB
              </label>
            </div>
          </div>

          <div className="form-group">
            <label>CSV / TSV File</label>
            <input ref={importFileRef} type="file" accept=".csv,.tsv,.txt" required style={{ fontSize: 12, color: 'var(--mut)' }} />
          </div>

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 8 }}>
            <button type="button" className="btn" onClick={() => setImportOpen(false)}>Cancel</button>
            <button type="submit" className="btn pri">Upload &amp; Merge</button>
          </div>
        </form>
      </Modal>
    </div>
  );
};
