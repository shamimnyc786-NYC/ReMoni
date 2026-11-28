package com.shamim.remotemonitor.host.direct;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import com.shamim.remotemonitor.host.HostController;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hosts a direct TCP channel for the viewer, bypassing the relay.
 * If the viewer cannot reach us, the normal relay client remains active.
 */
public final class DirectServer {
    private static final String TAG = "RemoteMonitorDirect";
    private static final int DEFAULT_PORT = 8888;
    private static DirectServer instance;

    private final Context ctx;
    private ServerSocket server;
    private Thread acceptThread;
    private volatile boolean running;
    private ExecutorService clientWorkerPool;

    private DirectServer(Context c) { ctx = c.getApplicationContext(); }

    public static synchronized DirectServer get(Context c) {
        if (instance == null) instance = new DirectServer(c);
        return instance;
    }

    public void start() {
        if (running) return;
        if (clientWorkerPool == null || clientWorkerPool.isShutdown()) {
            clientWorkerPool = Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "remotemonitor-direct-worker");
                t.setDaemon(true);
                return t;
            });
        }
        // Try primary port, then fallbacks. Port 8888 may be occupied by other apps
        // (e.g. AirDroid) on some devices; direct mode is best-effort and relay remains active.
        // Extended port range with jitter detection to avoid port flapping.
        int[] ports = {DEFAULT_PORT, 8889, 18888, 28888, 38888, 48888, 58888};
        Exception last = null;
        long lastFailTime = 0;
        for (int p : ports) {
            try {
                server = new ServerSocket(p);
                running = true;
                acceptThread = new Thread(this::acceptLoop, "remotemonitor-direct-server");
                acceptThread.start();
                Log.i(TAG, "direct TCP server listening on " + p + (p != DEFAULT_PORT ? " (fallback from " + DEFAULT_PORT + ")" : ""));
                return;
            } catch (Exception e) {
                last = e;
                long now = SystemClock.elapsedRealtime();
                // Log jitter detection: avoid blaming same port too quickly
                if (now - lastFailTime > 2000) {
                    Log.w(TAG, "direct server bind failed on " + p + ": " + e.getMessage());
                    lastFailTime = now;
                }
                try { if (server != null) { server.close(); server = null; } } catch (Exception ignored) { }
            }
        }
        Log.w(TAG, "cannot start direct server on any port; direct mode unavailable, relay path still active. last=" + last);
    }

    public void stop() {
        running = false;
        if (server != null) {
            try { server.close(); } catch (Exception ignored) { }
        }
        server = null;
        acceptThread = null;
        if (clientWorkerPool != null) {
            clientWorkerPool.shutdownNow();
            clientWorkerPool = null;
        }
        Log.i(TAG, "direct TCP server stopped");
    }

    public boolean isRunning() { return running; }

    private void acceptLoop() {
        while (running && server != null) {
            try {
                final Socket socket = server.accept();
                ExecutorService pool = clientWorkerPool;
                if (pool != null && !pool.isShutdown()) {
                    pool.execute(() -> handle(socket));
                } else {
                    try {
                        socket.close();
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception e) {
                if (running) Log.w(TAG, "accept error: " + e);
            }
        }
    }

    private void handle(Socket socket) {
        BufferedReader reader = null;
        BufferedWriter writer = null;
        try {
            socket.setSoTimeout(8000);
            reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            String hello = reader.readLine();
            socket.setSoTimeout(0);
            if (hello == null) {
                socket.close();
                return;
            }
            JSONObject obj = new JSONObject(hello);
            String role = obj.optString("role", "");
            Log.i(TAG, "direct connection role=" + role);
            if (!"viewer".equals(role)) {
                socket.close();
                return;
            }
            handleDirectConnection(socket, reader, writer);
        } catch (Exception e) {
            Log.w(TAG, "handle error: " + e);
            try { socket.close(); } catch (Exception ignored) { }
        }
    }

    void handleDirectConnection(Socket socket, BufferedReader reader, BufferedWriter writer) {
        HostController.getInstance(ctx).attachDirect(socket, reader, writer);
    }
}
