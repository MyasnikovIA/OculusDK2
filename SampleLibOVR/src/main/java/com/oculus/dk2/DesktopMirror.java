package com.oculus.dk2;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.system.MemoryUtil;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.IntBuffer;

public class DesktopMirror {
    private static final int CAP_W = 1280;
    private static final int CAP_H = 720;

    private Robot robot;
    private BufferedImage scaledImg;
    private Graphics2D scaledG;
    private int[] pixelArray;
    private IntBuffer pixelBuffer;
    private int textureId = 0;
    private float aspect = 16.0f / 9.0f;
    private boolean available = false;

    public DesktopMirror() {
        try {
            robot = new Robot();

            // Изначально создаём scaledImg и Graphics2D один раз — переиспользуем
            scaledImg = new BufferedImage(CAP_W, CAP_H, BufferedImage.TYPE_INT_RGB);
            scaledG = scaledImg.createGraphics();
            scaledG.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            scaledG.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_SPEED);

            pixelArray = ((DataBufferInt) scaledImg.getRaster().getDataBuffer()).getData();
            pixelBuffer = MemoryUtil.memAllocInt(CAP_W * CAP_H);

            // Размер экрана определяет aspect
            int sw = Toolkit.getDefaultToolkit().getScreenSize().width;
            int sh = Toolkit.getDefaultToolkit().getScreenSize().height;
            if (sw > 0 && sh > 0) {
                aspect = (float) sw / (float) sh;
            }

            // GL-текстура
            textureId = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, CAP_W, CAP_H, 0,
                    GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, (IntBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, 0x812F);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, 0x812F);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

            available = true;
            System.out.println("DesktopMirror OK: texture=" + textureId
                    + ", aspect=" + aspect
                    + ", screen=" + sw + "x" + sh);
        } catch (Throwable t) {
            System.err.println("DesktopMirror unavailable: " + t);
            available = false;
        }
    }

    /** Захватывает текущий рабочий стол и загружает его в GL-текстуру. */
    public void update() {
        if (!available) return;
        try {
            int sw = Toolkit.getDefaultToolkit().getScreenSize().width;
            int sh = Toolkit.getDefaultToolkit().getScreenSize().height;

            BufferedImage cap = robot.createScreenCapture(new Rectangle(0, 0, sw, sh));

            // Масштабируем в scaledImg через переиспользуемый Graphics2D
            scaledG.drawImage(cap, 0, 0, CAP_W, CAP_H, null);

            // pixelArray содержит пиксели в порядке BGRA (little-endian int)
            pixelBuffer.clear();
            pixelBuffer.put(pixelArray).flip();

            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, CAP_W, CAP_H,
                    GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, pixelBuffer);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        } catch (Throwable ignored) {}
    }

    public int getTextureId()  { return textureId; }
    public float getAspect()   { return aspect; }
    public boolean isAvailable() { return available; }

    public void cleanup() {
        try {
            if (scaledG != null) scaledG.dispose();
            if (pixelBuffer != null) MemoryUtil.memFree(pixelBuffer);
            if (textureId != 0) GL11.glDeleteTextures(textureId);
        } catch (Throwable ignored) {}
    }
}