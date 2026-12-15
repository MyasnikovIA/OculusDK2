package com.oculus.dk2.chrome;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.ptr.PointerByReference;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

public class ScreenCapture {
    private static final int SRCCOPY = 0x00CC0020;
    private static final int DIB_RGB_COLORS = 0;

    public interface Gdi32 extends Library {
        Gdi32 INSTANCE = Native.load("gdi32", Gdi32.class);
        Pointer CreateCompatibleDC(Pointer hdc);
        Pointer CreateDIBSection(Pointer hdc, BITMAPINFOHEADER bmi, int usage,
                                 PointerByReference bits, Pointer hSection, int offset);
        Pointer SelectObject(Pointer hdc, Pointer h);
        int BitBlt(Pointer hdcDest, int xDest, int yDest, int wDest, int hDest,
                   Pointer hdcSrc, int xSrc, int ySrc, int rop);
        boolean DeleteObject(Pointer h);
        boolean DeleteDC(Pointer hdc);
    }

    public interface User32 extends Library {
        User32 INSTANCE = Native.load("user32", User32.class);
        Pointer GetDC(Pointer hWnd);
        int ReleaseDC(Pointer hWnd, Pointer hdc);
        int GetSystemMetrics(int nIndex);
        boolean SetProcessDPIAware();
    }

    public static class BITMAPINFOHEADER extends Structure {
        public int biSize, biWidth, biHeight;
        public short biPlanes, biBitCount;
        public int biCompression, biSizeImage;
        public int biXPelsPerMeter, biYPelsPerMeter;
        public int biClrUsed, biClrImportant;
        @Override protected List<String> getFieldOrder() {
            return Arrays.asList("biSize", "biWidth", "biHeight", "biPlanes",
                    "biBitCount", "biCompression", "biSizeImage",
                    "biXPelsPerMeter", "biYPelsPerMeter", "biClrUsed", "biClrImportant");
        }
    }

    private final int screenW, screenH;
    private final Pointer screenDC;
    private final Pointer dibDC, dibBmp, dibBits;
    private final ByteBuffer dibBuf;

    private final Object lock = new Object();
    private boolean hasNewFrame = false;
    private volatile boolean running = false;
    private Thread thread;
    private boolean available = false;
    private long uploadsCount = 0;

    public ScreenCapture() {
        int sw = 0, sh = 0;
        Pointer dc = null, ddc = null, dbmp = null, dbits = null;
        ByteBuffer buf = null;

        try {
            try { User32.INSTANCE.SetProcessDPIAware(); } catch (Throwable ignored) {}

            sw = User32.INSTANCE.GetSystemMetrics(0);
            sh = User32.INSTANCE.GetSystemMetrics(1);
            if (sw <= 0 || sh <= 0) {
                throw new IllegalStateException("Bad screen size: " + sw + "x" + sh);
            }

            dc = User32.INSTANCE.GetDC(null);
            ddc = Gdi32.INSTANCE.CreateCompatibleDC(dc);

            BITMAPINFOHEADER bmi = new BITMAPINFOHEADER();
            bmi.biSize = 40;
            bmi.biWidth = sw;
            bmi.biHeight = sh;   // > 0 => bottom-up (совпадает с Oculus)
            bmi.biPlanes = 1;
            bmi.biBitCount = 32;
            bmi.biCompression = 0;

            PointerByReference pb = new PointerByReference();
            dbmp = Gdi32.INSTANCE.CreateDIBSection(ddc, bmi, DIB_RGB_COLORS, pb, null, 0);
            dbits = pb.getValue();
            if (dbmp == null || dbits == null) {
                throw new IllegalStateException("CreateDIBSection failed");
            }
            Gdi32.INSTANCE.SelectObject(ddc, dbmp);

            buf = dbits.getByteBuffer(0, (long) sw * sh * 4);

            available = true;
            System.out.println("ScreenCapture (BitBlt) OK: screen=" + sw + "x" + sh);
        } catch (Throwable t) {
            System.err.println("ScreenCapture unavailable: " + t);
            available = false;
        }

        this.screenW = sw;
        this.screenH = sh;
        this.screenDC = dc;
        this.dibDC = ddc;
        this.dibBmp = dbmp;
        this.dibBits = dbits;
        this.dibBuf = buf;
    }

    public boolean isAvailable() { return available; }
    public int getWidth()        { return screenW; }
    public int getHeight()       { return screenH; }
    public long getUploadsCount() { synchronized (lock) { return uploadsCount; } }

    public void start() {
        if (!available || running) return;
        running = true;
        thread = new Thread(this::captureLoop, "ScreenCapture");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    public void stop() {
        running = false;
        if (thread != null) {
            try { thread.join(1000); } catch (InterruptedException ignored) {}
        }
    }

    private void captureLoop() {
        while (running) {
            try {
                synchronized (lock) {
                    Gdi32.INSTANCE.BitBlt(dibDC, 0, 0, screenW, screenH,
                            screenDC, 0, 0, SRCCOPY);
                    hasNewFrame = true;
                }
            } catch (Throwable ignored) {}
            LockSupport.parkNanos(500_000L); // 0.5 мс — даём шанс основному потоку
        }
    }

    /**
     * Если есть новый кадр — вызывает consumer под локом.
     * consumer должен скопировать данные (glTexSubImage2D синхронен и читает сразу).
     */
    public boolean uploadIfNew(FrameConsumer consumer) {
        if (!available) return false;
        synchronized (lock) {
            if (!hasNewFrame) return false;
            consumer.accept(dibBuf, screenW, screenH);
            hasNewFrame = false;
            uploadsCount++;
            return true;
        }
    }

    public interface FrameConsumer {
        void accept(ByteBuffer buf, int w, int h);
    }

    public void cleanup() {
        stop();
        try {
            if (dibDC != null)   Gdi32.INSTANCE.DeleteDC(dibDC);
            if (dibBmp != null)  Gdi32.INSTANCE.DeleteObject(dibBmp);
            if (screenDC != null) User32.INSTANCE.ReleaseDC(null, screenDC);
        } catch (Throwable ignored) {}
    }
}