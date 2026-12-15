package com.oculus.dk2.chrome;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;

import java.util.concurrent.locks.LockSupport;

/**
 * Высокочастотный опрос позы LibOVR (по умолчанию 200 Гц) и рассылка в WS.
 * Работает независимо от главного цикла рендера/захвата экрана.
 */
public class TrackingBroadcaster extends Thread {
    /** winmm.timeBeginPeriod(1) — точность Thread.sleep 1 мс на Windows. */
    private interface Winmm extends Library {
        Winmm INSTANCE = Native.load("winmm", Winmm.class);
        int timeBeginPeriod(int uPeriod);
        int timeEndPeriod(int uPeriod);
    }

    private final Pointer hmd;
    private final PoseWebSocketServer ws;
    private final long periodNs;

    private volatile boolean running = true;

    private final Memory trackingMem = new Memory(512);
    private final float[] quat = new float[4];
    private final float[] pos  = new float[3];

    public TrackingBroadcaster(Pointer hmd, PoseWebSocketServer ws, long periodMs) {
        this.hmd = hmd;
        this.ws = ws;
        this.periodNs = periodMs * 1_000_000L;
        setName("TrackingBroadcaster");
        setDaemon(true);
        setPriority(Thread.NORM_PRIORITY + 2);
    }

    @Override
    public void run() {
        try {
            Winmm.INSTANCE.timeBeginPeriod(1);
        } catch (Throwable ignored) {}

        long next = System.nanoTime();

        try {
            while (running) {
                long start = System.nanoTime();
                try {
                    double ftiming = OvrApi.INSTANCE.ovr_GetPredictedDisplayTime(hmd, 0);
                    double sampleTime = OvrApi.INSTANCE.ovr_GetTimeInSeconds();

                    trackingMem.clear();
                    OvrApi.INSTANCE.ovr_GetTrackingState(trackingMem, hmd, ftiming, (byte) 1);

                    // ovrTrackingState.HeadPose (ovrPosef) лежит с offset 0:
                    // Orientation (x,y,z,w) -> 0,4,8,12
                    // Position    (x,y,z)   -> 16,20,24
                    quat[0] = trackingMem.getFloat(0);
                    quat[1] = trackingMem.getFloat(4);
                    quat[2] = trackingMem.getFloat(8);
                    quat[3] = trackingMem.getFloat(12);

                    pos[0] = trackingMem.getFloat(16);
                    pos[1] = trackingMem.getFloat(20);
                    pos[2] = trackingMem.getFloat(24);

                    ws.broadcast(quat, pos, sampleTime, null);
                } catch (Throwable t) {
                    // Не роняем поток из-за временной ошибки LibOVR/WS
                }

                next += periodNs;
                long now = System.nanoTime();

                // Если сильно отстали (например, система подвисла) — не копим долг
                if (now - next > periodNs * 5) {
                    next = now;
                }

                long sleepNs = next - now;
                if (sleepNs > 1_000_000L) {
                    long ms = sleepNs / 1_000_000L;
                    int ns = (int) (sleepNs % 1_000_000L);
                    try {
                        Thread.sleep(ms, ns);
                    } catch (InterruptedException e) {
                        break;
                    }
                } else if (sleepNs > 0) {
                    LockSupport.parkNanos(sleepNs);
                }
            }
        } finally {
            try {
                Winmm.INSTANCE.timeEndPeriod(1);
            } catch (Throwable ignored) {}
        }
    }

    public void shutdown() {
        running = false;
        interrupt();
    }
}