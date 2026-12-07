import React, { useState, useEffect } from 'react';
import { api } from '../../api/client';
import { User, AuditEntry } from '../../types/contracts';

export const UsersRolesTab: React.FC = () => {
  const [users, setUsers] = useState<User[]>([]);
  const [auditLogs, setAuditLogs] = useState<AuditEntry[]>([]);

  useEffect(() => {
    Promise.all([
      api.getUsers(),
      api.getAudit(1)
    ]).then(([u, a]) => {
      setUsers(u);
      setAuditLogs(a.items);
    });
  }, []);

  return (
    <div style={{ display: 'grid', gap: 24 }}>
      {/* Operators List */}
      <div>
        <div className="sec-h" style={{ marginBottom: 10 }}>
          <div>
            <h3 style={{ margin: 0, fontSize: 15, color: 'var(--fg)', textTransform: 'none' }}>
              Console Operators
            </h3>
            <span style={{ fontSize: 12.5, color: 'var(--mut)' }}>
              Operator accounts managed via SSO / OIDC and local role assignments
            </span>
          </div>
        </div>

        <div className="panel tbl">
          <table className="src-table">
            <thead>
              <tr>
                <th style={{ width: '22%' }}>Operator</th>
                <th style={{ width: '20%' }}>Email</th>
                <th style={{ width: '20%' }}>Assigned Roles</th>
                <th style={{ width: '18%' }}>Tenant Organization</th>
                <th style={{ width: '20%' }}>Last Active</th>
              </tr>
            </thead>
            <tbody>
              {users.map(u => (
                <tr key={u.username}>
                  <td>
                    <b style={{ color: 'var(--fg)' }}>{u.displayName}</b>
                    <div className="mono" style={{ fontSize: 11, color: 'var(--faint)' }}>{u.username}</div>
                  </td>
                  <td style={{ fontSize: 12.5 }}>{u.email}</td>
                  <td>
                    <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap' }}>
                      {u.roles.map(r => (
                        <span key={r} className="chip sm acc" style={{ textTransform: 'capitalize' }}>
                          {r}
                        </span>
                      ))}
                    </div>
                  </td>
                  <td>{u.tenant || '—'}</td>
                  <td style={{ fontSize: 12, color: 'var(--mut)' }}>
                    {u.lastLogin ? new Date(u.lastLogin).toLocaleTimeString() : 'Never'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      {/* Audit Log Table */}
      <div>
        <div className="sec-h" style={{ marginBottom: 10 }}>
          <div>
            <h3 style={{ margin: 0, fontSize: 15, color: 'var(--fg)', textTransform: 'none' }}>
              Immutable Audit Log
            </h3>
            <span style={{ fontSize: 12.5, color: 'var(--mut)' }}>
              Cryptographically signed audit trail of every configuration mutation, case transition and list override
            </span>
          </div>
        </div>

        <div className="panel tbl">
          <table className="src-table">
            <thead>
              <tr>
                <th style={{ width: '16%' }}>Timestamp</th>
                <th style={{ width: '14%' }}>Operator</th>
                <th style={{ width: '12%' }}>Role</th>
                <th style={{ width: '18%' }}>Action</th>
                <th style={{ width: '40%' }}>Audit Details &amp; Diff</th>
              </tr>
            </thead>
            <tbody>
              {auditLogs.map(log => (
                <tr key={log.id}>
                  <td className="mono" style={{ fontSize: 12 }}>{new Date(log.at).toLocaleString()}</td>
                  <td className="mono" style={{ fontWeight: 600 }}>{log.user}</td>
                  <td>
                    <span className="chip sm">{log.role}</span>
                  </td>
                  <td>
                    <span className="mono" style={{ fontSize: 12, color: 'var(--acc2)', fontWeight: 600 }}>
                      {log.action}
                    </span>
                  </td>
                  <td style={{ fontSize: 12.5, color: 'var(--fg2)' }}>{log.details}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
};
