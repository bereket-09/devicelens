// Plain names for detector event types, used wherever the console shows a type to a person.
export const EVENT_NAMES: Record<string, string> = {
  NEW_SUBSCRIBER: 'New subscriber',
  DEVICE_CHANGE: 'Device change',
  SOFTWARE_UPDATE: 'Software update',
  NEW_SIM_IN_DEVICE: 'New SIM in a device',
  MSISDN_CHANGE: 'Number change',
  SIM_SWAP: 'SIM swap',
  NUMBER_RECYCLED: 'Number recycled',
  SIM_HOPPING: 'SIM hopping',
  IMEI_SHARED: 'IMEI shared',
  SIM_BOX_SUSPECT: 'SIM box suspect',
  IOT_SIM_IN_HANDSET: 'IoT SIM in a handset',
  INVALID_IMEI: 'Invalid IMEI',
  UNKNOWN_TAC: 'Unknown device type',
  BLOCKED_DEVICE: 'Blocked device seen',
  CUSTOM_RULE: 'Custom rule'
};

export const EVENT_HINTS: Record<string, string> = {
  SIM_SWAP: 'A number moved to a new SIM. Usually a lost phone; risky when repeated or followed by other changes.',
  SIM_HOPPING: 'One SIM moved across several phones within a day.',
  IMEI_SHARED: 'Several SIMs report the same IMEI at once: cloned or fake IMEI.',
  SIM_BOX_SUSPECT: 'Many SIMs rotating through one device: interconnect bypass.',
  IOT_SIM_IN_HANDSET: 'A SIM from an IoT range appears in a phone: likely stolen M2M SIM.',
  BLOCKED_DEVICE: 'A black-listed device attached to the network.',
  INVALID_IMEI: 'The IMEI fails its check digit or pattern: counterfeit or tampered device.',
  MSISDN_CHANGE: 'The same SIM now carries a different number.',
  NUMBER_RECYCLED: 'A number was re-issued after being idle.',
  DEVICE_CHANGE: 'The SIM moved to a different phone. Ordinary on its own (upgrades).',
  NEW_SIM_IN_DEVICE: 'A phone starts using a SIM it has not used before.',
  CUSTOM_RULE: 'One of your own conditions matched.'
};

export const eventName = (t?: string | null) => (t ? EVENT_NAMES[t] || t.replace(/_/g, ' ').toLowerCase().replace(/^./, (c) => c.toUpperCase()) : '');
