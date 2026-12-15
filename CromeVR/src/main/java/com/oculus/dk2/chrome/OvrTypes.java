package com.oculus.dk2.chrome;

import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import java.util.Arrays;
import java.util.List;

public class OvrTypes {
    public static class ovrSizei extends Structure {
        public int w, h;
        public ovrSizei() {}
        public ovrSizei(Pointer p) { super(p); }
        @Override protected List<String> getFieldOrder() { return Arrays.asList("w", "h"); }
    }
    public static class ovrVector2i extends Structure {
        public int x, y;
        @Override protected List<String> getFieldOrder() { return Arrays.asList("x", "y"); }
    }
    public static class ovrRecti extends Structure {
        public ovrVector2i Pos = new ovrVector2i();
        public ovrSizei Size = new ovrSizei();
        @Override protected List<String> getFieldOrder() { return Arrays.asList("Pos", "Size"); }
    }
    public static class ovrVector3f extends Structure {
        public float x, y, z;
        public ovrVector3f() {}
        public ovrVector3f(Pointer p) { super(p); }
        @Override protected List<String> getFieldOrder() { return Arrays.asList("x", "y", "z"); }
    }
    public static class ovrQuatf extends Structure {
        public float x, y, z, w;
        @Override protected List<String> getFieldOrder() { return Arrays.asList("x", "y", "z", "w"); }
    }
    public static class ovrPosef extends Structure {
        public ovrQuatf Orientation = new ovrQuatf();
        public ovrVector3f Position = new ovrVector3f();
        public ovrPosef() {}
        public ovrPosef(Pointer p) { super(p); }
        @Override protected List<String> getFieldOrder() { return Arrays.asList("Orientation", "Position"); }
    }
    public static class ovrFovPort extends Structure {
        public float UpTan, DownTan, LeftTan, RightTan;
        public ovrFovPort() {}
        public ovrFovPort(Pointer p) { super(p); }
        @Override protected List<String> getFieldOrder() { return Arrays.asList("UpTan", "DownTan", "LeftTan", "RightTan"); }
    }
    public static class ovrHmdDesc extends Structure {
        public int Type;
        public byte[] ProductName = new byte[64];
        public byte[] Manufacturer = new byte[64];
        public short VendorId, ProductId, FirmwareMajor, FirmwareMinor;
        public int HmdCaps, TrackingCaps;
        public ovrFovPort DefaultEyeFov0 = new ovrFovPort();
        public ovrFovPort DefaultEyeFov1 = new ovrFovPort();
        public ovrFovPort MaxEyeFov0 = new ovrFovPort();
        public ovrFovPort MaxEyeFov1 = new ovrFovPort();
        public int[] EyeRenderOrder = new int[2];
        public ovrSizei Resolution = new ovrSizei();
        public float DisplayRefreshRate;
        public ovrHmdDesc() {}
        public ovrHmdDesc(Pointer p) { super(p); }
        @Override protected List<String> getFieldOrder() {
            return Arrays.asList("Type", "ProductName", "Manufacturer", "VendorId", "ProductId",
                    "FirmwareMajor", "FirmwareMinor", "HmdCaps", "TrackingCaps",
                    "DefaultEyeFov0", "DefaultEyeFov1", "MaxEyeFov0", "MaxEyeFov1",
                    "EyeRenderOrder", "Resolution", "DisplayRefreshRate");
        }
    }
    public static class ovrTextureHeader extends Structure {
        public int API;
        public ovrSizei TextureSize = new ovrSizei();
        public int MipLevels;
        public int Format;
        public int SampleCount;
        public ovrTextureHeader() {}
        public ovrTextureHeader(Pointer p) { super(p); }
        @Override protected List<String> getFieldOrder() {
            return Arrays.asList("API", "TextureSize", "MipLevels", "Format", "SampleCount");
        }
    }
    public static class ovrTexture extends Structure {
        public ovrTextureHeader Header = new ovrTextureHeader();
        public long[] PlatformData = new long[8];
        @Override protected List<String> getFieldOrder() { return Arrays.asList("Header", "PlatformData"); }
    }
    public static class ovrSwapTextureSet extends Structure {
        public Pointer Textures;
        public int TextureCount;
        public int CurrentIndex;
        public ovrSwapTextureSet() {}
        public ovrSwapTextureSet(Pointer p) { super(p); }
        @Override protected List<String> getFieldOrder() { return Arrays.asList("Textures", "TextureCount", "CurrentIndex"); }
    }
}