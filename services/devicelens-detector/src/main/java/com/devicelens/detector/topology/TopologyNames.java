package com.devicelens.detector.topology;

/** Node names in the detection topology (stable: they appear in metrics and changelog topic names). */
final class TopologyNames {
    static final String SRC_OBS = "obs-source";
    static final String SRC_IMEI = "imei-sightings-source";
    static final String SRC_MSISDN = "msisdn-sightings-source";
    static final String P_SUBSCRIBER = "subscriber";
    static final String P_IMEI = "imei-view";
    static final String P_MSISDN = "msisdn-view";
    static final String SINK_EVENTS = "events-sink";
    static final String SINK_CHANGES = "changes-sink";
    static final String SINK_STATE = "state-sink";
    static final String SINK_IDENTITY = "identity-sink";
    static final String SINK_IMEI_SIGHTINGS = "imei-sightings-sink";
    static final String SINK_MSISDN_SIGHTINGS = "msisdn-sightings-sink";

    private TopologyNames() {
    }
}
