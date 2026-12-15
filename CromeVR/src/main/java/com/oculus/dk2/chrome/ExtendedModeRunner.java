package com.oculus.dk2.chrome;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Extended Mode runner.
 *
 * DK2 работает как обычный монитор, без Oculus-компоновщика и без линзовой
 * дисторсии. Java лишь читает позу головы из IMU и шлёт её браузеру
 * по WebSocket. Браузер (Chromium в F11 на мониторе DK2) сам рендерит
 * стерео-пару — каждый глаз получает свою половину экрана.
 *
 * Требования:
 *   1. OVRService запущен (для трекинга IMU).
 *   2. В Oculus Config Utility -> Tools -> Advanced выставлен
 *      "Oculus Display Mode" = Extended.
 *   3. В Windows DK2 виден как второй монитор (1920x1080).
 *   4. index.html открыт в Chrome/Edge на мониторе DK2, нажат F11.
 *
 * В этом режиме НЕ используется GLFW/OpenGL/ovr_SubmitFrame —
 * только JNA-вызовы LibOVR для трекинга.
 */
public class ExtendedModeRunner {

    public static void run(int wsPort) {
        printHelp();

        // Трекинг-онли инициализация: createTextures() НЕ вызывается,
        // GL-контекст НЕ создаётся, ovr_SubmitFrame НЕ вызывается.
        OvrManager vr = new OvrManager();
        if (!vr.init()) {
            System.err.println();
            System.err.println("ExtendedMode: OvrManager.init() failed.");
            System.err.println("  Наиболее вероятные причины:");
            System.err.println("    - OVRService не запущен (IMU недоступен)");
            System.err.println("    - HMD не подключен");
            System.err.println("    - Oculus runtime не установлен");
            System.err.println("  Проверьте Oculus Config Utility -> Tools -> Service.");
            return;
        }

        PoseWebSocketServer ws = new PoseWebSocketServer(
                wsPort, 0.064f,
                1.3293f, 1.3293f, 1.0584f, 1.0584f);
        ws.start();

        TrackingBroadcaster tracker = new TrackingBroadcaster(vr.hmd, ws, 5L);
        tracker.start();

        System.out.println("Pose WebSocket: ws://127.0.0.1:" + wsPort);
        System.out.println("Press Ctrl+C to exit");
        System.out.println();

        // Ctrl+C -> JVM запускает shutdown hook -> счётчик до 0 ->
        // главный поток выходит из await -> finally -> корректный cleanup.
        CountDownLatch shutdownLatch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            shutdownLatch.countDown();
        }, "ExtendedModeShutdownHook"));

        long startMs = System.currentTimeMillis();
        long lastStatMs = startMs;
        long lastMsgs = 0;

        try {
            while (!shutdownLatch.await(1, TimeUnit.SECONDS)) {
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastStatMs >= 5000) {
                    long sent = ws.getSentCount();
                    double elapsed = (nowMs - lastStatMs) / 1000.0;
                    double sentRate = (sent - lastMsgs) / elapsed;
                    double uptime = (nowMs - startMs) / 1000.0;
                    System.out.printf("wsSent=%d (%.0f/s) uptime=%.0fs%n",
                            sent, sentRate, uptime);
                    lastMsgs = sent;
                    lastStatMs = nowMs;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            System.out.println("ExtendedMode: shutting down...");
            tracker.shutdown();
            try { tracker.join(1000); } catch (InterruptedException ignored) {}
            ws.shutdown();
            vr.destroy();
        }
    }

    private static void printHelp() {
        System.out.println("=== Extended Mode ===");
        System.out.println("DK2 работает как обычный монитор 1920x1080.");
        System.out.println("Без компоновщика Oculus и без линзовой дисторсии.");
        System.out.println();
        System.out.println("Настройка:");
        System.out.println("  1. Oculus Config Utility -> Tools -> Advanced");
        System.out.println("     -> 'Oculus Display Mode' = Extended");
        System.out.println("  2. В Windows Display Settings расположите DK2 как второй монитор");
        System.out.println("  3. Запустите эту программу");
        System.out.println("  4. Откройте index.html в Chrome/Edge");
        System.out.println("  5. Перетащите окно браузера на монитор DK2, нажмите F11");
        System.out.println();
        System.out.println("Управление (в браузере):");
        System.out.println("  W/S вперёд/назад, A/D стрейф,");
        System.out.println("  ←/→ (или Q/E) поворот, Shift бег,");
        System.out.println("  R сброс, F11 fullscreen");
        System.out.println();
    }
}