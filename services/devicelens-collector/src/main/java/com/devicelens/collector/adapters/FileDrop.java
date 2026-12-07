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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Drop-folder adapters for batch sources:
 * <ul>
 *   <li>records/*.csv — call and data records: header {@code ts,imsi,msisdn,imei,rat,node,area,cell}</li>
 *   <li>provisioning/*.csv — HLR/HSS or SIM-inventory changes: header {@code ts,change,imsi,msisdn,iccid}
 *       ({@code change} = SIM_REPLACED, NUMBER_ASSIGNED, NUMBER_RELEASED, PORTED_IN, PORTED_OUT,
 *       SUBSCRIPTION_CREATED, SUBSCRIPTION_TERMINATED, or empty for a full export row)</li>
 * </ul>
 * Columns are matched by header name, so extra columns are ignored. Processed files move to {@code done/},
 * unreadable ones to {@code failed/}.
 */
@Component
public class FileDrop {

    private static final Logger log = LoggerFactory.getLogger(FileDrop.class);

    private final Publisher pub;
    private final CollectorProperties.Files cfg;

    public FileDrop(Publisher pub, CollectorProperties props) {
        this.pub = pub;
        this.cfg = props.files();
    }

    @Scheduled(fixedDelayString = "${devicelens.collector.files.scan-seconds:5}000")
    public void scan() {
        if (!cfg.enabled()) {
            return;
        }
        process(Path.of(cfg.recordsDir()), false);
        process(Path.of(cfg.provisioningDir()), true);
    }

    void process(Path dir, boolean provisioning) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.csv")) {
            for (Path f : files) {
                // only complete files: unchanged for 10 s (writers should still upload as .tmp and rename)
                if (System.currentTimeMillis() - Files.getLastModifiedTime(f).toMillis() < 10_000) {
                    continue;
                }
                Path target;
                try {
                    int n = load(f, provisioning);
                    target = dir.resolve("done");
                    log.info("{}: {} rows from {}", provisioning ? "provisioning" : "records", n, f.getFileName());
                } catch (Exception e) {
                    log.warn("cannot read {}: {}", f, e.getMessage());
                    target = dir.resolve("failed");
                }
                Files.createDirectories(target);
                String stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-").format(java.time.LocalDateTime.now());
                Files.move(f, target.resolve(stamp + f.getFileName()), StandardCopyOption.ATOMIC_MOVE);
            }
        } catch (IOException e) {
            log.warn("scan of {} failed: {}", dir, e.getMessage());
        }
    }

    /**
     * Two streaming passes, constant memory however large the file: the first only validates (a bad row
     * rejects the whole file, nothing half-published), the second publishes.
     */
    int load(Path f, boolean provisioning) throws IOException {
        load(f, provisioning, false);
        return load(f, provisioning, true);
    }

    int load(Path f, boolean provisioning, boolean publish) throws IOException {
        int n = 0;
        String link = (provisioning ? "provisioning:" : "records:") + f.getFileName();
        try (BufferedReader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            String header = r.readLine();
            if (header == null) {
                return 0;
            }
            String[] cols = header.replace("﻿", "").toLowerCase().split(",");
            Map<String, Integer> idx = new HashMap<>();
            for (int i = 0; i < cols.length; i++) {
                idx.put(cols[i].trim(), i);
            }
            String line;
            int lineNo = 1;
            while ((line = r.readLine()) != null) {
                lineNo++;
                if (line.isBlank()) {
                    continue;
                }
                String[] v = line.split(",", -1);
                Observation.Builder o = Observation.newBuilder()
                        .setSourceKind(provisioning ? ObservationSource.PROVISIONING : ObservationSource.RECORD_FILE)
                        .setImsi(get(v, idx, "imsi")).setMsisdn(get(v, idx, "msisdn").replace("+", "")).setImeiRaw(get(v, idx, "imei"))
                        .setCheckDigitPresent(get(v, idx, "imei").length() == 15)
                        .setRat(Mapping.rat(get(v, idx, "rat")));
                String ts = get(v, idx, "ts");
                ObservationContext.Builder c = ObservationContext.newBuilder().setIccid(get(v, idx, "iccid"));
                String change = get(v, idx, "change");
                try {
                    if (!ts.isEmpty()) {
                        o.setObservedAtMs(ts.matches("\\d+") ? Long.parseLong(ts) : Instant.parse(ts).toEpochMilli());
                    }
                    if (!change.isEmpty()) {
                        c.setProvisioningChange(ProvisioningChange.valueOf(change));
                    }
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException("line " + lineNo + ": " + e.getMessage());
                }
                if (!get(v, idx, "area").isEmpty() || !get(v, idx, "cell").isEmpty()) {
                    c.setLocation(Location.newBuilder().setArea(get(v, idx, "area")).setCell(get(v, idx, "cell")).setServingNode(get(v, idx, "node")));
                }
                o.setContext(c).setAttribution(pub.attribution(provisioning ? "provisioning" : "files", CollectionMode.BATCH, link,
                        null, get(v, idx, "node"), o.getSourceKind().name()));
                if (publish) {
                    pub.publish(o);
                }
                n++;
            }
        }
        return n;
    }

    private static String get(String[] v, Map<String, Integer> idx, String col) {
        Integer i = idx.get(col);
        return i == null || i >= v.length ? "" : v[i].trim();
    }
}
