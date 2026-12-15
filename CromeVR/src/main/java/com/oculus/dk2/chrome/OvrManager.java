package com.oculus.dk2.chrome;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.system.MemoryUtil;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.IntBuffer;

public class OvrManager {
    private static final int GL_RGBA8 = 0x8058;
    private static final int ovrTrackingCap_Orientation = 0x0010;
    private static final int ovrTrackingCap_Position    = 0x0040;
    private static final int ovrLayerType_EyeFov        = 1;
    private static final int ovrLayerFlag_TextureOriginAtBottomLeft = 0x02;
    private static final int MAX_TEX_ID = 128;

    public Pointer hmd;
    public OvrTypes.ovrHmdDesc hmdDesc;
    public OvrTypes.ovrSwapTextureSet setLeft, setRight;
    public int texWidth = 1024, texHeight = 1024;
    public int[] swapTexIdsLeft;
    public int[] swapTexIdsRight;

    public Pointer mirrorTexture;
    public int mirrorTexId = 0;
    public int mirrorW = 960, mirrorH = 540;

    private Memory trackingMem, offsetsMem, eyePosesMem;
    public OvrTypes.ovrPosef[] eyePoses = new OvrTypes.ovrPosef[2];
    private OvrTypes.ovrFovPort fovL, fovR;
    private float ipdHalf = 0.032f;
    private double sensorSampleTime = 0.0;
    private Memory layerMem, viewScaleDescMem, layerPtrList;

    // Буферы для загрузки плоского кадра
    private IntBuffer pixelBuffer;
    private int[] flipBuffer;

    public boolean init() {
        if (OvrApi.INSTANCE.ovr_Initialize(null) < 0) {
            System.err.println("ovr_Initialize failed");
            return false;
        }
        PointerByReference hmdRef = new PointerByReference();
        if (OvrApi.INSTANCE.ovr_Create(hmdRef, new Memory(8)) < 0) {
            System.err.println("ovr_Create failed");
            return false;
        }
        hmd = hmdRef.getValue();

        int tr = OvrApi.INSTANCE.ovr_ConfigureTracking(
                hmd, ovrTrackingCap_Orientation | ovrTrackingCap_Position, ovrTrackingCap_Orientation);
        System.out.println("ovr_ConfigureTracking result: " + tr);

        Memory descMem = new Memory(512);
        OvrApi.INSTANCE.ovr_GetHmdDesc(descMem, hmd);
        hmdDesc = new OvrTypes.ovrHmdDesc(descMem);
        hmdDesc.read();

        if (hmdDesc.Resolution.w < 640 || hmdDesc.Resolution.w > 4096) {
            hmdDesc.Resolution.w = 1920;
            hmdDesc.Resolution.h = 1080;
        }
        if (hmdDesc.DisplayRefreshRate < 30f || hmdDesc.DisplayRefreshRate > 200f) {
            hmdDesc.DisplayRefreshRate = 75f;
        }
        System.out.printf("HMD Type=%d, Resolution=%dx%d, Refresh=%.1fHz%n",
                hmdDesc.Type, hmdDesc.Resolution.w, hmdDesc.Resolution.h, hmdDesc.DisplayRefreshRate);

        // FOV порт: для DK2 ~100°×100° на глаз. Для плоского кадра эти числа
        // определяют, как компоновщик «растянет» наш плоский квад.
        fovL = new OvrTypes.ovrFovPort();
        fovR = new OvrTypes.ovrFovPort();
        setFov(fovL, 1.3293f, 1.3293f, 1.0584f, 1.0584f);
        setFov(fovR, 1.3293f, 1.3293f, 1.0584f, 1.0584f);

        trackingMem = new Memory(512);
        offsetsMem  = new Memory(24);
        eyePosesMem = new Memory(56);

        viewScaleDescMem = new Memory(32);
        viewScaleDescMem.clear();
        viewScaleDescMem.setFloat(0,  -ipdHalf);
        viewScaleDescMem.setFloat(4,  0f);
        viewScaleDescMem.setFloat(8,  0f);
        viewScaleDescMem.setFloat(12,  ipdHalf);
        viewScaleDescMem.setFloat(16, 0f);
        viewScaleDescMem.setFloat(20, 0f);
        viewScaleDescMem.setFloat(24, 1.0f);

        layerMem = new Memory(152);
        layerMem.clear();
        layerPtrList = new Memory(8);
        layerPtrList.setPointer(0, layerMem);
        return true;
    }

    private void setFov(OvrTypes.ovrFovPort dst, float u, float d, float l, float r) {
        dst.UpTan = u; dst.DownTan = d; dst.LeftTan = l; dst.RightTan = r;
    }

    private boolean[] probeTextures(int max) {
        boolean[] b = new boolean[max + 1];
        for (int i = 1; i <= max; i++) b[i] = GL11.glIsTexture(i);
        return b;
    }

    private int[] diffNewTextures(boolean[] before, boolean[] after, int expectedCount, String name) {
        int[] tmp = new int[Math.max(expectedCount, 1)];
        int n = 0;
        for (int i = 1; i < after.length; i++) {
            if (!before[i] && after[i]) {
                if (n < tmp.length) tmp[n++] = i;
            }
        }
        int[] res = new int[n];
        System.arraycopy(tmp, 0, res, 0, n);
        System.out.printf("Discovered %s textures: count=%d expected=%d ids=%s%n",
                name, n, expectedCount, java.util.Arrays.toString(res));
        return res;
    }

    public void createTextures() {
        boolean[] before = probeTextures(MAX_TEX_ID);

        PointerByReference leftRef = new PointerByReference();
        int rl = OvrApi.INSTANCE.ovr_CreateSwapTextureSetGL(hmd, GL_RGBA8, texWidth, texHeight, leftRef);
        if (rl < 0) { System.err.println("Error create setLeft: " + rl); return; }
        setLeft = new OvrTypes.ovrSwapTextureSet(leftRef.getValue());
        setLeft.read();

        boolean[] afterLeft = probeTextures(MAX_TEX_ID);
        swapTexIdsLeft = diffNewTextures(before, afterLeft, setLeft.TextureCount, "Left");

        PointerByReference rightRef = new PointerByReference();
        int rr = OvrApi.INSTANCE.ovr_CreateSwapTextureSetGL(hmd, GL_RGBA8, texWidth, texHeight, rightRef);
        if (rr < 0) { System.err.println("Error create setRight: " + rr); return; }
        setRight = new OvrTypes.ovrSwapTextureSet(rightRef.getValue());
        setRight.read();

        boolean[] afterRight = probeTextures(MAX_TEX_ID);
        swapTexIdsRight = diffNewTextures(afterLeft, afterRight, setRight.TextureCount, "Right");

        if (swapTexIdsLeft.length != setLeft.TextureCount || swapTexIdsRight.length != setRight.TextureCount) {
            System.err.println("WARN: не удалось обнаружить все GL-текстуры рантайма; "
                    + "left=" + java.util.Arrays.toString(swapTexIdsLeft)
                    + " right=" + java.util.Arrays.toString(swapTexIdsRight));
        }

        mirrorW = hmdDesc.Resolution.w / 2;
        mirrorH = hmdDesc.Resolution.h / 2;
        if (mirrorW <= 0 || mirrorH <= 0) { mirrorW = 960; mirrorH = 540; }

        boolean[] beforeMirror = probeTextures(MAX_TEX_ID);
        PointerByReference mirrorRef = new PointerByReference();
        int rm = OvrApi.INSTANCE.ovr_CreateMirrorTextureGL(hmd, GL_RGBA8, mirrorW, mirrorH, mirrorRef);
        if (rm >= 0) {
            mirrorTexture = mirrorRef.getValue();
            boolean[] afterMirror = probeTextures(MAX_TEX_ID);
            int[] idsM = diffNewTextures(beforeMirror, afterMirror, 1, "Mirror");
            if (idsM.length > 0) {
                mirrorTexId = idsM[0];
            } else {
                mirrorTexId = 0;
            }
        } else {
            mirrorTexId = 0;
        }
    }

    public void updateTracking(long frameIndex) {
        double ftiming = OvrApi.INSTANCE.ovr_GetPredictedDisplayTime(hmd, 0);
        sensorSampleTime = OvrApi.INSTANCE.ovr_GetTimeInSeconds();
        trackingMem.clear();
        OvrApi.INSTANCE.ovr_GetTrackingState(trackingMem, hmd, ftiming, (byte) 1);

        offsetsMem.setFloat(0, -ipdHalf);
        offsetsMem.setFloat(4, 0f);
        offsetsMem.setFloat(8, 0f);
        offsetsMem.setFloat(12, ipdHalf);
        offsetsMem.setFloat(16, 0f);
        offsetsMem.setFloat(20, 0f);

        OvrApi.INSTANCE.ovr_CalcEyePoses(trackingMem, offsetsMem, eyePosesMem);

        OvrTypes.ovrPosef p0 = new OvrTypes.ovrPosef(eyePosesMem.share(0));
        p0.read(); eyePoses[0] = p0;
        OvrTypes.ovrPosef p1 = new OvrTypes.ovrPosef(eyePosesMem.share(28));
        p1.read(); eyePoses[1] = p1;
    }

    /**
     * Загружает плоский кадр в swap-текстуру глаза.
     * Изображение должно быть ровно texWidth x texHeight.
     * Кадр уже должен быть разбит на левый/правый глаз (или один и тот же для обоих).
     *
     * Шаги:
     *   1) сдвигаем CurrentIndex на следующий буфер swap-сета (submitFrame потом прочтёт его);
     *   2) флипаем изображение по вертикали (Robot даёт top-down; компоновщик с
     *      ovrLayerFlag_TextureOriginAtBottomLeft ждёт bottom-left origin);
     *   3) glTexSubImage2D в BGRA.
     */
    public void uploadEyeTexture(int eye, BufferedImage img) {
        if (setLeft == null || setRight == null) return;
        if (img == null) return;

        OvrTypes.ovrSwapTextureSet set = (eye == 0) ? setLeft : setRight;
        set.read();
        set.CurrentIndex = (set.CurrentIndex + 1) % set.TextureCount;
        set.write();

        int[] ids = (eye == 0) ? swapTexIdsLeft : swapTexIdsRight;
        int texId = (ids != null && set.CurrentIndex < ids.length) ? ids[set.CurrentIndex] : 0;
        if (texId == 0) {
            System.err.println("uploadEyeTexture: texId=0 for eye=" + eye + " index=" + set.CurrentIndex);
            return;
        }

        int w = img.getWidth();
        int h = img.getHeight();
        if (w != texWidth || h != texHeight) {
            System.err.println("uploadEyeTexture: image " + w + "x" + h
                    + " != texture " + texWidth + "x" + texHeight);
            return;
        }

        int[] src = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();

        // Флип по вертикали (row 0 source = top -> после флипа row 0 = bottom image -> v=0 в GL -> bottom display).
        if (flipBuffer == null || flipBuffer.length != w * h) {
            flipBuffer = new int[w * h];
        }
        for (int y = 0; y < h; y++) {
            int srcOff = y * w;
            int dstOff = (h - 1 - y) * w;
            System.arraycopy(src, srcOff, flipBuffer, dstOff, w);
        }

        if (pixelBuffer == null || pixelBuffer.capacity() != w * h) {
            if (pixelBuffer != null) MemoryUtil.memFree(pixelBuffer);
            pixelBuffer = MemoryUtil.memAllocInt(w * h);
        }
        pixelBuffer.clear();
        pixelBuffer.put(flipBuffer).flip();

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, w, h,
                GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, pixelBuffer);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }

    public float[] getProjectionMatrix(int eye) {
        return GlUtils.getProjectionMatrix(eye == 0 ? fovL : fovR);
    }

    /** Абсолютная VR-ориентация головы (кватернион IMU). */
    public float[] getHeadQuat() {
        if (eyePoses[0] == null) return new float[]{0, 0, 0, 1};
        return new float[]{
                eyePoses[0].Orientation.x,
                eyePoses[0].Orientation.y,
                eyePoses[0].Orientation.z,
                eyePoses[0].Orientation.w
        };
    }

    /** Позиция головы (метры) — для передачи в JS. */
    public float[] getHeadPos() {
        if (eyePoses[0] == null) return new float[]{0, 0, 0};
        return new float[]{
                eyePoses[0].Position.x,
                eyePoses[0].Position.y,
                eyePoses[0].Position.z
        };
    }

    public int submitFrame(long frameIndex) {
        if (setLeft == null || setRight == null) return -1;

        layerMem.setInt(0, ovrLayerType_EyeFov);
        layerMem.setInt(4, ovrLayerFlag_TextureOriginAtBottomLeft);
        layerMem.setPointer(8,  setLeft.getPointer());
        layerMem.setPointer(16, setRight.getPointer());

        for (int eye = 0; eye < 2; eye++) {
            int vp = 24 + eye * 16;
            layerMem.setInt(vp + 0, 0);
            layerMem.setInt(vp + 4, 0);
            layerMem.setInt(vp + 8, texWidth);
            layerMem.setInt(vp + 12, texHeight);

            OvrTypes.ovrFovPort fov = (eye == 0) ? fovL : fovR;
            int fb = 56 + eye * 16;
            layerMem.setFloat(fb + 0,  fov.UpTan);
            layerMem.setFloat(fb + 4,  fov.DownTan);
            layerMem.setFloat(fb + 8,  fov.LeftTan);
            layerMem.setFloat(fb + 12, fov.RightTan);

            int pb = 88 + eye * 28;
            layerMem.setFloat(pb + 0,  eyePoses[eye].Orientation.x);
            layerMem.setFloat(pb + 4,  eyePoses[eye].Orientation.y);
            layerMem.setFloat(pb + 8,  eyePoses[eye].Orientation.z);
            layerMem.setFloat(pb + 12, eyePoses[eye].Orientation.w);
            layerMem.setFloat(pb + 16, eyePoses[eye].Position.x);
            layerMem.setFloat(pb + 20, eyePoses[eye].Position.y);
            layerMem.setFloat(pb + 24, eyePoses[eye].Position.z);
        }
        layerMem.setDouble(144, sensorSampleTime);

        return OvrApi.INSTANCE.ovr_SubmitFrame(hmd, 0, viewScaleDescMem, layerPtrList, 1);
    }

    public void destroy() {
        if (mirrorTexture != null) OvrApi.INSTANCE.ovr_DestroyMirrorTexture(hmd, mirrorTexture);
        if (setLeft != null) OvrApi.INSTANCE.ovr_DestroySwapTextureSet(hmd, setLeft.getPointer());
        if (setRight != null) OvrApi.INSTANCE.ovr_DestroySwapTextureSet(hmd, setRight.getPointer());
        if (hmd != null) OvrApi.INSTANCE.ovr_Destroy(hmd);
        OvrApi.INSTANCE.ovr_Shutdown();
        if (pixelBuffer != null) MemoryUtil.memFree(pixelBuffer);
        flipBuffer = null;
    }
}