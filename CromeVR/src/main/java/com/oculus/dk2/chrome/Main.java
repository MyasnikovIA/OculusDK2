package com.oculus.dk2.chrome;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.awt.Rectangle;

/**
 * DK2 + Chromium bridge.
 *
 * Pipeline per frame:
 *   1. updateTracking()    — свежая поза из LibOVR
 *   2. broadcast()         — поза уходит в браузер по WebSocket
 *   3. capture()           — снимок экрана (браузер в F11 = стерео-пара L|R)
 *   4. uploadEyeTexture()  — левая/правая половины → swap-текстуры DK2
 *   5. submitFrame()       — вывод в DK2 (компоновщик Oculus применит линзовую дисторсию)
 *   6. preview blit        — левый глаз (или Oculus mirror) → GLFW-окно
 *
 * Использование:
 *   1. Запустить Java-программу (создаст WS-сервер на :8765).
 *   2. Открыть index.html в Chrome/Edge.
 *   3. F11 — полноэкранный режим (обязательно: capture режет экран пополам).
 *   4. Надеть DK2.
 *
 * Управление:
 *   - ESC (когда GLFW-окно в фокусе; при F11-браузере сначала F11 out)
 *   - Ctrl+C в консоли — работает всегда, корректно всё останавливает.
 *
 * System properties:
 *   -Ddk2.capture.rect=x,y,w,h    Захватывать только этот прямоугольник.
 *                                 По умолчанию — весь экран.
 *   -Ddk2.ws.port=8765            Порт WebSocket.
 *   -Ddk2.window.width=960        Ширина GLFW-окна превью.
 *   -Ddk2.window.height=540       Высота GLFW-окна превью.
 *   -Ddk2.mirror=true             Для превью использовать Oculus mirror-текстуру.
 *                                 По умолчанию — левую swap-текстуру.
 */
public class Main {
    private static final int TEX_W = 1024;
    private static final int TEX_H = 1024;

    public static void main(String[] args) {
        int winW = Integer.getInteger("dk2.window.width", 960);
        int winH = Integer.getInteger("dk2.window.height", 540);
        int wsPort = Integer.getInteger("dk2.ws.port", 8765);
        boolean preferMirror = Boolean.parseBoolean(System.getProperty("dk2.mirror", "false"));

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

        ScreenCapture cap = new ScreenCapture(TEX_W, TEX_H);
        if (!cap.isAvailable()) {
            System.err.println("ScreenCapture unavailable");
            vr.destroy();
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
            return;
        }

        String rectStr = System.getProperty("dk2.capture.rect");
        if (rectStr != null && !rectStr.isEmpty()) {
            String[] parts = rectStr.split(",");
            if (parts.length == 4) {
                try {
                    Rectangle r = new Rectangle(
                            Integer.parseInt(parts[0].trim()),
                            Integer.parseInt(parts[1].trim()),
                            Integer.parseInt(parts[2].trim()),
                            Integer.parseInt(parts[3].trim()));
                    cap.setCaptureRect(r);
                    System.out.println("Capture rect: " + r);
                } catch (NumberFormatException e) {
                    System.err.println("Bad dk2.capture.rect: " + rectStr);
                }
            }
        }

        PoseWebSocketServer ws = new PoseWebSocketServer(
                wsPort, 0.064f,
                1.3293f, 1.3293f, 1.0584f, 1.0584f);
        ws.start();

        // FBO для preview-блица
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
                System.out.println("Preview: Oculus mirror texture");
            } else {
                GL30.glDeleteFramebuffers(fbo);
            }
        }
        if (!useMirror) {
            previewFbo = GL30.glGenFramebuffers();
            System.out.println("Preview: left eye swap texture");
        }

        GLFW.glfwShowWindow(window);
        GLFW.glfwFocusWindow(window);

        System.out.println();
        System.out.println("DK2 + Chromium bridge started");
        System.out.println("  WebSocket: ws://127.0.0.1:" + wsPort);
        System.out.println("  Откройте index.html в Chrome/Edge, нажмите F11 (fullscreen)");
        System.out.println("  ESC — выход (когда GLFW в фокусе); Ctrl+C — выход из консоли");
        System.out.println();

        long frame = 0;
        long lastStatMs = System.currentTimeMillis();
        int framesInStat = 0;
        int captureFails = 0;
        int uploadSkipped = 0;
        int submitFails = 0;

        try {
            while (!GLFW.glfwWindowShouldClose(window)) {
                GLFW.glfwPollEvents();
                if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS) break;

                // 1) Свежая поза
                vr.updateTracking(frame);
                float[] quat = vr.getHeadQuat();
                float[] pos  = vr.getHeadPos();
                double sampleTime = OvrApi.INSTANCE.ovr_GetTimeInSeconds();

                // 2) Отправить позу браузеру
                ws.broadcast(quat, pos, sampleTime, null);

                // 3) Захват экрана (браузер в F11 = стерео-пара L|R)
                boolean ok = cap.capture();
                if (!ok) captureFails++;

                // 4) Загрузить L/R в swap-текстуры DK2
                if (ok) {
                    vr.uploadEyeTexture(0, cap.getLeft());
                    vr.uploadEyeTexture(1, cap.getRight());
                } else {
                    uploadSkipped++;
                }

                // 5) Подать в DK2
                GL11.glFinish();
                int res = vr.submitFrame(frame);
                if (res == -6000 || res == -3000) {
                    System.err.println("HMD lost (" + res + "), exit");
                    break;
                }
                if (res < 0) submitFails++;

                // 6) Preview-блит в GLFW-окно
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
                GL11.glViewport(0, 0, winW, winH);
                GL11.glClearColor(0.1f, 0.1f, 0.1f, 1f);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);

                if (useMirror) {
                    // Oculus mirror: сверху-вниз → флип в блите (как в проекте 1)
                    GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previewFbo);
                    GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
                    GL30.glBlitFramebuffer(0, vr.mirrorH, vr.mirrorW, 0,
                            0, 0, winW, winH,
                            GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
                    GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
                } else {
                    // Левая swap-текстура: уже bottom-up (мы флипали при upload) → без флипа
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
                        GL30.glBlitFramebuffer(0, 0, TEX_W, TEX_H,
                                0, 0, winW, winH,
                                GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
                        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
                    }
                }

                GLFW.glfwSwapBuffers(window);
                frame++;
                framesInStat++;

                long nowMs = System.currentTimeMillis();
                if (nowMs - lastStatMs >= 1000) {
                    double elapsed = (nowMs - lastStatMs) / 1000.0;
                    System.out.printf(
                            "FPS=%.1f wsSent=%d capFails=%d uploadSkipped=%d submitFails=%d frame=%d%n",
                            framesInStat / elapsed, ws.getSentCount(),
                            captureFails, uploadSkipped, submitFails, frame);
                    lastStatMs = nowMs;
                    framesInStat = 0;
                }
            }
        } finally {
            System.out.println("Shutdown... (frames=" + frame + ")");
            if (previewFbo != 0) GL30.glDeleteFramebuffers(previewFbo);
            ws.shutdown();
            cap.cleanup();
            vr.destroy();
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }
}