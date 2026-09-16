package com.arfind.lab.spatial;

import android.opengl.GLES11Ext;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import com.google.ar.core.*;
import java.nio.*;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public final class CameraRenderer implements GLSurfaceView.Renderer {
    public interface Listener {
        Session session();
        boolean cameraActive();
        void frame(Frame frame);
        void tick();
        void failure(Exception error);
        int rotation();
    }
    private final Listener listener;
    private final FloatBuffer vertices=buffer(new float[]{-1,-1,1,-1,-1,1,1,1});
    private final FloatBuffer textureCoordinates=buffer(new float[8]);
    private int texture,program,width=1,height=1;
    private Session boundSession;
    public CameraRenderer(Listener listener) { this.listener=listener; }
    public void onSurfaceCreated(GL10 gl,EGLConfig config) {
        int[] names=new int[1]; GLES30.glGenTextures(1,names,0); texture=names[0];
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,texture);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES30.GL_TEXTURE_MIN_FILTER,GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES30.GL_TEXTURE_MAG_FILTER,GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES30.GL_TEXTURE_WRAP_S,GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES30.GL_TEXTURE_WRAP_T,GLES30.GL_CLAMP_TO_EDGE);
        int vertex=shader(GLES30.GL_VERTEX_SHADER,"#version 300 es\nin vec2 aPosition; in vec2 aUv; out vec2 uv; void main(){uv=aUv;gl_Position=vec4(aPosition,0.0,1.0);}");
        int fragment=shader(GLES30.GL_FRAGMENT_SHADER,"#version 300 es\n#extension GL_OES_EGL_image_external_essl3 : require\nprecision mediump float;uniform samplerExternalOES uCamera;in vec2 uv;out vec4 color;void main(){color=texture(uCamera,uv);}");
        program=GLES30.glCreateProgram(); GLES30.glAttachShader(program,vertex); GLES30.glAttachShader(program,fragment); GLES30.glLinkProgram(program);
        int[] linked=new int[1]; GLES30.glGetProgramiv(program,GLES30.GL_LINK_STATUS,linked,0);
        GLES30.glDeleteShader(vertex); GLES30.glDeleteShader(fragment);
        if(linked[0]==0) throw new IllegalStateException(GLES30.glGetProgramInfoLog(program));
        boundSession=null;
    }
    public void onSurfaceChanged(GL10 gl,int width,int height) {
        this.width=width; this.height=height; boundSession=null;
        GLES30.glViewport(0,0,width,height);
    }
    public void onDrawFrame(GL10 gl) {
        GLES30.glClearColor(0.04f,0.05f,0.05f,1); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT|GLES30.GL_DEPTH_BUFFER_BIT);
        try {
            listener.tick(); Session session=listener.session(); if(session==null||!listener.cameraActive()) return;
            if(boundSession!=session) { session.setCameraTextureName(texture); boundSession=session; }
            session.setDisplayGeometry(listener.rotation(),width,height);
            Frame frame=session.update();
            if(frame.getTimestamp()!=0) {
                vertices.rewind(); textureCoordinates.rewind();
                frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,vertices,Coordinates2d.TEXTURE_NORMALIZED,textureCoordinates);
                GLES30.glDisable(GLES30.GL_DEPTH_TEST); GLES30.glUseProgram(program);
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,texture);
                GLES30.glUniform1i(GLES30.glGetUniformLocation(program,"uCamera"),0);
                int pos=GLES30.glGetAttribLocation(program,"aPosition"),uv=GLES30.glGetAttribLocation(program,"aUv");
                vertices.rewind(); textureCoordinates.rewind(); GLES30.glEnableVertexAttribArray(pos); GLES30.glEnableVertexAttribArray(uv);
                GLES30.glVertexAttribPointer(pos,2,GLES30.GL_FLOAT,false,0,vertices); GLES30.glVertexAttribPointer(uv,2,GLES30.GL_FLOAT,false,0,textureCoordinates);
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP,0,4); GLES30.glDisableVertexAttribArray(pos); GLES30.glDisableVertexAttribArray(uv);
                listener.frame(frame);
            }
        } catch(Exception e) { listener.failure(e); }
    }
    private static int shader(int type,String source) {
        int shader=GLES30.glCreateShader(type); GLES30.glShaderSource(shader,source); GLES30.glCompileShader(shader);
        int[] status=new int[1]; GLES30.glGetShaderiv(shader,GLES30.GL_COMPILE_STATUS,status,0);
        if(status[0]==0) throw new IllegalStateException(GLES30.glGetShaderInfoLog(shader)); return shader;
    }
    private static FloatBuffer buffer(float[] values) { FloatBuffer b=ByteBuffer.allocateDirect(values.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer(); b.put(values).rewind(); return b; }
}
