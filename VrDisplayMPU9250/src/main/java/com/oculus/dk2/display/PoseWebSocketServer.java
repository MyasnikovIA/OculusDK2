package com.oculus.dk2.display;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * WebSocket-сервер на localhost:8765.
 *
 *   Java (SerialTracker) ──► broadcastSample(rawJson) ──► браузер
 *   браузер ──► "resetYaw"/"recalibrate" ──► commandHandler.onCommand(cmd) ──► SerialTracker
 *
 * Формат сообщений от Java (сырой JSON из ESP, as-is):
 *   {"pitch":12.34,"roll":-5.6,"yaw":89.0}
 *
 * Формат команд от браузера:
 *   {"type":"resetYaw"}
 *   {"type":"recalibrate"}
 */
public class PoseWebSocketServer extends WebSocketServer {

    /** Колбэк для команд от браузера. */
    public interface CommandHandler {
        void onCommand(String command);
    }

    /** Последний полученный сэмпл — отдаётся новому клиенту сразу при onOpen. */
    private final AtomicReference<String> lastSample = new AtomicReference<>("");

    /** Счётчик успешных broadcast'ов. */
    private final AtomicLong sent = new AtomicLong(0);

    /** Счётчик активных клиентов. */
    private final AtomicLong activeClients = new AtomicLong(0);

    /** Обработчик команд из браузера (может быть null — тогда игнор). */
    private final CommandHandler commandHandler;

    public PoseWebSocketServer(int port, CommandHandler commandHandler) {
        super(new InetSocketAddress("127.0.0.1", port));
        this.commandHandler = commandHandler;
        setReuseAddr(true);
        setTcpNoDelay(true);
    }

    // ==================== WebSocketServer callbacks ====================

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        activeClients.incrementAndGet();
        System.out.println("[WS] client connected: " + conn.getRemoteSocketAddress());
        String last = lastSample.get();
        if (!last.isEmpty()) {
            try { conn.send(last); } catch (Throwable ignored) {}
        }
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        activeClients.decrementAndGet();
        System.out.println("[WS] client closed: " + conn.getRemoteSocketAddress()
                + " code=" + code + " reason=" + reason);
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        if (message == null) return;
        String s = message.trim();
        if (s.isEmpty()) return;

        // Ожидаем JSON {"type":"..."} либо простое слово "resetYaw"/"recalibrate".
        String cmd = null;
        if (s.startsWith("{")) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(s);
                cmd = o.optString("type", null);
            } catch (Throwable ignored) {}
        } else {
            cmd = s;
        }

        if (cmd != null && !cmd.isEmpty() && commandHandler != null) {
            System.out.println("[WS] command <- " + cmd);
            try {
                commandHandler.onCommand(cmd);
            } catch (Throwable t) {
                System.err.println("[WS] command handler error: " + t);
            }
        }
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        if (conn == null) {
            System.err.println("[WS] server error: " + ex);
        } else {
            System.err.println("[WS] client error: " + ex);
        }
    }

    @Override
    public void onStart() {
        System.out.println("[WS] listening on ws://127.0.0.1:" + getPort());
    }

    // ==================== Broadcast API ====================

    /**
     * Рассылает сырой JSON-сэмпл (как пришёл от ESP) всем подключённым клиентам.
     * Не парсит, не трансформирует — минимум задержки.
     */
    public void broadcastSample(String rawJson) {
        if (rawJson == null || rawJson.isEmpty()) return;
        lastSample.set(rawJson);
        try {
            broadcast(rawJson);
            sent.incrementAndGet();
        } catch (Throwable ignored) {}
    }

    public long getSentCount()      { return sent.get(); }
    public long getActiveClients()  { return activeClients.get(); }

    /** Мягкая остановка. */
    public void shutdown() {
        try {
            stop(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {}
    }
}