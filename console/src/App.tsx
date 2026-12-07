import React from 'react';
import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AuthProvider, useAuth } from './context/AuthContext';
import { ThemeProvider } from './context/ThemeContext';
import { ToastProvider } from './context/ToastContext';

import { Shell } from './components/layout/Shell';
import { LoginPage } from './pages/auth/LoginPage';
import { OverviewPage } from './pages/operate/OverviewPage';
import { LiveActivityPage } from './pages/operate/LiveActivityPage';
import { SubscriberPage } from './pages/operate/SubscriberPage';
import { DeviceModelPage } from './pages/operate/DeviceModelPage';
import { SingleImeiPage } from './pages/operate/SingleImeiPage';
import { DeviceCatalogPage } from './pages/operate/DeviceCatalogPage';
import { FraudEirPage } from './pages/operate/FraudEirPage';
import { AlertsPage } from './pages/operate/AlertsPage';

import { LandscapePage } from './pages/insights/LandscapePage';
import { ReadinessPage } from './pages/insights/ReadinessPage';
import { TrendsPage } from './pages/insights/TrendsPage';
import { DataQualityPage } from './pages/insights/DataQualityPage';
import { ReportsPage } from './pages/insights/ReportsPage';

import { SegmentsPage } from './pages/engage/SegmentsPage';
import { CampaignsPage } from './pages/engage/CampaignsPage';
import { CampaignDetailPage } from './pages/engage/CampaignDetailPage';
import { DeviceProfilesPage } from './pages/engage/DeviceProfilesPage';

import { ConfigureLayout } from './pages/configure/ConfigureLayout';
import { SetupWizardPage } from './pages/setup/SetupWizardPage';
import { HelpPage } from './pages/help/HelpPage';

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 1000 * 30,
      retry: 1
    }
  }
});

// Guard route for authenticated operator
const ProtectedLayout: React.FC = () => {
  const { user, loading } = useAuth();

  if (loading) {
    return (
      <div style={{ height: '100vh', display: 'grid', placeItems: 'center', background: 'var(--bg)', color: 'var(--mut)' }}>
        Initializing DeviceLens Control Center...
      </div>
    );
  }

  if (!user) {
    return <Navigate to="/login" replace />;
  }

  return <Shell />;
};

export const App: React.FC = () => {
  return (
    <QueryClientProvider client={queryClient}>
      <ThemeProvider>
        <AuthProvider>
          <ToastProvider>
            <BrowserRouter>
              <Routes>
                {/* Public Route */}
                <Route path="/login" element={<LoginPage />} />

                {/* Operator Protected App Shell */}
                <Route element={<ProtectedLayout />}>
                  <Route path="/" element={<Navigate to="/operate/overview" replace />} />

                  {/* Operate */}
                  <Route path="/operate/overview" element={<OverviewPage />} />
                  <Route path="/operate/live" element={<LiveActivityPage />} />
                  <Route path="/operate/subscribers" element={<SubscriberPage />} />
                  <Route path="/operate/subscribers/:id" element={<SubscriberPage />} />
                  <Route path="/operate/devices/models" element={<DeviceModelPage />} />
                  <Route path="/operate/devices/models/:modelId" element={<DeviceModelPage />} />
                  <Route path="/operate/devices/tac/:tac" element={<DeviceModelPage />} />
                  <Route path="/operate/devices/imei/:imei" element={<SingleImeiPage />} />
                  <Route path="/operate/catalog" element={<DeviceCatalogPage />} />
                  <Route path="/operate/fraud" element={<FraudEirPage />} />
                  <Route path="/operate/alerts" element={<AlertsPage />} />

                  {/* Insights */}
                  <Route path="/insights/landscape" element={<LandscapePage />} />
                  <Route path="/insights/readiness" element={<ReadinessPage />} />
                  <Route path="/insights/trends" element={<TrendsPage />} />
                  <Route path="/insights/data-quality" element={<DataQualityPage />} />
                  <Route path="/insights/reports" element={<ReportsPage />} />

                  {/* Engage */}
                  <Route path="/engage/segments" element={<SegmentsPage />} />
                  <Route path="/engage/campaigns" element={<CampaignsPage />} />
                  <Route path="/engage/campaigns/:id" element={<CampaignDetailPage />} />
                  <Route path="/engage/profiles" element={<DeviceProfilesPage />} />

                  {/* Configure */}
                  <Route path="/configure" element={<Navigate to="/configure/sources" replace />} />
                  <Route path="/configure/:section" element={<ConfigureLayout />} />

                  {/* Setup & Help */}
                  <Route path="/setup" element={<SetupWizardPage />} />
                  <Route path="/help" element={<HelpPage />} />
                  <Route path="/help/:guideId" element={<HelpPage />} />
                </Route>

                {/* Catch-all redirect */}
                <Route path="*" element={<Navigate to="/operate/overview" replace />} />
              </Routes>
            </BrowserRouter>
          </ToastProvider>
        </AuthProvider>
      </ThemeProvider>
    </QueryClientProvider>
  );
};
