package com.oculus.dk2.chrome;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Локальный WebSocket-сервер на :8765.
 *
 * Принимает подключения от браузера (Chromium), в ответ шлёт JSON с позой
 * шлема. Поза формируется в {@link #broadcast(float[], float[], float, float[])}.
 *
 * Потокобезопасно: broadcast() можно звать из главного цикла, а onOpen/onClose
 * происходят в NIO-потоке WebSocketServer.
 */
public class PoseWebSocketServer extends WebSocketServer {

    /** Последний JSON — отправляется новому клиенту сразу при onOpen. */
    private final AtomicReference<String> lastJson = new AtomicReference<>("");

    /** Счётчик успешных broadcast'ов — для отладки. */
    private final AtomicLong sent = new AtomicLong(0);

    /** IPD в метрах (для стерео-камер в Babylon). */
    private final float ipd;

    /** FOV порт левого глаза (для настройки camera.fov в Babylon). */
    private final float fovUp, fovDown, fovLeft, fovRight;

    public PoseWebSocketServer(int port,
                               float ipd,
                               float fovUp, float fovDown,
                               float fovLeft, float fovRight) {
        super(new InetSocketAddress("127.0.0.1", port));
        this.ipd = ipd;
        this.fovUp = fovUp;
        this.fovDown = fovDown;
        this.fovLeft = fovLeft;
        this.fovRight = fovRight;

        // Отключаем шумные debug-логи библиотеки.
        setReuseAddr(true);
        setTcpNoDelay(true);
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        System.out.println("WS client connected: " + conn.getRemoteSocketAddress());
        String last = lastJson.get();
        if (!last.isEmpty()) {
            try { conn.send(last); } catch (Throwable ignored) {}
        }
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        System.out.println("WS client closed: " + conn.getRemoteSocketAddress()
                + " code=" + code + " reason=" + reason + " remote=" + remote);
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        // Клиент → сервер сообщений сейчас нет. Если понадобятся (например,
        // переключение режима «стерео/плоско»), обработать здесь.
        // System.out.println("WS <- " + message);
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        // Если conn == null — ошибка сервера (bind/accept); иначе — клиента.
        if (conn == null) {
            System.err.println("WS server error: " + ex);
        } else {
            System.err.println("WS client error: " + ex);
        }
    }

    @Override
    public void onStart() {
        System.out.println("PoseWebSocketServer started on " + getAddress()
                + " (ws://127.0.0.1:" + getPort() + ")");
    }

    /**
     * Собирает JSON с позой и рассылает всем подключённым клиентам.
     *
     * @param quat  кватернион головы {x,y,z,w} (из OvrManager.getHeadQuat)
     * @param pos   позиция головы {x,y,z} в метрах (из OvrManager.getHeadPos)
     * @param t     время сэмпла (секунды; из ovr_GetTimeInSeconds)
     * @param camQ  опциональный кватернион камеры (например, yaw-«тело» из Main);
     *              если null — не включается в JSON
     */
    public void broadcast(float[] quat, float[] pos, double t, float[] camQ) {
        if (quat == null || quat.length < 4) return;
        if (pos == null || pos.length < 3) return;

        float qx = quat[0], qy = quat[1], qz = quat[2], qw = quat[3];
        float px = pos[0],  py = pos[1],  pz = pos[2];

        // Извлекаем yaw/pitch/roll (в радианах, порядок YXZ — «рыскание-тангаж-крен»).
        float[] ypr = quatToYawPitchRoll(qx, qy, qz, qw);
        float yaw   = ypr[0];
        float pitch = ypr[1];
        float roll  = ypr[2];

        StringBuilder sb = new StringBuilder(256);
        sb.append('{');
        sb.append("\"t\":").append(fmt(t)).append(',');
        sb.append("\"yaw\":").append(fmt(yaw)).append(',');
        sb.append("\"pitch\":").append(fmt(pitch)).append(',');
        sb.append("\"roll\":").append(fmt(roll)).append(',');
        sb.append("\"x\":").append(fmt(px)).append(',');
        sb.append("\"y\":").append(fmt(py)).append(',');
        sb.append("\"z\":").append(fmt(pz)).append(',');
        sb.append("\"qx\":").append(fmt(qx)).append(',');
        sb.append("\"qy\":").append(fmt(qy)).append(',');
        sb.append("\"qz\":").append(fmt(qz)).append(',');
        sb.append("\"qw\":").append(fmt(qw)).append(',');
        sb.append("\"ipd\":").append(fmt(ipd)).append(',');
        sb.append("\"fov\":{");
        sb.append("\"up\":").append(fmt(fovUp)).append(',');
        sb.append("\"down\":").append(fmt(fovDown)).append(',');
        sb.append("\"left\":").append(fmt(fovLeft)).append(',');
        sb.append("\"right\":").append(fmt(fovRight));
        sb.append('}');
        if (camQ != null && camQ.length >= 4) {
            sb.append(",\"cqx\":").append(fmt(camQ[0]));
            sb.append(",\"cqy\":").append(fmt(camQ[1]));
            sb.append(",\"cqz\":").append(fmt(camQ[2]));
            sb.append(",\"cqw\":").append(fmt(camQ[3]));
        }
        sb.append('}');
        String json = sb.toString();

        lastJson.set(json);

        // broadcast() в Java-WebSocket сам обходит все соединения и шлёт каждому.
        // Если клиентов нет — это no-op.
        try {
            broadcast(json);
            sent.incrementAndGet();
        } catch (Throwable ex) {
            // Не роняем главный цикл; просто тихо.
        }
    }

    /**
     * Кватернион → YXZ (yaw, pitch, roll), радианы.
     * Порядок: сначала yaw вокруг Y, затем pitch вокруг X', затем roll вокруг Z''.
     */
    private static float[] quatToYawPitchRoll(float x, float y, float z, float w) {
        // Нормируем (на всякий случай).
        float len = (float) Math.sqrt(x * x + y * y + z * z + w * w);
        if (len < 1e-8f) return new float[]{0, 0, 0};
        x /= len; y /= len; z /= len; w /= len;

        float sinYaw   = 2f * (w * y + x * z);
        float cosYaw   = 1f - 2f * (y * y + x * x);
        float yaw      = (float) Math.atan2(sinYaw, cosYaw);

        float sinPitch = 2f * (w * x - y * z);
        sinPitch = Math.max(-1f, Math.min(1f, sinPitch));
        float pitch    = (float) Math.asin(sinPitch);

        float sinRoll  = 2f * (w * z + x * y);
        float cosRoll  = 1f - 2f * (x * x + z * z);
        float roll     = (float) Math.atan2(sinRoll, cosRoll);

        return new float[]{yaw, pitch, roll};
    }

    /** Короткая запись числа: 6 знаков после запятой, без лишних нулей. */
    private static String fmt(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "0";
        String s = String.format(java.util.Locale.ROOT, "%.6f", v);
        // Убрать хвостовые нули и точку, если всё нули после.
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '0') end--;
        if (end > 0 && s.charAt(end - 1) == '.') end--;
        // Если получилось "-0" — вернуть "0".
        if (end == 0) return "0";
        String r = s.substring(0, end);
        if (r.equals("-0")) return "0";
        return r;
    }

    public long getSentCount() { return sent.get(); }

    /** Мягкая остановка (вызывается из main-цикла в finally). */
    public void shutdown() {
        try {
            stop(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {}
    }
}