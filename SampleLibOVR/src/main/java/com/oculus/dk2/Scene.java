package com.oculus.dk2;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

public class Scene {
    private int programId;
    private int vpLoc, modelLoc, colorLoc;

    private int cubeVao, cubeVbo, cubeIbo;
    private int groundVao, groundVbo;
    private int gridVao, gridVbo;
    private int gridVertexCount;

    // Ориентиры вокруг старта
    private final float[][] objPos = {
            { 5, 0.5f,  -5}, {-5, 0.5f,  -5}, { 0, 0.5f, -10},
            { 10, 1.0f, -15}, {-10, 1.0f, -15}, { 0, 2.0f, -20},
            { 15, 0.5f, -25}, {-15, 0.5f, -25}, { 0, 0.5f, -30}
    };
    private final float[][] objCol = {
            {1, 0, 0}, {0, 1, 0}, {0, 0, 1},
            {1, 1, 0}, {1, 0, 1}, {0, 1, 1},
            {1, 0.5f, 0}, {1, 1, 1}, {0.5f, 0.5f, 0.5f}
    };

    public Scene() {
        setupShaders();
        setupCube();
        setupGround();
        setupGrid();
    }

    private void setupShaders() {
        String vs =
                "#version 330\n" +
                        "layout(location = 0) in vec3 position;\n" +
                        "uniform mat4 vp;\n" +
                        "uniform mat4 model;\n" +
                        "void main() {\n" +
                        "   gl_Position = vp * model * vec4(position, 1.0);\n" +
                        "}\n";
        String fs =
                "#version 330\n" +
                        "uniform vec3 color;\n" +
                        "out vec4 outColor;\n" +
                        "void main() {\n" +
                        "   outColor = vec4(color, 1.0);\n" +
                        "}\n";

        int v = compileShader(GL20.GL_VERTEX_SHADER, vs, "scene-vs");
        int f = compileShader(GL20.GL_FRAGMENT_SHADER, fs, "scene-fs");

        programId = GL20.glCreateProgram();
        GL20.glAttachShader(programId, v);
        GL20.glAttachShader(programId, f);
        GL20.glBindAttribLocation(programId, 0, "position");
        GL20.glLinkProgram(programId);
        if (GL20.glGetProgrami(programId, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(programId);
            GL20.glDeleteProgram(programId);
            throw new IllegalStateException("Program link failed: " + log);
        }
        GL20.glDetachShader(programId, v);
        GL20.glDetachShader(programId, f);
        GL20.glDeleteShader(v);
        GL20.glDeleteShader(f);

        vpLoc    = GL20.glGetUniformLocation(programId, "vp");
        modelLoc = GL20.glGetUniformLocation(programId, "model");
        colorLoc = GL20.glGetUniformLocation(programId, "color");

        System.out.println("Scene program OK, id=" + programId
                + ", vp=" + vpLoc + ", model=" + modelLoc + ", color=" + colorLoc);
    }

    private int compileShader(int type, String src, String name) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(id);
            GL20.glDeleteShader(id);
            throw new IllegalStateException("Shader '" + name + "' failed: " + log);
        }
        return id;
    }

    private void setupCube() {
        float[] v = {
                // Front
                -0.5f,-0.5f, 0.5f,  0.5f,-0.5f, 0.5f,  0.5f, 0.5f, 0.5f, -0.5f, 0.5f, 0.5f,
                // Back
                -0.5f,-0.5f,-0.5f, -0.5f, 0.5f,-0.5f,  0.5f, 0.5f,-0.5f,  0.5f,-0.5f,-0.5f,
                // Top
                -0.5f, 0.5f,-0.5f, -0.5f, 0.5f, 0.5f,  0.5f, 0.5f, 0.5f,  0.5f, 0.5f,-0.5f,
                // Bottom
                -0.5f,-0.5f,-0.5f,  0.5f,-0.5f,-0.5f,  0.5f,-0.5f, 0.5f, -0.5f,-0.5f, 0.5f,
                // Left
                -0.5f,-0.5f,-0.5f, -0.5f,-0.5f, 0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f,-0.5f,
                // Right
                0.5f,-0.5f,-0.5f,  0.5f, 0.5f,-0.5f,  0.5f, 0.5f, 0.5f,  0.5f,-0.5f, 0.5f
        };
        int[] idx = {
                0,1,2, 2,3,0,  4,5,6, 6,7,4,  8,9,10, 10,11,8,
                12,13,14, 14,15,12,  16,17,18, 18,19,16,  20,21,22, 22,23,20
        };

        cubeVao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(cubeVao);
        cubeVbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, cubeVbo);
        FloatBuffer fb = MemoryUtil.memAllocFloat(v.length);
        fb.put(v).flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, fb, GL15.GL_STATIC_DRAW);
        MemoryUtil.memFree(fb);

        cubeIbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, cubeIbo);
        IntBuffer ib = MemoryUtil.memAllocInt(idx.length);
        ib.put(idx).flip();
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, ib, GL15.GL_STATIC_DRAW);
        MemoryUtil.memFree(ib);

        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 3 * Float.BYTES, 0);
        GL20.glEnableVertexAttribArray(0);
        GL30.glBindVertexArray(0);
    }

    private void setupGround() {
        float s = 200f;
        float[] v = {
                -s, 0f, -s,
                s, 0f, -s,
                s, 0f,  s,
                -s, 0f,  s
        };
        groundVao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(groundVao);
        groundVbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, groundVbo);
        FloatBuffer fb = MemoryUtil.memAllocFloat(v.length);
        fb.put(v).flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, fb, GL15.GL_STATIC_DRAW);
        MemoryUtil.memFree(fb);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 3 * Float.BYTES, 0);
        GL20.glEnableVertexAttribArray(0);
        GL30.glBindVertexArray(0);
    }

    private void setupGrid() {
        final float half = 200f;
        final float step = 5f;
        int lines = (int) ((half * 2) / step) + 1;
        int vertCount = lines * 2 * 2; // X-линии + Z-линии
        float[] v = new float[vertCount * 3];
        int p = 0;

        for (float x = -half; x <= half; x += step) {
            v[p++] = x; v[p++] = 0.02f; v[p++] = -half;
            v[p++] = x; v[p++] = 0.02f; v[p++] =  half;
        }
        for (float z = -half; z <= half; z += step) {
            v[p++] = -half; v[p++] = 0.02f; v[p++] = z;
            v[p++] =  half; v[p++] = 0.02f; v[p++] = z;
        }
        gridVertexCount = p / 3;

        gridVao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(gridVao);
        gridVbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, gridVbo);
        FloatBuffer fb = MemoryUtil.memAllocFloat(v.length);
        fb.put(v).flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, fb, GL15.GL_STATIC_DRAW);
        MemoryUtil.memFree(fb);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 3 * Float.BYTES, 0);
        GL20.glEnableVertexAttribArray(0);
        GL30.glBindVertexArray(0);

        System.out.println("Grid built: vertices=" + gridVertexCount);
    }

    public void render(float[] vp) {
        GL20.glUseProgram(programId);
        GL20.glUniformMatrix4fv(vpLoc, false, vp);

        // Земля
        GL20.glUniformMatrix4fv(modelLoc, false, identity());
        GL20.glUniform3f(colorLoc, 0.05f, 0.15f, 0.05f);
        GL30.glBindVertexArray(groundVao);
        GL11.glDrawArrays(GL11.GL_TRIANGLE_FAN, 0, 4);

        // Сетка
        GL20.glUniform3f(colorLoc, 0.20f, 0.50f, 0.20f);
        GL30.glBindVertexArray(gridVao);
        GL11.glDrawArrays(GL11.GL_LINES, 0, gridVertexCount);

        // Объекты-ориентиры
        GL30.glBindVertexArray(cubeVao);
        for (int i = 0; i < objPos.length; i++) {
            float[] model = translation(objPos[i][0], objPos[i][1], objPos[i][2]);
            GL20.glUniformMatrix4fv(modelLoc, false, model);
            GL20.glUniform3f(colorLoc, objCol[i][0], objCol[i][1], objCol[i][2]);
            GL11.glDrawElements(GL11.GL_TRIANGLES, 36, GL11.GL_UNSIGNED_INT, 0);
        }

        GL30.glBindVertexArray(0);
        GL20.glUseProgram(0);
    }

    private static float[] identity() {
        float[] m = new float[16];
        m[0] = m[5] = m[10] = m[15] = 1f;
        return m;
    }

    private static float[] translation(float x, float y, float z) {
        float[] m = identity();
        m[12] = x; m[13] = y; m[14] = z;
        return m;
    }

    public void cleanup() {
        GL15.glDeleteBuffers(cubeVbo);
        GL15.glDeleteBuffers(cubeIbo);
        GL30.glDeleteVertexArrays(cubeVao);
        GL15.glDeleteBuffers(groundVbo);
        GL30.glDeleteVertexArrays(groundVao);
        GL15.glDeleteBuffers(gridVbo);
        GL30.glDeleteVertexArrays(gridVao);
        GL20.glDeleteProgram(programId);
    }
}