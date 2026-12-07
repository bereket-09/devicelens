// DeviceLens — Configuration types according to docs/CONFIGURATION.md

export type SettingType = "duration" | "number" | "string" | "boolean" | "select" | "multiselect" | "json";
export type SettingApplies = "live" | "restart";
export type SettingScope = "global" | "tenant" | "scope_override";
export type SettingSourceLayer = "built-in" | "startup" | "console" | "tenant" | "override";

export interface SettingDefinition {
  key: string;
  section: string;
  tab: string;
  label: string;
  help: string;
  type: SettingType;
  options?: { label: string; value: string | number }[];
  unit?: string;
  defaultValue: unknown;
  currentValue: unknown;
  scope: SettingScope;
  applies: SettingApplies;
  requiredRole: "admin" | "fraud" | "marketing" | "viewer";
  sourceLayer: SettingSourceLayer;
  isLocked?: boolean;
}

export interface SettingsSection {
  id: string;
  title: string;
  description: string;
  tabs: {
    id: string;
    label: string;
    description?: string;
  }[];
}

export interface SettingsPendingChanges {
  [key: string]: unknown;
}
