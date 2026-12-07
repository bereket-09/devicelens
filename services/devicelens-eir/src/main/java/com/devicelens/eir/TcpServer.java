package com.devicelens.eir;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** One listener, one virtual thread per association (lab and TCP links; SCTP on the VM edge uses the same handlers). */
final class TcpServer {

    private static final Logger log = LoggerFactory.getLogger(TcpServer.class);

    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    private ServerSocket server;

    private com.devicelens.core.PeerGuard guard = new com.devicelens.core.PeerGuard(java.util.List.of(), 64);

    void guard(com.devicelens.core.PeerGuard g) {
        this.guard = g;
        if (g.openToAll()) {
            log.warn("EIR listener accepts any peer: set devicelens.eir.allowed-peers in production");
        }
    }

    void start(String name, int port, Consumer<Socket> handler) {
        try {
            server = new ServerSocket(port);
        } catch (IOException e) {
            throw new IllegalStateException("cannot listen on " + name + " port " + port, e);
        }
        pool.submit(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    if (!guard.admit(s.getInetAddress())) {
                        log.warn("{} refused peer {}", name, s.getInetAddress().getHostAddress());
                        s.close();
                        continue;
                    }
                    s.setTcpNoDelay(true);
                    pool.submit(() -> {
                        try {
                            handler.accept(s);
                        } finally {
                            guard.release();
                        }
                    });
                } catch (IOException e) {
                    if (!server.isClosed()) {
                        log.warn("{} accept failed", name, e);
                    }
                }
            }
        });
        log.info("{} listening on {}", name, port);
    }

    void stop() {
        try {
            if (server != null) {
                server.close();
            }
        } catch (IOException ignored) {
            // closing
        }
        pool.shutdownNow();
    }

    boolean running() {
        return server != null && !server.isClosed();
    }
}
