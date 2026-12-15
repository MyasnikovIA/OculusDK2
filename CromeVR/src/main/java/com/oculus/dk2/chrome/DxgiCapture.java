package com.oculus.dk2.chrome;

import com.sun.jna.Function;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.ptr.PointerByReference;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;

/**
 * Захват экрана через DXGI Desktop Duplication (как в OBS Studio).
 *
 * Ключевые моменты:
 *   - Свой capture-поток: AcquireNextFrame(20ms) → CopyResource → ReleaseFrame
 *     → Map → memcpy в sharedBuf → Unmap. Основной поток не блокируется.
 *   - Буфер sharedBuf — top-down BGRA (DXGI_FORMAT_B8G8R8A8_UNORM).
 *     OvrManager.screenTopDown должен быть true → флип делается на GPU
 *     в glBlitFramebuffer.
 *   - Публичный API: uploadIfNew(consumer) — как у ScreenCapture;
 *     isTopDown() возвращает true.
 *   - На DXGI_ERROR_ACCESS_LOST пытается пересоздать duplication interface.
 */
public class DxgiCapture {

    // ==================== D3D11 / DXGI constants ====================
    private static final int D3D_DRIVER_TYPE_HARDWARE       = 1;
    private static final int D3D11_SDK_VERSION              = 7;
    private static final int D3D11_CREATE_DEVICE_BGRA_SUPPORT = 0x20;
    private static final int D3D_FEATURE_LEVEL_11_0         = 0xb000;
    private static final int DXGI_FORMAT_B8G8R8A8_UNORM     = 87;
    private static final int D3D11_USAGE_STAGING            = 3;
    private static final int D3D11_CPU_ACCESS_READ          = 0x20000;
    private static final int D3D11_MAP_READ                 = 1;

    private static final int DXGI_ERROR_WAIT_TIMEOUT = -2005270489;  // 0x887A0027
    private static final int DXGI_ERROR_ACCESS_LOST  = -2005270483;  // 0x887A002D

    // ==================== COM vtable indices ====================
    private static final int IDX_QI      = 0;
    private static final int IDX_RELEASE = 2;
    private static final int IDX_EnumAdapters1 = 12;
    private static final int IDX_EnumOutputs = 7;
    private static final int IDX_DuplicateOutput = 22;
    private static final int IDX_Dupl_GetDesc     = 3;
    private static final int IDX_AcquireNextFrame = 4;
    private static final int IDX_ReleaseFrame     = 7;
    private static final int IDX_CreateTexture2D  = 5;
    private static final int IDX_Map              = 10;
    private static final int IDX_Unmap            = 11;
    private static final int IDX_CopyResource     = 43;

    // ==================== JNA libraries ====================
    public interface DxgiLib extends Library {
        DxgiLib INSTANCE = Native.load("dxgi", DxgiLib.class);
        int CreateDXGIFactory1(Pointer riid, PointerByReference ppFactory);
    }

    public interface D3D11Lib extends Library {
        D3D11Lib INSTANCE = Native.load("d3d11", D3D11Lib.class);
        int D3D11CreateDevice(
                Pointer pAdapter,
                int DriverType,
                Pointer Software,
                int Flags,
                Pointer pFeatureLevels,
                int FeatureLevels,
                int SDKVersion,
                PointerByReference ppDevice,
                Pointer pFeatureLevel,
                PointerByReference ppImmediateContext
        );
    }

    // ==================== Structures ====================
    public static class D3D11_TEXTURE2D_DESC extends Structure {
        public int Width, Height, MipLevels, ArraySize;
        public int Format;
        public int SampleCount, SampleQuality;
        public int Usage, BindFlags, CPUAccessFlags, MiscFlags;
        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("Width", "Height", "MipLevels", "ArraySize",
                    "Format", "SampleCount", "SampleQuality",
                    "Usage", "BindFlags", "CPUAccessFlags", "MiscFlags");
        }
    }

    public static class D3D11_MAPPED_SUBRESOURCE extends Structure {
        public Pointer pData;
        public int RowPitch;
        public int DepthPitch;
        public D3D11_MAPPED_SUBRESOURCE() {}
        public D3D11_MAPPED_SUBRESOURCE(Pointer p) { super(p); }
        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("pData", "RowPitch", "DepthPitch");
        }
    }

    // ==================== COM helpers ====================
    private static Function funcAt(Pointer obj, int idx) {
        Pointer vtable = obj.getPointer(0);
        Pointer method = vtable.getPointer((long) idx * Native.POINTER_SIZE);
        return Function.getFunction(method, Function.ALT_CONVENTION);
    }

    private static int callInt(Pointer obj, int idx, Object... args) {
        Function fn = funcAt(obj, idx);
        Object[] full = new Object[args.length + 1];
        full[0] = obj;
        System.arraycopy(args, 0, full, 1, args.length);
        return fn.invokeInt(full);
    }

    private static void callVoid(Pointer obj, int idx, Object... args) {
        Function fn = funcAt(obj, idx);
        Object[] full = new Object[args.length + 1];
        full[0] = obj;
        System.arraycopy(args, 0, full, 1, args.length);
        fn.invokeVoid(full);
    }

    private static void release(Pointer obj) {
        if (obj == null) return;
        try { callInt(obj, IDX_RELEASE); } catch (Throwable ignored) {}
    }

    private static Memory makeGuid(int data1, int data2, int data3, int... data4) {
        Memory m = new Memory(16);
        m.setInt(0, data1);
        m.setShort(4, (short) data2);
        m.setShort(6, (short) data3);
        for (int i = 0; i < 8; i++) m.setByte(8 + i, (byte) data4[i]);
        return m;
    }

    // ==================== GUIDs ====================
    private static final Memory IID_IDXGIFactory1 = makeGuid(
            0x770aae78, 0xf26f, 0x4dba,
            0xa8, 0x29, 0x25, 0x3c, 0x83, 0xd1, 0xb3, 0x87);
    private static final Memory IID_IDXGIOutput1 = makeGuid(
            0x00cddea8, 0x939b, 0x4b83,
            0xa3, 0x40, 0xa6, 0x85, 0x22, 0x66, 0x66, 0xcc);
    private static final Memory IID_ID3D11Texture2D = makeGuid(
            0x6f15aaf2, 0xd208, 0x4e89,
            0x9a, 0xb4, 0x48, 0x95, 0x35, 0xd3, 0x4f, 0x9c);

    // ==================== COM objects ====================
    private Pointer factory;
    private Pointer adapter;
    private Pointer output1;
    private Pointer duplication;
    private Pointer device;
    private Pointer context;
    private Pointer stagingTex;

    // ==================== Screen / buffer ====================
    private int screenW, screenH;
    private boolean available = false;

    private final Memory frameInfoMem = new Memory(64);
    private final Memory mappedMem    = new Memory(64);

    private final Object lock = new Object();
    private ByteBuffer sharedBuf;
    private boolean hasNewFrame = false;
    private long uploadsCount = 0;

    // ==================== Capture thread ====================
    private Thread captureThread;
    private volatile boolean running = false;
    private int errorLogCount = 0;

    // ==================== Init ====================
    public DxgiCapture() {
        try {
            init();
            available = true;
            System.out.println("DxgiCapture OK: screen=" + screenW + "x" + screenH
                    + ", format=B8G8R8A8 (top-down)");
        } catch (Throwable t) {
            System.err.println("DxgiCapture unavailable: " + t);
            cleanup();
        }
    }

    private void init() {
        // 1) DXGI factory
        PointerByReference factoryOut = new PointerByReference();
        int hr = DxgiLib.INSTANCE.CreateDXGIFactory1(IID_IDXGIFactory1, factoryOut);
        if (hr < 0) throw new RuntimeException("CreateDXGIFactory1: 0x" + Integer.toHexString(hr));
        factory = factoryOut.getValue();

        // 2) First adapter
        PointerByReference adapterOut = new PointerByReference();
        hr = callInt(factory, IDX_EnumAdapters1, 0, adapterOut);
        if (hr < 0) throw new RuntimeException("EnumAdapters1(0): 0x" + Integer.toHexString(hr));
        adapter = adapterOut.getValue();

        // 3) First output
        PointerByReference outputOut = new PointerByReference();
        hr = callInt(adapter, IDX_EnumOutputs, 0, outputOut);
        if (hr < 0) throw new RuntimeException("EnumOutputs(0): 0x" + Integer.toHexString(hr));
        Pointer output = outputOut.getValue();

        // 4) QI to IDXGIOutput1
        PointerByReference output1Out = new PointerByReference();
        hr = callInt(output, IDX_QI, IID_IDXGIOutput1, output1Out);
        release(output);
        if (hr < 0) throw new RuntimeException("QI IDXGIOutput1: 0x" + Integer.toHexString(hr));
        output1 = output1Out.getValue();

        // 5) D3D11 device + immediate context
        Memory featureLevels = new Memory(4);
        featureLevels.setInt(0, D3D_FEATURE_LEVEL_11_0);
        PointerByReference deviceOut = new PointerByReference();
        PointerByReference contextOut = new PointerByReference();
        hr = D3D11Lib.INSTANCE.D3D11CreateDevice(
                null, D3D_DRIVER_TYPE_HARDWARE, null,
                D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                featureLevels, 1, D3D11_SDK_VERSION,
                deviceOut, null, contextOut);
        if (hr < 0) throw new RuntimeException("D3D11CreateDevice: 0x" + Integer.toHexString(hr));
        device = deviceOut.getValue();
        context = contextOut.getValue();

        // 6) DuplicateOutput
        PointerByReference dupOut = new PointerByReference();
        hr = callInt(output1, IDX_DuplicateOutput, device, dupOut);
        if (hr < 0) throw new RuntimeException("DuplicateOutput: 0x" + Integer.toHexString(hr));
        duplication = dupOut.getValue();

        // 7) Desktop dimensions
        Memory duplDesc = new Memory(64);
        hr = callInt(duplication, IDX_Dupl_GetDesc, duplDesc);
        if (hr < 0) throw new RuntimeException("GetDesc: 0x" + Integer.toHexString(hr));
        screenW = duplDesc.getInt(0);
        screenH = duplDesc.getInt(4);
        if (screenW <= 0 || screenH <= 0) {
            throw new RuntimeException("Bad desktop size: " + screenW + "x" + screenH);
        }

        // 8) Staging texture
        D3D11_TEXTURE2D_DESC desc = new D3D11_TEXTURE2D_DESC();
        desc.Width = screenW;
        desc.Height = screenH;
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        desc.SampleCount = 1;
        desc.SampleQuality = 0;
        desc.Usage = D3D11_USAGE_STAGING;
        desc.BindFlags = 0;
        desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
        desc.MiscFlags = 0;
        desc.write();

        PointerByReference stagingOut = new PointerByReference();
        hr = callInt(device, IDX_CreateTexture2D, desc.getPointer(), null, stagingOut);
        if (hr < 0) throw new RuntimeException("CreateTexture2D(staging): 0x" + Integer.toHexString(hr));
        stagingTex = stagingOut.getValue();

        // 9) Shared buffer
        sharedBuf = ByteBuffer.allocateDirect(screenW * screenH * 4);
    }

    // ==================== Public API ====================
    public boolean isAvailable()  { return available; }
    public int getWidth()         { return screenW; }
    public int getHeight()        { return screenH; }
    public boolean isTopDown()    { return true; }

    public interface FrameConsumer {
        void accept(ByteBuffer buf, int w, int h);
    }

    public boolean uploadIfNew(FrameConsumer consumer) {
        if (!available) return false;
        synchronized (lock) {
            if (!hasNewFrame) return false;
            sharedBuf.position(0);
            consumer.accept(sharedBuf, screenW, screenH);
            hasNewFrame = false;
            uploadsCount++;
            return true;
        }
    }

    public long getUploadsCount() {
        synchronized (lock) { return uploadsCount; }
    }

    public void start() {
        if (!available || running) return;
        running = true;
        captureThread = new Thread(this::captureLoop, "DxgiCapture");
        captureThread.setDaemon(true);
        captureThread.setPriority(Thread.MAX_PRIORITY);
        captureThread.start();
    }

    public void stop() {
        running = false;
        if (captureThread != null) {
            try { captureThread.join(1000); } catch (InterruptedException ignored) {}
        }
    }

    // ==================== Capture loop ====================
    private void captureLoop() {
        while (running) {
            try {
                acquireFrame();
            } catch (Throwable t) {
                errorLogCount++;
                if (errorLogCount <= 5) {
                    System.err.println("DxgiCapture loop error: " + t);
                }
            }
        }
    }

    private void acquireFrame() {
        PointerByReference resourceOut = new PointerByReference();
        int hr = callInt(duplication, IDX_AcquireNextFrame, 20, frameInfoMem, resourceOut);
        if (hr == DXGI_ERROR_WAIT_TIMEOUT) return;
        if (hr == DXGI_ERROR_ACCESS_LOST) {
            reinitDuplication();
            return;
        }
        if (hr < 0) return;

        Pointer resource = resourceOut.getValue();
        Pointer texture = null;

        try {
            PointerByReference texOut = new PointerByReference();
            hr = callInt(resource, IDX_QI, IID_ID3D11Texture2D, texOut);
            if (hr < 0) return;
            texture = texOut.getValue();

            callVoid(context, IDX_CopyResource, stagingTex, texture);
            release(texture);
            texture = null;

            hr = callInt(context, IDX_Map, stagingTex, 0, D3D11_MAP_READ, 0, mappedMem);
            if (hr < 0) return;

            D3D11_MAPPED_SUBRESOURCE mapped = new D3D11_MAPPED_SUBRESOURCE(mappedMem);
            mapped.read();

            synchronized (lock) {
                copyMappedToShared(mapped);
                hasNewFrame = true;
            }

            callVoid(context, IDX_Unmap, stagingTex, 0);
        } finally {
            if (texture != null) release(texture);
            release(resource);
            callInt(duplication, IDX_ReleaseFrame);
        }
    }

    private void copyMappedToShared(D3D11_MAPPED_SUBRESOURCE mapped) {
        Pointer data = mapped.pData;
        int rowPitch = mapped.RowPitch;
        int widthBytes = screenW * 4;

        if (rowPitch == widthBytes) {
            long totalBytes = (long) widthBytes * screenH;
            ByteBuffer src = data.getByteBuffer(0, totalBytes);
            sharedBuf.position(0);
            sharedBuf.put(src);
            sharedBuf.position(0);
        } else {
            for (int row = 0; row < screenH; row++) {
                Pointer srcRow = data.share((long) row * rowPitch);
                byte[] rowBytes = srcRow.getByteArray(0, widthBytes);
                sharedBuf.position(row * widthBytes);
                sharedBuf.put(rowBytes);
            }
            sharedBuf.position(0);
        }
    }

    private void reinitDuplication() {
        release(duplication);
        duplication = null;
        try {
            PointerByReference dupOut = new PointerByReference();
            int hr = callInt(output1, IDX_DuplicateOutput, device, dupOut);
            if (hr == 0) {
                duplication = dupOut.getValue();
                System.out.println("DxgiCapture: re-initialized after ACCESS_LOST");
            } else {
                System.err.println("DxgiCapture: reinit failed 0x" + Integer.toHexString(hr));
            }
        } catch (Throwable t) {
            System.err.println("DxgiCapture: reinit exception: " + t);
        }
    }

    // ==================== Cleanup ====================
    public void cleanup() {
        stop();
        release(stagingTex);  stagingTex  = null;
        release(context);     context     = null;
        release(device);      device      = null;
        release(duplication); duplication = null;
        release(output1);     output1     = null;
        release(adapter);     adapter     = null;
        release(factory);     factory     = null;
    }
}