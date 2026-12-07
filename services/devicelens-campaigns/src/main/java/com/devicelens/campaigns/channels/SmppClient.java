package com.devicelens.campaigns.channels;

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
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * One SMPP 3.4 transceiver session to the SMSC with a send window (backpressure), enquire_link
 * keep-alive and automatic rebind. Delivery receipts and MO messages (e.g. "STOP") arrive as
 * deliver_sm and are handed to the registered listeners.
 */
@Component
public class SmppClient implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(SmppClient.class);

    /** Submit never left this process (not bound / not connected): safe to retry. */
    public static final int NOT_SENT = -2;
    /** Submit was written but no response came: the SMSC may have accepted it. */
    public static final int NO_ANSWER = -1;

    /** Outcome of one submit_sm. */
    public record SubmitResult(int status, String messageId) {
        public boolean ok() {
            return status == Smpp.ESME_ROK;
        }
    }

    private final String host;
    private final int port;
    private final String systemId;
    private final String password;
    private final boolean enabled;
    private final Semaphore window;
    private final MeterRegistry registry;
    private final AtomicInteger seq = new AtomicInteger(1);
    private final Map<Integer, CompletableFuture<SubmitResult>> pending = new ConcurrentHashMap<>();
    private volatile BiConsumer<String, Map<String, String>> receiptListener = (id, r) -> { };
    private volatile BiConsumer<String, String> moListener = (from, text) -> { };
    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile boolean bound;
    private volatile boolean running;

    public SmppClient(@Value("${devicelens.smpp.host:localhost}") String host, @Value("${devicelens.smpp.port:2775}") int port,
                      @Value("${devicelens.smpp.system-id:devicelens}") String systemId, @Value("${devicelens.smpp.password:lab}") String password,
                      @Value("${devicelens.smpp.window:64}") int window, @Value("${devicelens.smpp.enabled:true}") boolean enabled,
                      MeterRegistry registry) {
        this.host = host;
        this.port = port;
        this.systemId = systemId;
        this.password = password;
        this.enabled = enabled;
        this.window = new Semaphore(window);
        this.registry = registry;
        registry.gauge("devicelens_smpp_bound", this, c -> c.bound ? 1 : 0);
        registry.gauge("devicelens_smpp_inflight", pending, Map::size);
    }

    public void onReceipt(BiConsumer<String, Map<String, String>> l) {
        this.receiptListener = l;
    }

    public void onMo(BiConsumer<String, String> l) {
        this.moListener = l;
    }

    public boolean bound() {
        return bound;
    }

    @Override
    public void start() {
        if (!enabled) {
            return;
        }
        running = true;
        Thread.ofVirtual().name("smpp-session").start(this::session);
        Thread.ofVirtual().name("smpp-enquire").start(() -> {
            while (running) {
                try {
                    Thread.sleep(30_000);
                    if (bound) {
                        write(Smpp.encode(Smpp.ENQUIRE_LINK, 0, seq.getAndIncrement(), new byte[0]));
                    }
                } catch (Exception e) {
                    if (e instanceof InterruptedException) {
                        return;
                    }
                }
            }
        });
    }

    void session() {
        long backoff = 1000;
        while (running) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, port), 5000);
                s.setTcpNoDelay(true);
                s.setSoTimeout(75_000);   // enquire_link every 30 s: silence beyond this means a dead link
                socket = s;
                out = s.getOutputStream();
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536));
                write(Smpp.bind(Smpp.BIND_TRANSCEIVER, seq.getAndIncrement(), systemId, password, "DL"));
                byte[] hdr = new byte[4];
                while (running) {
                    in.readFully(hdr);
                    int len = Smpp.frameLength(hdr, 0);
                    if (len < 16 || len > 64 * 1024) {
                        throw new IOException("bad SMPP length " + len);
                    }
                    byte[] b = new byte[len];
                    System.arraycopy(hdr, 0, b, 0, 4);
                    in.readFully(b, 4, len - 4);
                    try {
                        handle(Smpp.decode(b));
                    } catch (IOException e) {
                        throw e;
                    } catch (RuntimeException e) {
                        // a malformed PDU or a listener failure must not end the session
                        log.warn("SMPP PDU handling failed: {}", e.toString());
                    }
                    backoff = 1000;
                }
            } catch (IOException e) {
                if (running) {
                    log.warn("SMPP session to {}:{} lost: {} (retry in {} ms)", host, port, e.getMessage(), backoff);
                }
            } finally {
                bound = false;
                failPending(NO_ANSWER);
            }
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException ie) {
                return;
            }
            backoff = Math.min(30_000, backoff * 2);
        }
    }

    void handle(Smpp.Pdu p) throws IOException {
        switch (p.commandId()) {
            case Smpp.BIND_TRANSCEIVER | Smpp.RESP -> {
                bound = p.status() == Smpp.ESME_ROK;
                log.info("SMPP bind to {}:{} as {}: status {}", host, port, systemId, p.status());
                if (!bound) {
                    throw new IOException("bind refused with status " + p.status());
                }
            }
            case Smpp.SUBMIT_SM | Smpp.RESP -> {
                CompletableFuture<SubmitResult> f = pending.remove(p.sequence());
                if (f != null) {
                    window.release();
                    f.complete(new SubmitResult(p.status(), Smpp.messageId(p.body())));
                }
            }
            case Smpp.DELIVER_SM -> {
                Smpp.Sm sm = Smpp.parseSm(p.body());
                // Persist first, acknowledge after: a STOP or receipt that could not be stored is refused
                // (ESME_RSYSERR) so the SMSC redelivers it. Off the reader thread: submit_resp keep flowing.
                Thread.ofVirtual().name("smpp-deliver").start(() -> {
                    int status = Smpp.ESME_ROK;
                    try {
                        if ((sm.esmClass() & 0x3C) == 0x04) {
                            Map<String, String> r = Smpp.parseReceipt(new String(sm.shortMessage(), StandardCharsets.ISO_8859_1));
                            registry.counter("devicelens_smpp_receipts_total", "stat", r.getOrDefault("stat", "?")).increment();
                            receiptListener.accept(r.get("id"), r);
                        } else {
                            String text = sm.dataCoding() == 8 ? new String(sm.shortMessage(), StandardCharsets.UTF_16BE) : Smpp.decodeGsm7(sm.shortMessage());
                            moListener.accept(sm.source(), text);
                        }
                    } catch (RuntimeException e) {
                        status = Smpp.ESME_RSYSERR;
                        registry.counter("devicelens_smpp_deliver_refused_total").increment();
                        log.warn("deliver_sm not stored, refused for redelivery: {}", e.toString());
                    }
                    try {
                        write(Smpp.encode(Smpp.DELIVER_SM | Smpp.RESP, status, p.sequence(), new byte[]{0}));
                    } catch (IOException e) {
                        log.debug("deliver_sm_resp not written: {}", e.getMessage());
                    }
                });
            }
            case Smpp.ENQUIRE_LINK -> write(Smpp.encode(Smpp.ENQUIRE_LINK | Smpp.RESP, 0, p.sequence(), new byte[0]));
            case Smpp.UNBIND -> {
                write(Smpp.encode(Smpp.UNBIND | Smpp.RESP, 0, p.sequence(), new byte[0]));
                throw new IOException("SMSC unbound");
            }
            default -> {
                // enquire_link_resp, generic_nack: nothing to do
            }
        }
    }

    synchronized void write(byte[] b) throws IOException {
        OutputStream o = out;
        if (o == null) {
            throw new IOException("not connected");
        }
        o.write(b);
        o.flush();
    }

    /** Submits one part; blocks for a window slot up to 5 s (backpressure), then for the response. */
    public SubmitResult submit(Smpp.Sm sm) {
        if (!bound) {
            return new SubmitResult(NOT_SENT, null);
        }
        try {
            if (!window.tryAcquire(5, TimeUnit.SECONDS)) {
                return new SubmitResult(Smpp.ESME_RTHROTTLED, null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new SubmitResult(NOT_SENT, null);
        }
        int s = seq.getAndIncrement();
        CompletableFuture<SubmitResult> f = new CompletableFuture<>();
        pending.put(s, f);
        try {
            write(Smpp.sm(Smpp.SUBMIT_SM, s, sm));
        } catch (IOException e) {
            if (pending.remove(s) != null) {
                window.release();
            }
            return new SubmitResult(NOT_SENT, null);
        }
        try {
            SubmitResult r = f.get(10, TimeUnit.SECONDS);
            registry.counter("devicelens_smpp_submits_total", "status", String.valueOf(r.status())).increment();
            return r;
        } catch (Exception e) {
            if (pending.remove(s) != null) {
                window.release();
            }
            return new SubmitResult(NO_ANSWER, null);
        }
    }

    void failPending(int status) {
        pending.forEach((k, f) -> {
            if (pending.remove(k) != null) {
                window.release();
                f.complete(new SubmitResult(status, null));
            }
        });
    }

    @Override
    public void stop() {
        running = false;
        try {
            if (bound) {
                write(Smpp.encode(Smpp.UNBIND, 0, seq.getAndIncrement(), new byte[0]));
            }
            if (socket != null) {
                socket.close();
            }
        } catch (IOException ignored) {
            // closing
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
