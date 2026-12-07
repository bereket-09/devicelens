package com.devicelens.intelligence.ingest;

import com.devicelens.proto.v1.DeviceEvent;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Server-sent events fan-out for the console's live event feed (bounded: newest wins under load). */
@Component
public class LiveEvents {

    private final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    /** Concurrent live-stream viewers; beyond this a new viewer gets 503 instead of exhausting threads/memory. */
    static final int MAX_STREAMS = 200;

    public SseEmitter subscribe() {
        if (emitters.size() >= MAX_STREAMS) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "too many live streams open; close another console tab");
        }
        SseEmitter e = new SseEmitter(0L);
        emitters.add(e);
        e.onCompletion(() -> emitters.remove(e));
        e.onTimeout(() -> emitters.remove(e));
        e.onError(t -> emitters.remove(e));
        try {
            // commit the response now: on a quiet network the first event may be minutes away, and until bytes
            // flow neither the gateway nor the browser sees the stream as open
            e.send(SseEmitter.event().comment("connected").reconnectTime(5_000));
        } catch (IOException | IllegalStateException x) {
            emitters.remove(e);
        }
        return e;
    }

    /** Keep-alive every 15 s: idle proxies do not cut the stream, and dead clients are dropped. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 15_000)
    public void heartbeat() {
        for (SseEmitter e : emitters) {
            try {
                e.send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException x) {
                emitters.remove(e);
            }
        }
    }

    public void publish(DeviceEvent ev) {
        if (emitters.isEmpty()) {
            return;
        }
        Map<String, Object> m = com.devicelens.intelligence.api.Views.event(StreamIngest.eventRow(ev));
        for (SseEmitter e : emitters) {
            try {
                e.send(SseEmitter.event().name("event").data(m, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException x) {
                emitters.remove(e);
            }
        }
    }
}
