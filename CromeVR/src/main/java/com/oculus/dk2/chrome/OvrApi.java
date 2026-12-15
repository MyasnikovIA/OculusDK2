package com.oculus.dk2.chrome;

import com.sun.jna.Function;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;
import java.io.File;
import java.util.HashMap;
import java.util.Map;

public interface OvrApi extends Library {
    OvrApi INSTANCE = loadOvr();

    static OvrApi loadOvr() {
        String arch = System.getProperty("os.arch", "");
        boolean is64 = arch.contains("64");
        String[] candidates = is64
                ? new String[]{
                "C:\\Windows\\System32\\LibOVRRT64_0_8.dll",
                "LibOVRRT64_0_8",
                "LibOVR"}
                : new String[]{
                "C:\\Windows\\SysWOW64\\LibOVRRT32_0_8.dll",
                "LibOVRRT32_0_8",
                "LibOVR"};

        Map<String, Object> options = new HashMap<>();
        options.put(Library.OPTION_CALLING_CONVENTION, Function.C_CONVENTION);

        for (String candidate : candidates) {
            if (candidate.endsWith(".dll") && !new File(candidate).exists()) continue;
            try {
                OvrApi api = Native.load(candidate, OvrApi.class, options);
                System.out.println("Загружена библиотека: " + candidate);
                return api;
            } catch (UnsatisfiedLinkError ignored) {}
        }
        throw new UnsatisfiedLinkError("Не удалось загрузить LibOVRRT64_0_8.dll");
    }

    int ovr_Initialize(Pointer initParams);
    int ovr_Create(PointerByReference pHmd, Pointer pLuid);
    void ovr_GetHmdDesc(Pointer retbuf, Pointer hmd);
    void ovr_Destroy(Pointer hmd);
    void ovr_Shutdown();
    int ovr_ConfigureTracking(Pointer hmd, int requestedTrackingCaps, int requiredTrackingCaps);
    int ovr_CreateSwapTextureSetGL(Pointer hmd, int format, int width, int height, PointerByReference outTextureSet);
    int ovr_CreateMirrorTextureGL(Pointer hmd, int format, int width, int height, PointerByReference outMirrorTexture);
    void ovr_DestroySwapTextureSet(Pointer hmd, Pointer textureSet);
    void ovr_DestroyMirrorTexture(Pointer hmd, Pointer mirrorTexture);
    int ovr_SubmitFrame(Pointer hmd, long frameIndex, Pointer viewScaleDesc, Pointer layerPtrList, int layerCount);
    double ovr_GetTimeInSeconds();
    double ovr_GetPredictedDisplayTime(Pointer hmd, long frameIndex);
    void ovr_GetTrackingState(Pointer retbuf, Pointer hmd, double absTime, byte latencyMarker);
    void ovr_CalcEyePoses(Pointer headPose, Pointer hmdToEyeViewOffset, Pointer outEyePoses);
    void ovr_GetRenderDesc(Pointer retbuf, Pointer hmd, int eyeType, OvrTypes.ovrFovPort fov);
    long ovr_GetFovTextureSize(Pointer hmd, int eyeType, OvrTypes.ovrFovPort fov, float pixelsPerDisplayPixel);
    int ovr_DismissHSWDisplay(Pointer hmd);
}