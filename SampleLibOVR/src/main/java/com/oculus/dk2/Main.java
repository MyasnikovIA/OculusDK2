package com.oculus.dk2;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

public class Main {
    private static final float EYE_HEIGHT = 1.6f;
    private static final float MOVE_SPEED = 3.0f;
    private static final float MOUSE_SENS = 0.0025f;
    private static final float KEY_YAW_SPEED = 1.5f;
    private static final float PITCH_LIMIT = (float) Math.toRadians(88.0);

    private static float camYaw   = 0.0f;   // смещение мыши (yaw)
    private static float camPitch = 0.0f;   // смещение мыши (pitch, локально)
    private static final float[] camPos = new float[]{0f, EYE_HEIGHT, 0f};

    private static double lastTime = 0.0;
    private static double pendingDX = 0.0, pendingDY = 0.0;
    private static double lastMouseX = 0.0, lastMouseY = 0.0;
    private static boolean firstMouse = true;

    public static void main(String[] args) {
        if (!GLFW.glfwInit()) return;

        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_COMPAT_PROFILE);

        int winW = 1280, winH = 720;
        long window = GLFW.glfwCreateWindow(winW, winH, "DK2 FPV Field", 0, 0);
        if (window == 0) { GLFW.glfwTerminate(); return; }

        OvrManager vr = new OvrManager();
        if (!vr.init()) { GLFW.glfwDestroyWindow(window); GLFW.glfwTerminate(); return; }

        GLFW.glfwMakeContextCurrent(window);
        GLFW.glfwSwapInterval(0);
        GL.createCapabilities();
        System.out.println("GL_VERSION: " + GL11.glGetString(GL11.GL_VERSION));

        GLFW.glfwFocusWindow(window);
        GLFW.glfwSetCursorPosCallback(window, Main::mouseCallback);
        GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_DISABLED);

        vr.createTextures();
        if (vr.setLeft == null || vr.setRight == null) {
            System.err.println("Swap textures not created");
            vr.destroy(); GLFW.glfwDestroyWindow(window); GLFW.glfwTerminate();
            return;
        }

        int mirrorFbo = 0;
        if (vr.mirrorTexId != 0) {
            mirrorFbo = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mirrorFbo);
            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, vr.mirrorTexId, 0);
            int st = GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
            System.out.println("Mirror FBO status: 0x" + Integer.toHexString(st));
            if (st != GL30.GL_FRAMEBUFFER_COMPLETE) {
                GL30.glDeleteFramebuffers(mirrorFbo);
                mirrorFbo = 0;
            }
        }

        Scene scene = new Scene();

        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glCullFace(GL11.GL_BACK);
        GL11.glFrontFace(GL11.GL_CCW);
        GL11.glEnable(GL11.GL_DEPTH_TEST);

        long frame = 0;
        boolean fWasPressed = false;

        lastTime = OvrApi.INSTANCE.ovr_GetTimeInSeconds();

        try {
            while (!GLFW.glfwWindowShouldClose(window)) {
                GLFW.glfwPollEvents();
                if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS) break;

                double now = OvrApi.INSTANCE.ovr_GetTimeInSeconds();
                float dt = (float) (now - lastTime);
                lastTime = now;
                if (dt > 0.1f) dt = 0.1f;

                // Трекинг ДО ввода: WASD читает свежий кватернион VR-головы
                vr.updateTracking(frame);

                // F — сброс мышиного смещения в 0
                boolean fPressed = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_F) == GLFW.GLFW_PRESS;
                if (fPressed && !fWasPressed) {
                    camYaw = 0f;
                    camPitch = 0f;
                    System.out.println("F: mouse orientation reset");
                }
                fWasPressed = fPressed;

                handleMouse();
                handleKeyboard(window, dt, vr);

                float[] projL = vr.getProjectionMatrix(0);
                float[] projR = vr.getProjectionMatrix(1);

                for (int eye = 0; eye < 2; eye++) {
                    vr.beginEyeRender(eye);
                    float[] view = vr.getEyeViewMatrix(eye, camYaw, camPitch, camPos);
                    float[] proj = (eye == 0) ? projL : projR;
                    float[] vp = multiplyMatrices(proj, view);
                    scene.render(vp);
                }

                GL11.glFinish();

                int res = vr.submitFrame(frame);
                if (frame < 5) System.out.println("ovr_SubmitFrame result=" + res);
                if (res == -6000 || res == -3000) {
                    System.err.println("DisplayLost/Init (" + res + "), exit");
                    break;
                }

                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
                GL11.glViewport(0, 0, winW, winH);

                if (mirrorFbo != 0) {
                    GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mirrorFbo);
                    GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
                    GL30.glBlitFramebuffer(0, vr.mirrorH, vr.mirrorW, 0,
                            0, 0, winW, winH,
                            GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
                    GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
                } else {
                    GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, vr.eyeFbo[0]);
                    GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
                    GL30.glBlitFramebuffer(0, 0, vr.texWidth, vr.texHeight,
                            0, 0, winW, winH,
                            GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
                    GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
                }

                GLFW.glfwSwapBuffers(window);
                frame++;
            }
        } finally {
            if (mirrorFbo != 0) GL30.glDeleteFramebuffers(mirrorFbo);
            scene.cleanup();
            vr.destroy();
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static void mouseCallback(long window, double xpos, double ypos) {
        if (firstMouse) {
            firstMouse = false;
            lastMouseX = xpos;
            lastMouseY = ypos;
            return;
        }
        double dx = xpos - lastMouseX;
        double dy = ypos - lastMouseY;
        lastMouseX = xpos;
        lastMouseY = ypos;
        if (Math.abs(dx) < 500 && Math.abs(dy) < 500) {
            pendingDX += dx;
            pendingDY += dy;
        }
    }

    private static void handleMouse() {
        if (pendingDX != 0 || pendingDY != 0) {
            camYaw   -= (float) (pendingDX * MOUSE_SENS);
            camPitch -= (float) (pendingDY * MOUSE_SENS);

            camPitch = clamp(camPitch, -PITCH_LIMIT, PITCH_LIMIT);
            if (camYaw >  (float) Math.PI) camYaw -= (float) (2 * Math.PI);
            if (camYaw < -(float) Math.PI) camYaw += (float) (2 * Math.PI);
        }
        pendingDX = 0;
        pendingDY = 0;
    }

    private static void handleKeyboard(long window, float dt, OvrManager vr) {
        // Q — поворот влево, E — вправо (дублируют мышь)
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_Q) == GLFW.GLFW_PRESS) {
            camYaw += KEY_YAW_SPEED * dt;
        }
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_E) == GLFW.GLFW_PRESS) {
            camYaw -= KEY_YAW_SPEED * dt;
        }
        if (camYaw >  (float) Math.PI) camYaw -= (float) (2 * Math.PI);
        if (camYaw < -(float) Math.PI) camYaw += (float) (2 * Math.PI);

        // Направление движения = горизонтальная проекция (yaw мыши * VR-голова)
        float[] yawQuat  = GlUtils.quatFromAxisAngle(0, 1, 0, camYaw);
        float[] headQ    = vr.getHeadQuat();
        float[] combined = GlUtils.quatMultiply(yawQuat, headQ);

        float[] fwd = GlUtils.quatRotate(combined, 0, 0, -1);
        fwd[1] = 0f;
        float fl = (float) Math.sqrt(fwd[0]*fwd[0] + fwd[2]*fwd[2]);

        if (fl < 1e-4f) {
            fwd = GlUtils.quatRotate(yawQuat, 0, 0, -1);
            fwd[1] = 0f;
            fl = (float) Math.sqrt(fwd[0]*fwd[0] + fwd[2]*fwd[2]);
        }
        if (fl > 1e-6f) { fwd[0] /= fl; fwd[2] /= fl; }

        // right = forward × up (для -Z вперёд, +Y вверх) = ( -fz, 0, fx )
        float[] right = new float[]{ -fwd[2], 0f, fwd[0] };

        float step = MOVE_SPEED * dt;

        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_W) == GLFW.GLFW_PRESS ||
                GLFW.glfwGetKey(window, GLFW.GLFW_KEY_UP) == GLFW.GLFW_PRESS) {
            camPos[0] += fwd[0] * step; camPos[2] += fwd[2] * step;
        }
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_S) == GLFW.GLFW_PRESS ||
                GLFW.glfwGetKey(window, GLFW.GLFW_KEY_DOWN) == GLFW.GLFW_PRESS) {
            camPos[0] -= fwd[0] * step; camPos[2] -= fwd[2] * step;
        }
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_D) == GLFW.GLFW_PRESS) {
            camPos[0] += right[0] * step; camPos[2] += right[2] * step;
        }
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_A) == GLFW.GLFW_PRESS) {
            camPos[0] -= right[0] * step; camPos[2] -= right[2] * step;
        }

        camPos[1] = EYE_HEIGHT;
    }

    private static float[] multiplyMatrices(float[] a, float[] b) {
        float[] r = new float[16];
        for (int i = 0; i < 4; i++)
            for (int j = 0; j < 4; j++) {
                float s = 0;
                for (int k = 0; k < 4; k++) s += a[k * 4 + j] * b[i * 4 + k];
                r[i * 4 + j] = s;
            }
        return r;
    }
}