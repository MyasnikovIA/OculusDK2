package com.oculus.dk2.display;

import com.fazecast.jSerialComm.SerialPort;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Locale;

/**
 * Точка входа: мост ESP8266 (COM) -> WebSocket -> браузер.
 *
 * Параметры:
 *   --port=COM7           COM-порт ESP8266 (по умолчанию COM7)
 *   --baud=115200         скорость (по умолчанию 115200)
 *   --ws-port=8765        порт WebSocket-сервера (по умолчанию 8765)
 *   --list-ports          показать доступные COM-порты и выйти
 *   --help                справка
 *
 * Управление из консоли:
 *   r  — отправить на ESP команду resetYaw (сбросить дрейф)
 *   c  — отправить на ESP команду recalibrate
 *   q  — корректно завершить программу (Ctrl+C тоже работает)
 */
public class Main {

    private static final String DEFAULT_PORT = "COM7";
    private static final int    DEFAULT_BAUD = 115200;
    private static final int    DEFAULT_WS_PORT = 8765;

    public static void main(String[] args) {
        String portName = DEFAULT_PORT;
        int baud        = DEFAULT_BAUD;
        int wsPort      = DEFAULT_WS_PORT;

        // ---- Разбор аргументов ----
        for (String a : args) {
            if (a.equals("--help") || a.equals("-h")) {
                printHelp();
                return;
            }
            if (a.equals("--list-ports")) {
                listPorts();
                return;
            }
            if (a.startsWith("--port=")) {
                portName = a.substring("--port=".length()).trim();
            } else if (a.startsWith("--baud=")) {
                try { baud = Integer.parseInt(a.substring("--baud=".length()).trim()); }
                catch (NumberFormatException e) {
                    System.err.println("Bad --baud value, using " + DEFAULT_BAUD);
                }
            } else if (a.startsWith("--ws-port=")) {
                try { wsPort = Integer.parseInt(a.substring("--ws-port=".length()).trim()); }
                catch (NumberFormatException e) {
                    System.err.println("Bad --ws-port value, using " + DEFAULT_WS_PORT);
                }
            }
        }

        System.out.println("======================================================");
        System.out.println("VrDisplayMPU9250 — VR bridge (serial -> WebSocket)");
        System.out.println("  Serial port:  " + portName + " @ " + baud + " baud");
        System.out.println("  WebSocket:    ws://127.0.0.1:" + wsPort);
        System.out.println("======================================================");

        // ---- WebSocket-сервер ----
        // commandHandler будет назначен ниже, но сам сервер можно создать сразу.
        // Через array-хак передаём ссылку на ещё-не-созданный SerialTracker
        // в лямбду — на момент вызова лямбды serial уже будет установлен.
        final SerialTracker[] serialHolder = new SerialTracker[1];

        PoseWebSocketServer ws = new PoseWebSocketServer(wsPort, cmd -> {
            SerialTracker s = serialHolder[0];
            if (s == null) return;
            switch (cmd) {
                case "resetYaw":
                    s.requestResetYaw();
                    break;
                case "recalibrate":
                    s.requestRecalibrate();
                    break;
                case "ping":
                    // браузер шлёт ping — просто фиксируем в логе
                    System.out.println("[WS] ping");
                    break;
                default:
                    System.out.println("[WS] unknown command: " + cmd);
                    break;
            }
        });
        ws.start();

        // ---- SerialTracker ----
        SerialTracker serial = new SerialTracker(portName, baud,
                (pitch, roll, yaw, ts) -> {
                    String json = String.format(Locale.ROOT,
                            "{\"pitch\":%.2f,\"roll\":%.2f,\"yaw\":%.2f,\"timestamp\":%d}",
                            pitch, roll, yaw, ts);
                    ws.broadcastSample(json);
                });
        serialHolder[0] = serial;
        serial.start();

        // ---- Консольный ввод (r/c/q) ----
        Thread stdinThread = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(System.in))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String cmd = line.trim().toLowerCase();
                    if (cmd.equals("r")) {
                        System.out.println("[console] sending resetYaw");
                        serial.requestResetYaw();
                    } else if (cmd.equals("c")) {
                        System.out.println("[console] sending recalibrate");
                        serial.requestRecalibrate();
                    } else if (cmd.equals("q")) {
                        System.out.println("[console] quit");
                        System.exit(0);
                    } else if (cmd.equals("?")) {
                        System.out.println("  r = resetYaw, c = recalibrate, q = quit");
                    }
                }
            } catch (Throwable ignored) {}
        }, "StdinConsole");
        stdinThread.setDaemon(true);
        stdinThread.start();

        // ---- Shutdown hook ----
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println();
            System.out.println("Shutdown...");
            try { serial.stop(); } catch (Throwable ignored) {}
            try { ws.shutdown(); } catch (Throwable ignored) {}
        }, "ShutdownHook"));

        System.out.println();
        System.out.println("Ready. Open index.html in Chromium and press F11.");
        System.out.println("Console commands: r=resetYaw, c=recalibrate, q=quit, ?=help");
        System.out.println();

        // ---- Stats loop ----
        long lastStatMs = System.currentTimeMillis();
        long lastSamples = 0;
        long lastSent = 0;

        try {
            while (true) {
                Thread.sleep(1000);
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastStatMs < 5000) continue;

                double elapsed = (nowMs - lastStatMs) / 1000.0;
                long samples = serial.getSamplesReceived();
                long sent    = ws.getSentCount();

                double samplesRate = (samples - lastSamples) / elapsed;
                double sentRate    = (sent    - lastSent)    / elapsed;

                long lastSampleMs = serial.getLastSampleMs();
                long lastAgeMs    = lastSampleMs > 0 ? (nowMs - lastSampleMs) : -1;

                System.out.printf(Locale.ROOT,
                        "samples/s=%.1f wsSent/s=%.1f parseErrors=%d " +
                                "wsClients=%d serialOpen=%s lastSampleAge=%dms%n",
                        samplesRate, sentRate,
                        serial.getParseErrors(),
                        ws.getActiveClients(),
                        serial.isOpen(),
                        lastAgeMs);

                lastStatMs = nowMs;
                lastSamples = samples;
                lastSent = sent;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ==================== Helpers ====================

    private static void printHelp() {
        System.out.println("Usage: java -cp ... com.oculus.dk2.display.Main [options]");
        System.out.println();
        System.out.println("  --port=COM7        COM port of ESP8266 (default: " + DEFAULT_PORT + ")");
        System.out.println("  --baud=115200      Baud rate (default: " + DEFAULT_BAUD + ")");
        System.out.println("  --ws-port=8765     WebSocket server port (default: " + DEFAULT_WS_PORT + ")");
        System.out.println("  --list-ports       List available COM ports and exit");
        System.out.println("  --help             Show this help");
        System.out.println();
        System.out.println("Console commands (stdin):");
        System.out.println("  r   send resetYaw to ESP");
        System.out.println("  c   send recalibrate to ESP");
        System.out.println("  q   quit");
        System.out.println("  ?   help");
    }

    private static void listPorts() {
        SerialPort[] ports = SerialPort.getCommPorts();
        if (ports == null || ports.length == 0) {
            System.out.println("No serial ports found.");
            return;
        }
        System.out.println("Available COM ports:");
        for (SerialPort p : ports) {
            System.out.printf("  %-10s  %s  (%s)%n",
                    p.getSystemPortName(),
                    p.getDescriptivePortName(),
                    p.getPortDescription());
        }
    }
}