package com.devicelens.lab;

import com.devicelens.core.Keys;
import com.devicelens.core.Topics;
import com.devicelens.lab.Scenario.Op;
import com.devicelens.proto.v1.CollectionMode;
import com.devicelens.proto.v1.Location;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.ObservationContext;
import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.ProvisioningChange;
import com.devicelens.proto.v1.Rat;
import com.devicelens.proto.v1.SourceAttribution;
import com.devicelens.signalling.diameter.Diameter;
import com.devicelens.signalling.diameter.DiameterMessages;
import com.devicelens.signalling.m3ua.M3ua;
import com.devicelens.signalling.map.MapOps;
import com.devicelens.signalling.map.Tcap;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/** Renders scenario operations onto each feed type. */
public final class Emitters {

    private Emitters() {
    }

    /** One feed. Implementations are used from a single generator thread each. */
    public interface Emitter extends AutoCloseable {
        void emit(Op op) throws Exception;

        default void flush() throws Exception {
        }

        @Override
        default void close() throws Exception {
        }
    }

    static Rat rat(int r) {
        return switch (r) {
            case 1 -> Rat.GERAN;
            case 2 -> Rat.UTRAN;
            case 3 -> Rat.EUTRAN;
            case 4 -> Rat.NR;
            default -> Rat.RAT_UNSPECIFIED;
        };
    }

    static String tai(int area) {
        return "00f110" + String.format("%04x", area);
    }

    static String uli(int area, String imsi) {
        return "82" + tai(area) + "00f110" + String.format("%08x", Math.abs(imsi.hashCode()) % 0x0FFFFFFF);
    }

    // ---------------------------------------------------------------------------- Kafka (direct)

    /** Writes observations straight to dmc.obs.raw: the high-volume path for load tests. */
    public static final class KafkaEmitter implements Emitter {
        private final KafkaTemplate<String, byte[]> kafka;
        private final String tenant;

        private long windowStart = System.currentTimeMillis(), count, withMsisdn, withImei;

        public KafkaEmitter(KafkaTemplate<String, byte[]> kafka, String tenant) {
            this.kafka = kafka;
            this.tenant = tenant;
        }

        @Override
        public void emit(Op op) {
            Observation o = observation(op, tenant, "labgen-kafka");
            kafka.send(new ProducerRecord<>(Topics.OBS_RAW.name(), Keys.subject(tenant, op.imsi()), o.toByteArray()));
            count++;
            if (!o.getMsisdn().isEmpty()) {
                withMsisdn++;
            }
            if (!o.getImeiRaw().isEmpty()) {
                withImei++;
            }
        }

        /** Reports like a collector every 10 s, so the pipeline views show this feed's rate and completeness. */
        @Override
        public void flush() {
            long now = System.currentTimeMillis();
            if (now - windowStart >= 10_000) {
                com.devicelens.proto.v1.CollectorStats st = com.devicelens.proto.v1.CollectorStats.newBuilder().setCollectorId("labgen-kafka").setSite("lab")
                        .setAdapter("labgen").setLink("direct to dmc.obs.raw").setWindowStartMs(windowStart).setWindowMs((int) (now - windowStart))
                        .setReceived(count).setPublished(count).setWithImsi(count).setWithMsisdn(withMsisdn).setWithImei(withImei).build();
                kafka.send(new ProducerRecord<>(Topics.COLLECTOR_STATS.name(), "labgen-kafka", st.toByteArray()));
                windowStart = now;
                count = withMsisdn = withImei = 0;
            }
        }
    }

    static Observation observation(Op op, String tenant, String collector) {
        long now = System.currentTimeMillis();
        ObservationSource src = switch (op.kind()) {
            case ATTACH_4G -> ObservationSource.S6A_ULR;
            case ATTACH_2G3G -> ObservationSource.MAP_UPDATE_GPRS_LOCATION;
            case DATA_SESSION -> ObservationSource.GY_CCR;
            case SMS_ROUTING -> ObservationSource.MAP_SRI_SM;
            case CHECK_IMEI -> ObservationSource.MAP_CHECK_IMEI;
            case PROVISIONING -> ObservationSource.PROVISIONING;
        };
        Observation.Builder o = Observation.newBuilder().setId(UUID.randomUUID().toString()).setTenant(tenant).setImsi(op.imsi())
                .setMsisdn(op.msisdn() == null ? "" : op.msisdn()).setSourceKind(src).setRat(rat(op.rat())).setObservedAtMs(now).setReceivedAtMs(now);
        if (op.imei14() != null) {
            boolean sv = op.kind() == Scenario.Kind.ATTACH_4G || op.kind() == Scenario.Kind.ATTACH_2G3G;
            o.setImeiRaw(sv ? op.imei14() + op.sv() : Population.withCheckDigit(op.imei14())).setCheckDigitPresent(!sv && op.kind() != Scenario.Kind.CHECK_IMEI);
        }
        ObservationContext.Builder c = ObservationContext.newBuilder().setRoaming(op.roaming()).setVisitedPlmn(op.roaming() ? "60101" : "00101")
                .setLocation(Location.newBuilder().setMcc("636").setMnc("01").setArea(tai(op.area())).setKind("TAI"));
        if (op.provisioning() != null) {
            c.setProvisioningChange(ProvisioningChange.valueOf(op.provisioning()));
        }
        if (op.iccid() != null) {
            c.setIccid(op.iccid());
        }
        return o.setContext(c).setAttribution(SourceAttribution.newBuilder().setCollectorId(collector).setSite("lab").setAdapter("labgen")
                .setMode(CollectionMode.FEED).setLink(op.label()).setNode("mme-" + (op.area() % 4)).setInterface(src.name())).build();
    }

    // ------------------------------------------------------------------------------ HTTP feed

    /** Batches generic observations to the collector's HTTP feed. */
    public static final class HttpEmitter implements Emitter {
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        private final ObjectMapper json = new ObjectMapper();
        private final String url, key;
        private final List<Map<String, Object>> batch = new ArrayList<>();

        public HttpEmitter(String collectorUrl, String key) {
            this.url = collectorUrl + "/ingest/observations?feed=labgen-http";
            this.key = key;
        }

        @Override
        public void emit(Op op) throws Exception {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("imsi", op.imsi());
            m.put("msisdn", op.msisdn());
            if (op.imei14() != null) {
                m.put("imei", Population.withCheckDigit(op.imei14()));
                m.put("checkDigit", true);
            }
            m.put("rat", rat(op.rat()).name());
            m.put("source", op.kind() == Scenario.Kind.PROVISIONING ? "PROVISIONING" : "API");
            m.put("area", tai(op.area()));
            m.put("roaming", op.roaming());
            m.put("provisioning", op.provisioning());
            m.put("iccid", op.iccid());
            m.put("link", op.label());
            batch.add(m);
            if (batch.size() >= 500) {
                flush();
            }
        }

        @Override
        public void flush() throws Exception {
            if (batch.isEmpty()) {
                return;
            }
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json").header("X-Ingest-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(batch))).build(), HttpResponse.BodyHandlers.ofString());
            batch.clear();
            if (r.statusCode() != 200) {
                throw new IllegalStateException("collector HTTP feed answered " + r.statusCode());
            }
        }
    }

    // -------------------------------------------------------------------- Diameter mirror (DRA)

    /** Streams S6a ULR/ULA and Gy CCR copies to the collector's Diameter mirror port, as a DRA copy hook would. */
    public static final class DiameterEmitter implements Emitter {
        private final Socket s;
        private final OutputStream out;
        private final AtomicLong hbh = new AtomicLong(1);

        public DiameterEmitter(String host, int port) throws IOException {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), 3000);
            s.setTcpNoDelay(false);
            out = new java.io.BufferedOutputStream(s.getOutputStream(), 1 << 16);
            out.write(DiameterMessages.cer(0, "dra.lab.devicelens", "lab.devicelens", "127.0.0.1", Diameter.APP_S6A, Diameter.APP_CREDIT_CONTROL));
            out.flush();
            Thread.ofVirtual().start(this::drain);
        }

        void drain() {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()))) {
                byte[] buf = new byte[4096];
                while (in.read(buf) >= 0) {
                    // answers to CER / DWR are not needed
                }
            } catch (IOException ignored) {
                // closed
            }
        }

        @Override
        public void emit(Op op) throws IOException {
            int h = (int) hbh.incrementAndGet();
            String session = "mme.lab;" + h + ";" + op.imsi();
            switch (op.kind()) {
                case ATTACH_4G, CHECK_IMEI -> {
                    out.write(DiameterMessages.ulr(h, session, "mme" + (op.area() % 4) + ".lab", "lab", op.imsi(), op.imei14(), Scenario.sv(op.imei14()),
                            op.rat() == 4 ? 1009 : 1004, op.roaming() ? "06f110" : "00f110"));
                    if (op.msisdn() != null && !op.msisdn().isEmpty()) {
                        out.write(DiameterMessages.ula(h, session, "hss.lab", "lab", op.msisdn()));
                    }
                }
                case DATA_SESSION -> out.write(DiameterMessages.gyCcr(h, "pgw.lab;" + h, "pgw.lab", "lab", 1, 0, op.msisdn(), op.imsi(),
                        op.imei14() + (Scenario.sv(op.imei14())), "internet", "10.20." + (h % 250) + "." + (h % 200 + 1),
                        (byte) (op.rat() == 4 ? 10 : op.rat() == 3 ? 6 : op.rat() == 2 ? 1 : 2), "00101", uli(op.area(), op.imsi())));
                default -> {
                    // 2G/3G and SMS go over MAP; provisioning over files/HTTP
                }
            }
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.flush();
            s.close();
        }
    }

    // ----------------------------------------------------------------------- M3UA mirror (STP)

    /** Streams MAP dialogs (UL/UGL + ISD, SRI-SM + result, CheckIMEI) as M3UA DATA, like an STP copy port. */
    public static final class M3uaEmitter implements Emitter {
        private final Socket s;
        private final OutputStream out;
        private long tid = 0x10000;

        public M3uaEmitter(String host, int port) throws IOException {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), 3000);
            out = new java.io.BufferedOutputStream(s.getOutputStream(), 1 << 16);
            out.write(M3ua.encode(M3ua.CLASS_ASPSM, M3ua.ASPUP, new byte[0]));
            out.write(M3ua.encode(M3ua.CLASS_ASPTM, M3ua.ASPAC, new byte[0]));
            out.flush();
            Thread.ofVirtual().start(() -> {
                try (var in = s.getInputStream()) {
                    byte[] b = new byte[4096];
                    while (in.read(b) >= 0) {
                        // acks
                    }
                } catch (IOException ignored) {
                    // closed
                }
            });
        }

        void data(String calling, String called, byte[] tcap) throws IOException {
            out.write(M3ua.dataMessage(2, 1, calling, 7, called, 6, tcap));
        }

        @Override
        public void emit(Op op) throws IOException {
            long otid = ++tid, hlrTid = ++tid;
            String vlr = "9999000" + String.format("%05d", 100 + op.area() % 8), hlr = "999900000001";
            switch (op.kind()) {
                case ATTACH_2G3G, ATTACH_4G -> {
                    byte[] arg = op.rat() == 1 || op.rat() == 2 && (otid % 2 == 0)
                            ? MapOps.updateLocationArg(op.imsi(), vlr, vlr, op.imei14() + (Scenario.sv(op.imei14())))
                            : MapOps.updateGprsLocationArg(op.imsi(), vlr, op.imei14() + (Scenario.sv(op.imei14())), op.rat() == 1 ? 1 : 0);
                    int opc = op.rat() == 1 || op.rat() == 2 && (otid % 2 == 0) ? MapOps.UPDATE_LOCATION : MapOps.UPDATE_GPRS_LOCATION;
                    data(vlr, hlr, Tcap.begin(otid, Tcap.invoke(1, opc, arg)));
                    if (op.msisdn() != null && !op.msisdn().isEmpty()) {
                        data(hlr, vlr, Tcap.cont(hlrTid, otid, Tcap.invoke(2, MapOps.INSERT_SUBSCRIBER_DATA, MapOps.insertSubscriberDataArg(null, op.msisdn()))));
                    }
                }
                case SMS_ROUTING -> {
                    data("999900000099", hlr, Tcap.begin(otid, Tcap.invoke(1, MapOps.SRI_FOR_SM, MapOps.sriForSmArg(op.msisdn(), "999900000099"))));
                    data(hlr, "999900000099", Tcap.end(otid, Tcap.returnResultLast(1, MapOps.SRI_FOR_SM, MapOps.sriForSmRes(op.imsi(), vlr))));
                }
                case CHECK_IMEI -> data(vlr, "999900000050", Tcap.begin(otid, Tcap.invoke(1, MapOps.CHECK_IMEI,
                        MapOps.checkImeiArg(Population.withCheckDigit(op.imei14()), op.imsi()))));
                default -> {
                }
            }
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.flush();
            s.close();
        }
    }

    // ------------------------------------------------------------------------- EIR (S13 inline)

    /** Sends S13 ECRs to the EIR Gateway and waits for each ECA: measures inline answer latency. */
    public static final class EirEmitter implements Emitter {
        private final Socket s;
        private final OutputStream out;
        private final DataInputStream in;
        private int hbh = 1;
        public final LongAdder white = new LongAdder(), grey = new LongAdder(), black = new LongAdder();
        public final LongAdder latencyMicros = new LongAdder(), answers = new LongAdder();

        public EirEmitter(String host, int port) throws IOException {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), 3000);
            s.setTcpNoDelay(true);
            out = s.getOutputStream();
            in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            out.write(DiameterMessages.cer(0, "mme.lab", "lab", "127.0.0.1", Diameter.APP_S13));
            read();
        }

        byte[] read() throws IOException {
            byte[] h = new byte[4];
            in.readFully(h);
            int len = Diameter.frameLength(h, 0, 4);
            byte[] m = new byte[len];
            System.arraycopy(h, 0, m, 0, 4);
            in.readFully(m, 4, len - 4);
            return m;
        }

        @Override
        public void emit(Op op) throws IOException {
            if (op.imei14() == null) {
                return;
            }
            long t0 = System.nanoTime();
            out.write(DiameterMessages.ecr(++hbh, "mme.lab;eir;" + hbh, "mme.lab", "lab", op.imsi(), op.imei14(), Scenario.sv(op.imei14())));
            Diameter.Message a = Diameter.decode(read());
            latencyMicros.add((System.nanoTime() - t0) / 1000);
            answers.increment();
            long status = a.avps().stream().filter(x -> x.code() == Diameter.EQUIPMENT_STATUS).mapToLong(Diameter.Avp::u32).findFirst().orElse(0);
            (status == 1 ? black : status == 2 ? grey : white).increment();
        }

        @Override
        public void close() throws IOException {
            s.close();
        }
    }
}
