package com.devicelens.collector.adapters;

import com.devicelens.collector.core.CollectorProperties;
import com.devicelens.collector.core.Mapping;
import com.devicelens.collector.core.Publisher;
import com.devicelens.proto.v1.CollectionMode;
import com.devicelens.proto.v1.Location;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.ObservationContext;
import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.ProvisioningChange;
import com.devicelens.signalling.diameter.Diameter;
import com.devicelens.signalling.diameter.DiameterExtractor;
import com.devicelens.signalling.map.DialogCorrelator;
import com.devicelens.signalling.map.MapOps;
import com.devicelens.signalling.map.Tcap;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * HTTP feed adapters: generic observations (probes, NAG callbacks, partner systems), the OCS Gy
 * context, provisioning changes, and raw Diameter / TCAP bytes from probes. Authenticated by a shared
 * ingest key per deployment ({@code X-Ingest-Key}).
 */
@RestController
@RequestMapping("/ingest")
public class FeedController {

    /** Generic feed record; every field optional except imsi. */
    public record FeedRecord(String imsi, String msisdn, String imei, Boolean checkDigit, String rat, String source, String at,
                             String node, String peer, String link, String area, String cell, Boolean roaming, String visitedPlmn,
                             String apn, String ip, String iccid, String userAgent, String provisioning, Map<String, String> extra) {
    }

    /** Context the OCS extracts from each Gy CCR (CcrContextExtractor). */
    public record OcsRecord(String sessionId, String msisdn, String imsi, String imei, String ratType, String apn,
                            String userLocationInfo, String sgsnAddress, String sgsnMccMnc, String requestType, String at) {
    }

    private final Publisher pub;
    private final CollectorProperties props;
    private final DialogCorrelator correlator = new DialogCorrelator(200_000, 30_000);

    public FeedController(Publisher pub, CollectorProperties props, @org.springframework.beans.factory.annotation.Value("${devicelens.allow-default-secrets:false}") boolean allowDefaults) {
        this.pub = pub;
        this.props = props;
        com.devicelens.core.Secrets.require("devicelens.collector.ingest-key", props.ingestKey(), allowDefaults);
    }

    private void auth(String key) {
        if (!com.devicelens.core.Secrets.matches(props.ingestKey(), key)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "invalid ingest key");
        }
    }

    @PostMapping(value = "/observations", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Integer> observations(@RequestHeader(value = "X-Ingest-Key", required = false) String key,
                                             @RequestParam(defaultValue = "api") String feed, @RequestBody List<FeedRecord> records) {
        auth(key);
        // validate the whole batch first: a bad record rejects the batch, nothing half-published
        for (int i = 0; i < records.size(); i++) {
            FeedRecord r = records.get(i);
            try {
                if (r.at() != null) {
                    Instant.parse(r.at());
                }
                if (r.provisioning() != null) {
                    ProvisioningChange.valueOf(r.provisioning());
                }
            } catch (RuntimeException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "record " + i + ": " + e.getMessage());
            }
        }
        int accepted = 0;
        for (FeedRecord r : records) {
            Observation.Builder o = Observation.newBuilder();
            if (r.imsi() != null) {
                o.setImsi(r.imsi());
            }
            if (r.msisdn() != null) {
                o.setMsisdn(r.msisdn().replace("+", ""));
            }
            if (r.imei() != null) {
                o.setImeiRaw(r.imei());
            }
            o.setCheckDigitPresent(Boolean.TRUE.equals(r.checkDigit())).setRat(Mapping.rat(r.rat()));
            o.setSourceKind(source(r.source(), ObservationSource.API));
            if (r.at() != null) {
                o.setObservedAtMs(Instant.parse(r.at()).toEpochMilli());
            }
            ObservationContext.Builder c = ObservationContext.newBuilder();
            if (r.area() != null || r.cell() != null) {
                c.setLocation(Location.newBuilder().setArea(nz(r.area())).setCell(nz(r.cell())).setServingNode(nz(r.node())));
            }
            if (r.roaming() != null) {
                c.setRoaming(r.roaming());   // absent = unknown, never "home"
            }
            c.setVisitedPlmn(nz(r.visitedPlmn())).setApn(nz(r.apn()))
                    .setUeIp(nz(r.ip())).setIccid(nz(r.iccid())).setUserAgent(nz(r.userAgent()));
            if (r.provisioning() != null) {
                c.setProvisioningChange(ProvisioningChange.valueOf(r.provisioning()));
            }
            if (r.extra() != null) {
                c.putAllExtra(r.extra());
            }
            o.setContext(c).setAttribution(pub.attribution(feed, CollectionMode.FEED, r.link(), r.peer(), r.node(), o.getSourceKind().name()));
            if (pub.publish(o)) {
                accepted++;
            }
        }
        return Map.of("received", records.size(), "accepted", accepted);
    }

    @PostMapping(value = "/ocs", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Integer> ocs(@RequestHeader(value = "X-Ingest-Key", required = false) String key,
                                    @RequestParam(defaultValue = "ocs") String link, @RequestBody List<OcsRecord> records) {
        auth(key);
        int accepted = 0;
        for (OcsRecord r : records) {
            Observation.Builder o = Observation.newBuilder().setSourceKind(ObservationSource.OCS_FEED);
            if (r.imsi() != null) {
                o.setImsi(r.imsi());
            }
            if (r.msisdn() != null) {
                o.setMsisdn(r.msisdn().replace("+", ""));
            }
            if (r.imei() != null) {
                o.setImeiRaw(r.imei());
            }
            String rat = r.ratType() == null ? null : r.ratType().replaceAll("^\\S+\\s+", "").replace("LTE-4G", "EUTRAN")
                    .replace("HSPA-3G", "UTRAN").replace("3G", "UTRAN").replace("2G", "GERAN");
            o.setRat(Mapping.rat(rat));
            if (r.at() != null) {
                o.setObservedAtMs(Instant.parse(r.at()).toEpochMilli());
            }
            ObservationContext.Builder c = ObservationContext.newBuilder().setApn(nz(r.apn()));
            if (r.userLocationInfo() != null) {
                c.setLocation(Location.newBuilder().setKind("ULI").setCell(r.userLocationInfo()).setArea(Mapping.uliArea(r.userLocationInfo())));
            }
            o.setContext(c).setAttribution(pub.attribution("ocs-feed", CollectionMode.FEED, link, r.sgsnAddress(), r.sgsnAddress(), "GY_CCR"));
            if (pub.publish(o)) {
                accepted++;
            }
        }
        return Map.of("received", records.size(), "accepted", accepted);
    }

    @PostMapping(value = "/provisioning", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Integer> provisioning(@RequestHeader(value = "X-Ingest-Key", required = false) String key,
                                             @RequestBody List<FeedRecord> records) {
        return observations(key, "provisioning", records.stream().map(r -> new FeedRecord(r.imsi(), r.msisdn(), r.imei(), false, null,
                "PROVISIONING", r.at(), r.node(), r.peer(), "provisioning", null, null, false, null, null, null, r.iccid(), null,
                r.provisioning(), r.extra())).toList());
    }

    /** Raw Diameter messages (one or more back-to-back frames), e.g. from a probe export. */
    @PostMapping(value = "/diameter", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public Map<String, Integer> diameter(@RequestHeader(value = "X-Ingest-Key", required = false) String key,
                                         @RequestParam(defaultValue = "probe") String link, @RequestBody byte[] body) {
        auth(key);
        int n = 0;
        int p = 0;
        while (p + 20 <= body.length) {
            int len = Diameter.frameLength(body, p, body.length - p);
            if (len < 20 || p + len > body.length) {
                break;
            }
            try {
                DiameterExtractor.Extract e = DiameterExtractor.extract(Diameter.decode(body, p, len));
                if (e != null) {
                    Observation.Builder o = Mapping.fromDiameter(e, null, null);
                    o.setAttribution(pub.attribution("probe", CollectionMode.PASSIVE, link, e.originHost(), e.originHost(), e.kind().name()));
                    if (pub.publish(o)) {
                        n++;
                    }
                }
            } catch (RuntimeException ex) {
                pub.error("probe", link);
            }
            p += len;
        }
        return Map.of("published", n);
    }

    /** Raw TCAP messages as hex, one per line, e.g. from a probe decoding SCCP. */
    @PostMapping(value = "/tcap", consumes = MediaType.TEXT_PLAIN_VALUE)
    public Map<String, Integer> tcap(@RequestHeader(value = "X-Ingest-Key", required = false) String key,
                                     @RequestParam(defaultValue = "probe") String link, @RequestBody String hexLines) {
        auth(key);
        int n = 0;
        long now = System.currentTimeMillis();
        for (String line : hexLines.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            try {
                for (MapOps.Facts f : correlator.onMessage("link:" + link, "link:" + link, Tcap.decode(HexFormat.of().parseHex(line.trim())), now)) {
                    Observation.Builder o = Mapping.fromMap(f, null);
                    o.setAttribution(pub.attribution("probe", CollectionMode.PASSIVE, link, null, f.node(), o.getSourceKind().name()));
                    if (pub.publish(o)) {
                        n++;
                    }
                }
            } catch (RuntimeException ex) {
                pub.error("probe", link);
            }
        }
        return Map.of("published", n);
    }

    static ObservationSource source(String s, ObservationSource def) {
        if (s == null) {
            return def;
        }
        try {
            return ObservationSource.valueOf(s);
        } catch (IllegalArgumentException e) {
            return def;
        }
    }

    static String nz(String s) {
        return s == null ? "" : s;
    }
}
