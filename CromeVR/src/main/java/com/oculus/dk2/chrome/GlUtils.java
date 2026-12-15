package com.oculus.dk2.chrome;

public class GlUtils {

    public static float[] getProjectionMatrix(OvrTypes.ovrFovPort fov) {
        float[] m = new float[16];
        float znear = 0.1f, zfar = 500.0f;
        m[0] = 2.0f / (fov.RightTan + fov.LeftTan);
        m[5] = 2.0f / (fov.UpTan + fov.DownTan);
        m[8] = (fov.RightTan - fov.LeftTan) / (fov.RightTan + fov.LeftTan);
        m[9] = (fov.UpTan - fov.DownTan) / (fov.UpTan + fov.DownTan);
        m[10] = -(zfar + znear) / (zfar - znear);
        m[11] = -1.0f;
        m[14] = -2.0f * zfar * znear / (zfar - znear);
        return m;
    }

    public static float[] lookAtRH(float[] eye, float[] target, float[] up) {
        float[] f = normalize(new float[]{target[0] - eye[0], target[1] - eye[1], target[2] - eye[2]});
        float[] s = normalize(cross(f, up));
        float[] u = cross(s, f);

        float[] m = new float[16];
        m[0] = s[0]; m[4] = s[1]; m[8] = s[2]; m[12] = -dot(s, eye);
        m[1] = u[0]; m[5] = u[1]; m[9] = u[2]; m[13] = -dot(u, eye);
        m[2] = -f[0]; m[6] = -f[1]; m[10] = -f[2]; m[14] = dot(f, eye);
        m[3] = 0; m[7] = 0; m[11] = 0; m[15] = 1;
        return m;
    }

    public static float[] normalize(float[] v) {
        float len = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (len == 0) return new float[]{0, 0, 0};
        return new float[]{v[0] / len, v[1] / len, v[2] / len};
    }

    public static float[] cross(float[] a, float[] b) {
        return new float[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    public static float dot(float[] a, float[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    public static float[] quatFromAxisAngle(float x, float y, float z, float angle) {
        float half = angle * 0.5f;
        float s = (float) Math.sin(half), c = (float) Math.cos(half);
        return new float[]{x * s, y * s, z * s, c};
    }

    public static float[] quatMultiply(float[] a, float[] b) {
        float ax = a[0], ay = a[1], az = a[2], aw = a[3];
        float bx = b[0], by = b[1], bz = b[2], bw = b[3];
        return new float[]{
                aw * bx + ax * bw + ay * bz - az * by,
                aw * by - ax * bz + ay * bw + az * bx,
                aw * bz + ax * by - ay * bx + az * bw,
                aw * bw - ax * bx - ay * by - az * bz
        };
    }

    public static float[] quatRotate(float[] q, float vx, float vy, float vz) {
        float qx = q[0], qy = q[1], qz = q[2], qw = q[3];
        float cx = qy * vz - qz * vy + qw * vx;
        float cy = qz * vx - qx * vz + qw * vy;
        float cz = qx * vy - qy * vx + qw * vz;
        float ccx = qy * cz - qz * cy;
        float ccy = qz * cx - qx * cz;
        float ccz = qx * cy - qy * cx;
        return new float[]{vx + 2.0f * ccx, vy + 2.0f * ccy, vz + 2.0f * ccz};
    }
}