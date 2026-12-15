package com.oculus.dk2.chrome;

import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;

/**
 * Захват рабочего стола (или заданного прямоугольника) через java.awt.Robot.
 *
 * Кадр делится пополам:
 *   левая половина  → левый глаз  (leftImg  texW×texH)
 *   правая половина → правый глаз (rightImg texW×texH)
 *
 * Если captureRect == null, захватывается весь экран (полноэкранный Chromium).
 * Если captureRect != null, захватывается только этот прямоугольник
 * (например, окно браузера в оконном режиме).
 *
 * Все буферы переиспользуются между кадрами.
 */
public class ScreenCapture {
    private final int texW, texH;

    private Robot robot;
    private BufferedImage screenImg;
    private Graphics2D screenG;

    private BufferedImage leftImg, rightImg;
    private Graphics2D leftG, rightG;

    /** Rect текущего захвата (последний реально использованный). */
    private Rectangle lastCaptureRect = new Rectangle(0, 0, 0, 0);

    /** Если null — берём весь экран. */
    private Rectangle captureRect;

    private boolean available = false;

    public ScreenCapture(int texW, int texH) {
        this.texW = texW;
        this.texH = texH;

        try {
            robot = new Robot();

            Dimension sz = Toolkit.getDefaultToolkit().getScreenSize();
            if (sz.width <= 0 || sz.height <= 0) {
                throw new IllegalStateException("Bad screen size: " + sz);
            }

            screenImg = new BufferedImage(sz.width, sz.height, BufferedImage.TYPE_INT_RGB);
            screenG = screenImg.createGraphics();

            leftImg = new BufferedImage(texW, texH, BufferedImage.TYPE_INT_RGB);
            leftG = leftImg.createGraphics();
            leftG.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            leftG.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_SPEED);

            rightImg = new BufferedImage(texW, texH, BufferedImage.TYPE_INT_RGB);
            rightG = rightImg.createGraphics();
            rightG.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            rightG.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_SPEED);

            lastCaptureRect = new Rectangle(0, 0, sz.width, sz.height);
            available = true;

            System.out.println("ScreenCapture OK: screen=" + sz.width + "x" + sz.height
                    + ", tex=" + texW + "x" + texH);
        } catch (Throwable t) {
            System.err.println("ScreenCapture unavailable: " + t);
            available = false;
        }
    }

    /**
     * Задать прямоугольник захвата (в координатах экрана).
     * null — захватывать весь экран.
     */
    public void setCaptureRect(Rectangle r) {
        this.captureRect = r;
    }

    /**
     * Захватить кадр, разбить пополам, отмасштабировать в texW×texH.
     *
     * @return true — буферы left/right обновлены и готовы к upload;
     *         false — захват не удался (нужно использовать предыдущий кадр / чёрный).
     */
    public boolean capture() {
        if (!available) return false;

        try {
            // Определяем, что захватываем: заданный rect или весь экран.
            Rectangle src;
            if (captureRect != null) {
                Dimension sz = Toolkit.getDefaultToolkit().getScreenSize();
                // Клампим rect в пределах экрана — на случай смены разрешения
                int x = Math.max(0, Math.min(captureRect.x, sz.width - 1));
                int y = Math.max(0, Math.min(captureRect.y, sz.height - 1));
                int w = Math.min(captureRect.width,  sz.width  - x);
                int h = Math.min(captureRect.height, sz.height - y);
                if (w <= 0 || h <= 0) {
                    // fallback: весь экран
                    src = new Rectangle(0, 0, sz.width, sz.height);
                } else {
                    src = new Rectangle(x, y, w, h);
                }
            } else {
                Dimension sz = Toolkit.getDefaultToolkit().getScreenSize();
                src = new Rectangle(0, 0, sz.width, sz.height);
            }

            // Если размер источника изменился (смена разрешения / rect),
            // пересоздаём внутренний буфер.
            if (screenImg == null
                    || screenImg.getWidth()  != src.width
                    || screenImg.getHeight() != src.height) {
                screenImg = new BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB);
                if (screenG != null) screenG.dispose();
                screenG = screenImg.createGraphics();
            }
            lastCaptureRect = new Rectangle(src);

            // Захват. Robot.createScreenCapture каждый раз аллоцирует BufferedImage,
            // это неизбежно; дальше работаем с переиспользуемым screenImg.
            BufferedImage cap = robot.createScreenCapture(src);
            screenG.drawImage(cap, 0, 0, null);

            int fullW = src.width;
            int fullH = src.height;
            int halfW = fullW / 2;

            // Левая половина → левый глаз.
            // Правый глаз → правая половина.
            // (dst) 0,0,texW,texH  (src) 0,0,halfW,fullH
            leftG.drawImage(screenImg, 0, 0, texW, texH,
                    0, 0, halfW, fullH, null);

            // (dst) 0,0,texW,texH  (src) halfW,0,fullW,fullH
            rightG.drawImage(screenImg, 0, 0, texW, texH,
                    halfW, 0, fullW, fullH, null);

            return true;
        } catch (Throwable t) {
            // Не падаем — просто сообщаем, что кадр не обновился.
            return false;
        }
    }

    /** Готовое изображение для левого глаза (texW×texH). */
    public BufferedImage getLeft() { return leftImg; }

    /** Готовое изображение для правого глаза (texW×texH). */
    public BufferedImage getRight() { return rightImg; }

    public boolean isAvailable() { return available; }

    /** Rect, который реально был захвачен в последнем успешном capture(). */
    public Rectangle getLastCaptureRect() { return new Rectangle(lastCaptureRect); }

    public void cleanup() {
        try {
            if (screenG != null) screenG.dispose();
            if (leftG != null)   leftG.dispose();
            if (rightG != null)  rightG.dispose();
        } catch (Throwable ignored) {}
    }
}