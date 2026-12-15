package com.oculus.dk2.chrome;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * Точка входа. Выбирает режим работы (COMPOSITOR / EXTENDED) и запускает
 * соответствующий раннер.
 *
 * Способы задать режим (по убыванию приоритета):
 *   1. Аргумент командной строки:  --mode=extended  |  --mode=compositor
 *   2. System property:            -Ddk2.mode=extended
 *   3. Статическое поле DEFAULT_MODE (правьте прямо здесь, если нужно
 *      поменять умолчание без аргументов и без -D).
 *
 * Примеры запуска:
 *   java ... com.oculus.dk2.chrome.Main
 *       -> режим по умолчанию (DEFAULT_MODE)
 *   java ... com.oculus.dk2.chrome.Main --mode=extended
 *       -> Extended Mode (DK2 как обычный монитор, без дисторсии)
 *   java ... -Ddk2.mode=compositor com.oculus.dk2.chrome.Main
 *       -> форсировать compositor
 */
public class Main {

    // =====================================================================
    // РЕЖИМ ПО УМОЛЧАНИЮ (если ни аргумент, ни -D не заданы)
    // =====================================================================
    //public static final OperationMode DEFAULT_MODE = OperationMode.EXTENDED;
    public static final OperationMode DEFAULT_MODE = OperationMode.COMPOSITOR;

    private static final int TEX_W = 1024;
    private static final int TEX_H = 1024;
    private static final int DEFAULT_WS_PORT = 8765;

    // =====================================================================
    // ENTRY POINT
    // =====================================================================
    public static void main(String[] args) {
        OperationMode mode = resolveMode(args);
        int wsPort = resolveWsPort(args);

        System.out.println("======================================================");
        System.out.println("DK2 <-> Chromium Bridge");
        System.out.println("  Mode:    " + mode);
        System.out.println("  WS port: " + wsPort);
        System.out.println("======================================================");

        switch (mode) {
            case EXTENDED:
                ExtendedModeRunner.run(wsPort);
                break;
            case COMPOSITOR:
            default:
                runCompositorMode(wsPort);
                break;
        }
    }

    // =====================================================================
    // Разбор режима / порта
    // =====================================================================
    private static OperationMode resolveMode(String[] args) {
        // 1. Аргумент --mode=...
        for (String a : args) {
            if (a.startsWith("--mode=")) {
                String v = a.substring("--mode=".length()).trim();
                OperationMode m = parseMode(v);
                if (m != null) return m;
                System.err.println("Unknown mode in arg: '" + v + "', falling back to -D / DEFAULT");
            }
        }
        // 2. System property -Ddk2.mode=...
        String prop = System.getProperty("dk2.mode");
        if (prop != null && !prop.isEmpty()) {
            OperationMode m = parseMode(prop.trim());
            if (m != null) return m;
            System.err.println("Unknown mode in -Ddk2.mode: '" + prop + "', falling back to DEFAULT");
        }
        // 3. Статическое поле
        return DEFAULT_MODE != null ? DEFAULT_MODE : OperationMode.COMPOSITOR;
    }

    private static OperationMode parseMode(String s) {
        if (s == null) return null;
        String v = s.trim().toLowerCase();
        switch (v) {
            case "extended":
            case "ext":
            case "extendedmode":
            case "extended_mode":
                return OperationMode.EXTENDED;
            case "compositor":
            case "direct":
            case "comp":
            case "compositor_mode":
                return OperationMode.COMPOSITOR;
            default:
                return null;
        }
    }

    private static int resolveWsPort(String[] args) {
        for (String a : args) {
            if (a.startsWith("--ws-port=")) {
                try { return Integer.parseInt(a.substring("--ws-port=".length()).trim()); }
                catch (NumberFormatException ignored) {}
            }
        }
        return Integer.getInteger("dk2.ws.port", DEFAULT_WS_PORT);
    }

    // =====================================================================
    // COMPOSITOR MODE
    // =====================================================================
    private static void runCompositorMode(int wsPort) {
        int winW = Integer.getInteger("dk2.window.width", 960);
        int winH = Integer.getInteger("dk2.window.height", 540);
        boolean showPreview  = Boolean.parseBoolean(System.getProperty("dk2.preview", "false"));
        boolean preferMirror = Boolean.parseBoolean(System.getProperty("dk2.mirror", "false"));
        String captureMode   = System.getProperty("dk2.capture", "auto");
        if (captureMode == null || captureMode.isEmpty()) captureMode = "auto";

        if (!GLFW.glfwInit()) {
            System.err.println("GLFW init failed");
            return;
        }

        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_COMPAT_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);

        long window = GLFW.glfwCreateWindow(winW, winH, "DK2 Chrome Mirror", 0, 0);
        if (window == 0) {
            System.err.println("GLFW window creation failed");
            GLFW.glfwTerminate();
            return;
        }

        GLFW.glfwMakeContextCurrent(window);
        GLFW.glfwSwapInterval(0);
        GL.createCapabilities();
        System.out.println("GL_VERSION: " + GL11.glGetString(GL11.GL_VERSION));

        OvrManager vr = new OvrManager();
        if (!vr.init()) {
            System.err.println("OvrManager init failed");
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
            return;
        }

        vr.texWidth = TEX_W;
        vr.texHeight = TEX_H;
        vr.createTextures();

        if (vr.setLeft == null || vr.setRight == null) {
            System.err.println("Swap textures not created");
            vr.destroy();
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
            return;
        }

        // ------------------------------------------------------------
        // Захват: DXGI (как OBS) с fallback на BitBlt
        // ------------------------------------------------------------
        DxgiCapture dxgi = null;
        ScreenCapture bitblt = null;
        boolean useDxgi = false;

        boolean tryDxgi    = captureMode.equalsIgnoreCase("dxgi")
                || captureMode.equalsIgnoreCase("auto");
        boolean tryBitblt  = captureMode.equalsIgnoreCase("bitblt")
                || captureMode.equalsIgnoreCase("auto");

        if (tryDxgi) {
            try {
                dxgi = new DxgiCapture();
                if (dxgi.isAvailable()) {
                    useDxgi = true;
                } else {
                    dxgi.cleanup();
                    dxgi = null;
                    if (captureMode.equalsIgnoreCase("dxgi")) {
                        System.err.println("DXGI requested but unavailable");
                    }
                }
            } catch (Throwable t) {
                System.err.println("DXGI init exception: " + t);
                if (dxgi != null) { dxgi.cleanup(); dxgi = null; }
            }
        }

        if (!useDxgi && tryBitblt) {
            bitblt = new ScreenCapture();
            if (!bitblt.isAvailable()) {
                System.err.println("BitBlt capture unavailable");
                bitblt = null;
            }
        }

        if (!useDxgi && bitblt == null) {
            System.err.println("No capture backend available");
            vr.destroy();
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
            return;
        }

        int capW = useDxgi ? dxgi.getWidth()  : bitblt.getWidth();
        int capH = useDxgi ? dxgi.getHeight() : bitblt.getHeight();

        // DXGI: top-down => нужен GPU-флип. BitBlt DIB: bottom-up => без флипа.
        vr.screenTopDown = useDxgi;

        vr.createScreenTexture(capW, capH);

        if (useDxgi) dxgi.start();
        else         bitblt.start();

        System.out.println("Capture backend: "
                + (useDxgi ? "DXGI Desktop Duplication (top-down)"
                : "GDI BitBlt (bottom-up)"));

        // ------------------------------------------------------------
        // WS + Tracking
        // ------------------------------------------------------------
        PoseWebSocketServer ws = new PoseWebSocketServer(
                wsPort, 0.064f,
                1.3293f, 1.3293f, 1.0584f, 1.0584f);
        ws.start();

        TrackingBroadcaster tracker = new TrackingBroadcaster(vr.hmd, ws, 5L);
        tracker.start();

        // ------------------------------------------------------------
        // Preview FBO
        // ------------------------------------------------------------
        int previewFbo = 0;
        boolean useMirror = false;

        if (preferMirror && vr.mirrorTexId != 0) {
            int fbo = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo);
            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, vr.mirrorTexId, 0);
            int st = GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
            if (st == GL30.GL_FRAMEBUFFER_COMPLETE) {
                previewFbo = fbo;
                useMirror = true;
            } else {
                GL30.glDeleteFramebuffers(fbo);
            }
        }
        if (!useMirror && showPreview) {
            previewFbo = GL30.glGenFramebuffers();
        }

        if (showPreview) {
            GLFW.glfwShowWindow(window);
            GLFW.glfwFocusWindow(window);
        }

        System.out.println();
        System.out.println("Compositor Mode started");
        System.out.println("  WebSocket: ws://127.0.0.1:" + wsPort);
        System.out.println("  Capture:   " + (useDxgi ? "DXGI" : "BitBlt")
                + " " + capW + "x" + capH);
        System.out.println("  Откройте index.html в Chrome/Edge, нажмите F11 (fullscreen)");
        System.out.println("  В сцене: W/S вперёд/назад, A/D стрейф,");
        System.out.println("           ←/→ (Q/E) поворот, Shift бег, R сброс");
        System.out.println("  Ctrl+C в консоли — выход");
        System.out.println();

        long frameIndex = 0;
        long lastStatMs = System.currentTimeMillis();
        int framesInStat = 0;
        int submitFails = 0;
        long lastUploads = 0;

        try {
            while (!GLFW.glfwWindowShouldClose(window)) {
                GLFW.glfwPollEvents();
                if (showPreview && GLFW.glfwGetKey(window, GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS) break;

                double displayTime = vr.updateTracking(frameIndex);

                if (useDxgi) {
                    dxgi.uploadIfNew((buf, w, h) -> {
                        vr.uploadScreenTexture(buf, w, h);
                        vr.blitScreenToEyes();
                    });
                } else {
                    bitblt.uploadIfNew((buf, w, h) -> {
                        vr.uploadScreenTexture(buf, w, h);
                        vr.blitScreenToEyes();
                    });
                }

                int res = vr.submitFrame(frameIndex);
                if (res == -6000 || res == -3000) {
                    System.err.println("HMD lost (" + res + "), exit");
                    break;
                }
                if (res < 0) submitFails++;

                if (showPreview) {
                    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
                    GL11.glViewport(0, 0, winW, winH);
                    GL11.glClearColor(0.1f, 0.1f, 0.1f, 1f);
                    GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);

                    if (useMirror) {
                        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previewFbo);
                        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
                        GL30.glBlitFramebuffer(0, vr.mirrorH, vr.mirrorW, 0,
                                0, 0, winW, winH,
                                GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
                        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
                    } else {
                        int leftTexId = 0;
                        if (vr.swapTexIdsLeft != null && vr.setLeft != null) {
                            vr.setLeft.read();
                            int idx = vr.setLeft.CurrentIndex;
                            if (idx >= 0 && idx < vr.swapTexIdsLeft.length) {
                                leftTexId = vr.swapTexIdsLeft[idx];
                            }
                        }
                        if (leftTexId != 0) {
                            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previewFbo);
                            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                                    GL11.GL_TEXTURE_2D, leftTexId, 0);
                            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);

                            // Учитываем ориентацию (screenTopDown) и для preview
                            int pY0 = vr.screenTopDown ? TEX_H : 0;
                            int pY1 = vr.screenTopDown ? 0     : TEX_H;

                            GL30.glBlitFramebuffer(0, 0, TEX_W, TEX_H,
                                    0, pY0, winW, pY1,
                                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
                            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
                        }
                    }

                    GLFW.glfwSwapBuffers(window);
                }

                frameIndex++;
                framesInStat++;

                // Пейсинг к 75 Гц
                double now = OvrApi.INSTANCE.ovr_GetTimeInSeconds();
                double sleep = displayTime - now;
                if (sleep > 0.0005) {
                    try {
                        long ms = (long) (sleep * 1000.0);
                        int ns = (int) ((sleep * 1_000_000_000L) % 1_000_000L);
                        Thread.sleep(ms, ns);
                    } catch (InterruptedException e) {
                        break;
                    }
                } else if (sleep > 0) {
                    Thread.yield();
                }

                long nowMs = System.currentTimeMillis();
                if (nowMs - lastStatMs >= 1000) {
                    double elapsed = (nowMs - lastStatMs) / 1000.0;
                    long totalUploads = useDxgi ? dxgi.getUploadsCount()
                            : bitblt.getUploadsCount();
                    long uploadsThisSec = totalUploads - lastUploads;
                    lastUploads = totalUploads;
                    System.out.printf(
                            "FPS=%.1f uploads/s=%d submitFails=%d frame=%d wsSent=%d cap=%s%n",
                            framesInStat / elapsed, uploadsThisSec, submitFails,
                            frameIndex, ws.getSentCount(),
                            useDxgi ? "DXGI" : "BitBlt");
                    lastStatMs = nowMs;
                    framesInStat = 0;
                }
            }
        } finally {
            System.out.println("Shutdown... (frames=" + frameIndex + ")");
            tracker.shutdown();
            try { tracker.join(1000); } catch (InterruptedException ignored) {}
            if (previewFbo != 0) GL30.glDeleteFramebuffers(previewFbo);
            ws.shutdown();
            if (useDxgi) dxgi.cleanup();
            else if (bitblt != null) bitblt.cleanup();
            vr.destroy();
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }
}