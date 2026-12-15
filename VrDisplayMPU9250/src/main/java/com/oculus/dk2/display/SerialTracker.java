package com.oculus.dk2.display;

import com.fazecast.jSerialComm.SerialPort;
import com.fazecast.jSerialComm.SerialPortDataListener;
import com.fazecast.jSerialComm.SerialPortEvent;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Чтение трекинга с ESP8266 (MPU9250/MPU6050) через COM-порт USB.
 *
 * Протокол (ASCII, построчный):
 *   ESP -> Java:  {"pitch":12.34,"roll":-5.6,"yaw":89.0}
 *   Java -> ESP:  {"type":"resetYaw"}
 *                 {"type":"recalibrate"}
 *
 * Потокобезопасно: sendLine() может звать любой поток, чтение — в listener-thread
 * jSerialComm. Внутри всё через synchronized-блоки на portLock/lineBuf.
 */
public class SerialTracker {

    /** Колбэк на каждый разобранный сэмпл. */
    public interface Listener {
        void onSample(float pitch, float roll, float yaw, long timestampMs);
    }

    private final String portName;
    private final int baud;
    private final Listener listener;

    private SerialPort port;
    private final Object portLock = new Object();

    private volatile boolean running = false;
    private Thread reconnectThread;

    /** Буфер для склейки строк между событиями приёма. */
    private final ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(256);

    private long samplesReceived = 0;
    private long parseErrors = 0;
    private long lastSampleMs = 0;

    public SerialTracker(String portName, int baud, Listener listener) {
        this.portName = portName;
        this.baud = baud;
        this.listener = listener;
    }

    // ==================== Lifecycle ====================

    public void start() {
        if (running) return;
        running = true;
        reconnectThread = new Thread(this::runLoop, "SerialTracker");
        reconnectThread.setDaemon(true);
        reconnectThread.setPriority(Thread.MAX_PRIORITY);
        reconnectThread.start();
    }

    public void stop() {
        running = false;
        closePort();
        if (reconnectThread != null) {
            try { reconnectThread.join(500); } catch (InterruptedException ignored) {}
        }
    }

    public boolean isOpen() {
        synchronized (portLock) {
            return port != null && port.isOpen();
        }
    }

    public long getSamplesReceived() { return samplesReceived; }
    public long getParseErrors()     { return parseErrors; }
    public long getLastSampleMs()    { return lastSampleMs; }

    // ==================== Main loop ====================

    private void runLoop() {
        while (running) {
            try {
                if (!openPort()) {
                    sleepMs(500);
                    continue;
                }
                // Порт открыт — ждём, пока он не закроется (или stop)
                while (running && isOpen()) {
                    sleepMs(100);
                }
                // Если вышли из внутреннего цикла — порт закрылся сам
                if (running) {
                    log("port closed unexpectedly, reconnecting in 500ms...");
                    closePort();
                    sleepMs(500);
                }
            } catch (Throwable t) {
                log("loop error: " + t);
                closePort();
                sleepMs(500);
            }
        }
    }

    private boolean openPort() {
        try {
            SerialPort p = SerialPort.getCommPort(portName);
            p.setBaudRate(baud);
            p.setNumDataBits(8);
            p.setNumStopBits(SerialPort.ONE_STOP_BIT);
            p.setParity(SerialPort.NO_PARITY);
            p.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED);

            if (!p.openPort()) {
                log("openPort(" + portName + ") failed");
                return false;
            }

            synchronized (lineBuf) { lineBuf.reset(); }

            p.addDataListener(new SerialPortDataListener() {
                @Override
                public int getListeningEvents() {
                    return SerialPort.LISTENING_EVENT_DATA_RECEIVED;
                }

                @Override
                public void serialEvent(SerialPortEvent event) {
                    byte[] data = event.getReceivedData();
                    if (data == null || data.length == 0) return;
                    synchronized (lineBuf) {
                        lineBuf.write(data, 0, data.length);
                        drainLinesLocked();
                    }
                }
            });

            synchronized (portLock) {
                port = p;
            }

            log("opened " + portName + " @ " + baud + " baud");
            return true;
        } catch (Throwable t) {
            log("openPort exception: " + t);
            closePort();
            return false;
        }
    }

    private void closePort() {
        synchronized (portLock) {
            if (port != null) {
                try { port.removeDataListener(); } catch (Throwable ignored) {}
                try { port.closePort(); } catch (Throwable ignored) {}
                port = null;
            }
        }
    }

    // ==================== Line assembly ====================

    /** Вызывается только под synchronized(lineBuf). */
    private void drainLinesLocked() {
        byte[] arr = lineBuf.toByteArray();
        int start = 0;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == '\n') {
                int end = i;
                if (end > start && arr[end - 1] == '\r') end--;
                if (end > start) {
                    String line = new String(arr, start, end - start, StandardCharsets.UTF_8);
                    handleLine(line);
                }
                start = i + 1;
            }
        }
        lineBuf.reset();
        if (start < arr.length) {
            lineBuf.write(arr, start, arr.length - start);
        }
    }

    private void handleLine(String line) {
        String s = line.trim();
        if (s.isEmpty()) return;

        // ESP может печатать debug-логи не в JSON — молча пропускаем.
        if (!s.startsWith("{")) {
            return;
        }

        try {
            org.json.JSONObject o = new org.json.JSONObject(s);
            if (o.has("pitch") && o.has("roll") && o.has("yaw")) {
                float pitch = (float) o.optDouble("pitch", 0.0);
                float roll  = (float) o.optDouble("roll",  0.0);
                float yaw   = (float) o.optDouble("yaw",   0.0);
                long  ts    = System.currentTimeMillis();
                samplesReceived++;
                lastSampleMs = ts;
                listener.onSample(pitch, roll, yaw, ts);
            }
        } catch (Throwable t) {
            parseErrors++;
            // первые пару ошибок — в лог, чтобы не спамить
            if (parseErrors <= 3) {
                log("parse error #" + parseErrors + ": " + t + " | line=" + s);
            }
        }
    }

    // ==================== Send commands ====================

    /** Отправить строку в COM-порт (добавляет '\n'). */
    public boolean sendLine(String s) {
        synchronized (portLock) {
            if (port == null || !port.isOpen()) return false;
            try {
                byte[] data = (s + "\n").getBytes(StandardCharsets.UTF_8);
                int written = port.writeBytes(data, data.length);
                return written == data.length;
            } catch (Throwable t) {
                log("write failed: " + t);
                return false;
            }
        }
    }

    /** Команда ESP: сбросить yaw в 0 (без перекалибровки). */
    public void requestResetYaw() {
        sendLine("{\"type\":\"resetYaw\"}");
    }

    /** Команда ESP: заново откалибровать гироскоп. */
    public void requestRecalibrate() {
        sendLine("{\"type\":\"recalibrate\"}");
    }

    // ==================== Helpers ====================

    private static void sleepMs(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void log(String msg) {
        System.out.println("[SerialTracker] " + msg);
    }
}