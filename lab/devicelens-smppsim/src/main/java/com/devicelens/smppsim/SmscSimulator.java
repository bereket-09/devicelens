package com.devicelens.smppsim;

import com.devicelens.signalling.smpp.Smpp;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A lean SMSC for the lab: accepts SMPP 3.4 binds, answers submit_sm with a message id, and after a
 * short delay sends a delivery receipt (DELIVRD, or UNDELIV/EXPIRED at the configured failure rate).
 * A small share of recipients reply "STOP" as MO messages, to exercise opt-out handling. Keeps the
 * last messages in memory for inspection; nothing is ever delivered to a real phone.
 */
@Component
public class SmscSimulator implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(SmscSimulator.class);

    public record Message(String id, String from, String to, int dataCoding, int parts, String text, long at, String stat) {
    }

    private final int port;
    private final double failRate, stopRate;
    private final int receiptDelayMs, throttlePerSec;
    private final MeterRegistry registry;
    private final ScheduledExecutorService timers = Executors.newScheduledThreadPool(2);
    private final AtomicLong ids = new AtomicLong(1_000_000);
    private final Deque<Message> recent = new ArrayDeque<>();
    private final Random rnd = new Random(7);
    private final AtomicInteger sessions = new AtomicInteger();
    private ServerSocket server;
    private volatile boolean running;

    public SmscSimulator(@Value("${smppsim.port:2775}") int port, @Value("${smppsim.fail-rate:0.03}") double failRate,
                         @Value("${smppsim.stop-rate:0.002}") double stopRate, @Value("${smppsim.receipt-delay-ms:300}") int receiptDelayMs,
                         @Value("${smppsim.throttle-per-sec:0}") int throttlePerSec, MeterRegistry registry) {
        this.port = port;
        this.failRate = failRate;
        this.stopRate = stopRate;
        this.receiptDelayMs = receiptDelayMs;
        this.throttlePerSec = throttlePerSec;
        this.registry = registry;
        registry.gauge("smppsim_sessions", sessions);
    }

    @Override
    public void start() {
        try {
            server = new ServerSocket(port);
        } catch (IOException e) {
            throw new IllegalStateException("cannot listen on SMPP port " + port, e);
        }
        running = true;
        Thread.ofPlatform().name("smpp-accept").start(() -> {
            while (running) {
                try {
                    Socket s = server.accept();
                    Thread.ofVirtual().start(() -> session(s));
                } catch (IOException e) {
                    if (running) {
                        log.warn("accept failed", e);
                    }
                }
            }
        });
        log.info("SMSC simulator listening on {} (fail {}%, STOP {}%)", port, failRate * 100, stopRate * 100);
    }

    void session(Socket s) {
        sessions.incrementAndGet();
        AtomicInteger seq = new AtomicInteger(1);
        long[] window = {0, 0};
        try (s; DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream())); OutputStream out = s.getOutputStream()) {
            byte[] h = new byte[4];
            boolean bound = false;
            while (true) {
                in.readFully(h);
                int len = Smpp.frameLength(h, 0);
                byte[] b = new byte[len];
                System.arraycopy(h, 0, b, 0, 4);
                in.readFully(b, 4, len - 4);
                Smpp.Pdu p = Smpp.decode(b);
                switch (p.commandId()) {
                    case Smpp.BIND_TRANSCEIVER, Smpp.BIND_TRANSMITTER, Smpp.BIND_RECEIVER -> {
                        bound = true;
                        write(out, Smpp.bindResp(p.commandId(), Smpp.ESME_ROK, p.sequence(), "DLSMSC"));
                        log.info("bind from {} as {}", s.getRemoteSocketAddress(), Smpp.bindFields(p.body())[0]);
                    }
                    case Smpp.SUBMIT_SM -> {
                        if (!bound) {
                            write(out, Smpp.submitResp(Smpp.ESME_RBINDFAIL, p.sequence(), null));
                            continue;
                        }
                        long sec = System.currentTimeMillis() / 1000;
                        if (window[0] != sec) {
                            window[0] = sec;
                            window[1] = 0;
                        }
                        if (throttlePerSec > 0 && ++window[1] > throttlePerSec) {
                            write(out, Smpp.submitResp(Smpp.ESME_RTHROTTLED, p.sequence(), null));
                            registry.counter("smppsim_submits_total", "result", "throttled").increment();
                            continue;
                        }
                        Smpp.Sm sm = Smpp.parseSm(p.body());
                        String id = Long.toHexString(ids.incrementAndGet());
                        write(out, Smpp.submitResp(Smpp.ESME_ROK, p.sequence(), id));
                        registry.counter("smppsim_submits_total", "result", "ok").increment();
                        String text = text(sm);
                        boolean fail = rnd.nextDouble() < failRate;
                        String stat = fail ? (rnd.nextBoolean() ? "UNDELIV" : "EXPIRED") : "DELIVRD";
                        remember(new Message(id, sm.source(), sm.destination(), sm.dataCoding(), 1, text, System.currentTimeMillis(), stat));
                        if (sm.registeredDelivery() != 0) {
                            timers.schedule(() -> receipt(out, seq, sm, id, stat, text), receiptDelayMs + rnd.nextInt(Math.max(1, receiptDelayMs)), TimeUnit.MILLISECONDS);
                        }
                        if (!fail && rnd.nextDouble() < stopRate) {
                            timers.schedule(() -> mo(out, seq, sm.destination(), sm.source(), "STOP"), receiptDelayMs * 3L, TimeUnit.MILLISECONDS);
                        }
                    }
                    case Smpp.ENQUIRE_LINK -> write(out, Smpp.encode(Smpp.ENQUIRE_LINK | Smpp.RESP, 0, p.sequence(), new byte[0]));
                    case Smpp.UNBIND -> {
                        write(out, Smpp.encode(Smpp.UNBIND | Smpp.RESP, 0, p.sequence(), new byte[0]));
                        return;
                    }
                    default -> {
                        if (!p.isResp()) {
                            write(out, Smpp.encode(Smpp.GENERIC_NACK, Smpp.ESME_RINVCMDID, p.sequence(), new byte[0]));
                        }
                    }
                }
            }
        } catch (IOException e) {
            log.debug("session closed: {}", e.getMessage());
        } finally {
            sessions.decrementAndGet();
        }
    }

    static String text(Smpp.Sm sm) {
        byte[] m = sm.shortMessage();
        int off = (sm.esmClass() & 0x40) != 0 && m.length > 0 ? 1 + (m[0] & 0xFF) : 0;
        byte[] body = java.util.Arrays.copyOfRange(m, Math.min(off, m.length), m.length);
        return switch (sm.dataCoding()) {
            case 8 -> new String(body, StandardCharsets.UTF_16BE);
            case 0 -> Smpp.decodeGsm7(body);
            default -> "[binary " + m.length + " bytes]";
        };
    }

    void receipt(OutputStream out, AtomicInteger seq, Smpp.Sm sm, String id, String stat, String text) {
        byte[] r = Smpp.receipt(id, stat, "DELIVRD".equals(stat) ? "000" : "001", text).getBytes(StandardCharsets.ISO_8859_1);
        Smpp.Sm dlr = new Smpp.Sm("", 1, 1, sm.destination(), sm.srcTon(), sm.srcNpi(), sm.source(), 0x04, 0, 0, 0, 0, r, null);
        try {
            write(out, Smpp.sm(Smpp.DELIVER_SM, seq.incrementAndGet(), dlr));
            registry.counter("smppsim_receipts_total", "stat", stat).increment();
        } catch (IOException ignored) {
            // session gone
        }
    }

    void mo(OutputStream out, AtomicInteger seq, String from, String to, String text) {
        Smpp.Sm mo = new Smpp.Sm("", 1, 1, from, 0, 0, to, 0, 0, 0, 0, 0, Smpp.gsm7(text), null);
        try {
            write(out, Smpp.sm(Smpp.DELIVER_SM, seq.incrementAndGet(), mo));
            registry.counter("smppsim_mo_total").increment();
        } catch (IOException ignored) {
            // session gone
        }
    }

    static void write(OutputStream out, byte[] b) throws IOException {
        synchronized (out) {
            out.write(b);
            out.flush();
        }
    }

    synchronized void remember(Message m) {
        recent.addFirst(m);
        while (recent.size() > 500) {
            recent.removeLast();
        }
    }

    public synchronized List<Message> recent(int n) {
        return recent.stream().limit(n).toList();
    }

    public Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sessions", sessions.get());
        m.put("lastMessageId", Long.toHexString(ids.get()));
        m.put("failRate", failRate);
        m.put("stopRate", stopRate);
        return m;
    }

    @Override
    public void stop() {
        running = false;
        try {
            server.close();
        } catch (Exception ignored) {
            // closing
        }
        timers.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
