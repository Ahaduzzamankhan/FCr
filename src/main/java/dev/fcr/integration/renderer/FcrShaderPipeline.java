package dev.fcr.integration.renderer;

import dev.fcr.integration.fabric.FcrMod;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Custom OpenGL 3.3 shader program for FCR's direct terrain pipeline.
 * Loads {@code fcr_terrain.vsh} / {@code fcr_terrain.fsh}, caches uniform locations once, and
 * avoids vanilla's {@code TerrainVertexBuffer} texelFetch indirection.
 */
public final class FcrShaderPipeline implements AutoCloseable {
    private static final String VSH_PATH = "/assets/fcr/shaders/fcr_terrain.vsh";
    private static final String FSH_PATH = "/assets/fcr/shaders/fcr_terrain.fsh";

    private int programId;
    private int uProjMat = -1;
    private int uModelViewMat = -1;
    private int uChunkOffset = -1;
    private int uBlockTex = -1;
    private int uLightTex = -1;
    private int uFogColor = -1;
    private int uFogStart = -1;
    private int uFogEnd = -1;
    private int uAlphaCutout = -1;
    private boolean failed;

    public boolean ensureCompiled() {
        if (programId != 0) {
            return true;
        }
        if (failed) {
            return false;
        }
        try {
            String vshSrc = loadResource(VSH_PATH);
            String fshSrc = loadResource(FSH_PATH);
            int vsh = compileShader(GL33C.GL_VERTEX_SHADER, vshSrc, VSH_PATH);
            int fsh = compileShader(GL33C.GL_FRAGMENT_SHADER, fshSrc, FSH_PATH);
            int prog = GL33C.glCreateProgram();
            GL33C.glAttachShader(prog, vsh);
            GL33C.glAttachShader(prog, fsh);
            GL33C.glLinkProgram(prog);
            GL33C.glDeleteShader(vsh);
            GL33C.glDeleteShader(fsh);

            if (GL33C.glGetProgrami(prog, GL33C.GL_LINK_STATUS) == GL33C.GL_FALSE) {
                String log = GL33C.glGetProgramInfoLog(prog);
                GL33C.glDeleteProgram(prog);
                throw new IllegalStateException("FCR terrain shader link failed: " + log);
            }

            programId = prog;
            uProjMat = GL33C.glGetUniformLocation(prog, "u_ProjMat");
            uModelViewMat = GL33C.glGetUniformLocation(prog, "u_ModelViewMat");
            uChunkOffset = GL33C.glGetUniformLocation(prog, "u_ChunkOffset");
            uBlockTex = GL33C.glGetUniformLocation(prog, "u_BlockTex");
            uLightTex = GL33C.glGetUniformLocation(prog, "u_LightTex");
            uFogColor = GL33C.glGetUniformLocation(prog, "u_FogColor");
            uFogStart = GL33C.glGetUniformLocation(prog, "u_FogStart");
            uFogEnd = GL33C.glGetUniformLocation(prog, "u_FogEnd");
            uAlphaCutout = GL33C.glGetUniformLocation(prog, "u_AlphaCutout");

            GL33C.glUseProgram(prog);
            if (uBlockTex >= 0) {
                GL33C.glUniform1i(uBlockTex, 0);
            }
            if (uLightTex >= 0) {
                GL33C.glUniform1i(uLightTex, 1);
            }
            GL33C.glUseProgram(0);
            FcrMod.LOGGER.info("[FCR] Compiled custom OpenGL 3.3 terrain shader pipeline (program={})", prog);
            return true;
        } catch (Throwable t) {
            failed = true;
            FcrMod.LOGGER.error("[FCR] Failed to initialize custom OpenGL 3.3 terrain shader pipeline", t);
            return false;
        }
    }

    public int programId() {
        return programId;
    }

    public void bind() {
        GL33C.glUseProgram(programId);
    }

    public void setFrameUniforms(float[] projMat16,
                                 float[] modelViewMat16,
                                 float fogR,
                                 float fogG,
                                 float fogB,
                                 float fogA,
                                 float fogStart,
                                 float fogEnd,
                                 float alphaCutout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer buf = stack.mallocFloat(16);
            if (uProjMat >= 0) {
                buf.put(projMat16, 0, 16).flip();
                GL33C.glUniformMatrix4fv(uProjMat, false, buf);
            }
            if (uModelViewMat >= 0) {
                buf.clear();
                buf.put(modelViewMat16, 0, 16).flip();
                GL33C.glUniformMatrix4fv(uModelViewMat, false, buf);
            }
        }
        if (uFogColor >= 0) {
            GL33C.glUniform4f(uFogColor, fogR, fogG, fogB, fogA);
        }
        if (uFogStart >= 0) {
            GL33C.glUniform1f(uFogStart, fogStart);
        }
        if (uFogEnd >= 0) {
            GL33C.glUniform1f(uFogEnd, fogEnd);
        }
        if (uAlphaCutout >= 0) {
            GL33C.glUniform1f(uAlphaCutout, alphaCutout);
        }
    }

    public void setChunkOffset(float x, float y, float z) {
        if (uChunkOffset >= 0) {
            GL33C.glUniform3f(uChunkOffset, x, y, z);
        }
    }

    public void bindTextures(int blockAtlasGlId, int lightmapGlId) {
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, blockAtlasGlId);
        GL33C.glActiveTexture(GL33C.GL_TEXTURE1);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, lightmapGlId);
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0);
    }

    @Override
    public void close() {
        if (programId != 0) {
            GL33C.glDeleteProgram(programId);
            programId = 0;
        }
    }

    private static int compileShader(int type, String source, String label) {
        int id = GL33C.glCreateShader(type);
        GL33C.glShaderSource(id, source);
        GL33C.glCompileShader(id);
        if (GL33C.glGetShaderi(id, GL33C.GL_COMPILE_STATUS) == GL33C.GL_FALSE) {
            String log = GL33C.glGetShaderInfoLog(id);
            GL33C.glDeleteShader(id);
            throw new IllegalStateException("Shader compile failed (" + label + "): " + log);
        }
        return id;
    }

    private static String loadResource(String path) throws IOException {
        try (InputStream in = FcrShaderPipeline.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("Missing shader resource: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
