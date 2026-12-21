package com.local.meatlight;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.nio.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Direct Camera2 SurfaceTexture -> OES sampler. No CPU pixel copy in the live path. */
public final class FastPreview extends GLSurfaceView implements GLSurfaceView.Renderer {
    public interface Listener {
        void ready(SurfaceTexture target,int maxTexture);
        void fps(float rendered);
        void calibrated(float[] gain);
        void saved(byte[] rgba,int w,int h);
        void error(String message);
    }
    private static final String V=
        "attribute vec2 pos; attribute vec2 uv; varying vec2 t; void main(){gl_Position=vec4(pos,0.,1.);t=uv;}";
    private static final String F=
        "#extension GL_OES_EGL_image_external : require\n"+
        "precision highp float; varying vec2 t; uniform samplerExternalOES cam; uniform mat4 texMatrix;"+
        "uniform vec4 region; uniform vec3 gain; uniform int mode;"+
        "vec3 lin(vec3 c){return mix(c/12.92,pow((c+0.055)/1.055,vec3(2.4)),step(vec3(0.04045),c));}"+
        "vec3 enc(vec3 c){c=clamp(c,0.,1.);return mix(c*12.92,1.055*pow(c,vec3(1./2.4))-.055,step(vec3(.0031308),c));}"+
        "void main(){vec2 p=region.xy+t*region.zw;"+
        "vec3 c=texture2D(cam,(texMatrix*vec4(p,0.,1.)).xy).rgb;"+
        "if(mode==1||(mode==2&&t.x<.5)){gl_FragColor=vec4(c,1.);return;}"+
        "gl_FragColor=vec4(enc(lin(c)*gain),1.);}";
    private final Listener listener;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AtomicBoolean pending=new AtomicBoolean();
    private volatile SurfaceTexture texture;
    private int tex,program,pPos,pUv,uTex,uMatrix,uRegion,uGain,uMode,maxTexture;
    private int viewW,viewH,streamW=1920,streamH=1080,rotation=90,rotationOffset=0;
    private final float[] transform=new float[16];
    private volatile FastColor.Mapping mapping;
    private final FloatBuffer vertices=ByteBuffer.allocateDirect(16*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private volatile float[] gains={1,1,1};
    private volatile int mode=0;
    private volatile boolean fill=true;
    private volatile boolean hasFrame;
    private boolean failed;
    private long timestamp,lastMeter;
    private int count;
    private volatile FastColor.Geometry geometry;
    public FastPreview(Context c,Listener l){
        super(c);listener=l;
        vertices.put(new float[]{-1,-1,0,1,1,-1,1,1,-1,1,0,0,1,1,1,0}).position(0);
        setEGLContextClientVersion(2);setPreserveEGLContextOnPause(true);setRenderer(this);
        setRenderMode(RENDERMODE_WHEN_DIRTY);
    }
    private void error(String s){main.post(()->listener.error(s));}
    public void stream(int w,int h,int r){
        queueEvent(()->{streamW=w;streamH=h;rotation=r;mapping=null;geometry=null;hasFrame=false;timestamp=0;count=0;lastMeter=0;});requestRender();
    }
    public void rotationOffset(int value){queueEvent(()->{rotationOffset=FastColor.normalizeRotation(value);mapping=null;geometry=null;});requestRender();}
    public String orientationInfo(){FastColor.Mapping m=mapping;return m==null?"等待纹理":("纹理 "+m.textureRotation+"° / 补偿 "+m.residualRotation+"° / 输出 "+m.width+"×"+m.height);}
    public void style(float[] g,int m,boolean f){gains=g.clone();mode=m;fill=f;requestRender();}
    public boolean hasFrame(){return hasFrame;}
    public void clear(){queueEvent(()->{hasFrame=false;mapping=null;geometry=null;timestamp=0;count=0;lastMeter=0;});requestRender();}
    private int compile(int type,String src){
        int s=GLES20.glCreateShader(type);GLES20.glShaderSource(s,src);GLES20.glCompileShader(s);
        int[] ok=new int[1];GLES20.glGetShaderiv(s,GLES20.GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0){String log=GLES20.glGetShaderInfoLog(s);GLES20.glDeleteShader(s);throw new IllegalStateException(log);}return s;
    }
    @Override public void onSurfaceCreated(GL10 gl,EGLConfig config){
        try{
            if(texture!=null)texture.release();texture=null;hasFrame=false;mapping=null;geometry=null;failed=false;pending.set(false);timestamp=0;count=0;lastMeter=0;
            int a=compile(GLES20.GL_VERTEX_SHADER,V),b=compile(GLES20.GL_FRAGMENT_SHADER,F);
            program=GLES20.glCreateProgram();GLES20.glAttachShader(program,a);GLES20.glAttachShader(program,b);GLES20.glLinkProgram(program);GLES20.glDeleteShader(a);GLES20.glDeleteShader(b);
            int[] ok=new int[1];GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,ok,0);if(ok[0]==0)throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
            pPos=GLES20.glGetAttribLocation(program,"pos");pUv=GLES20.glGetAttribLocation(program,"uv");
            uTex=GLES20.glGetUniformLocation(program,"cam");uMatrix=GLES20.glGetUniformLocation(program,"texMatrix");
            uRegion=GLES20.glGetUniformLocation(program,"region");
            uGain=GLES20.glGetUniformLocation(program,"gain");uMode=GLES20.glGetUniformLocation(program,"mode");
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE,ok,0);maxTexture=ok[0];
            GLES20.glGenTextures(1,ok,0);tex=ok[0];GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,tex);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
            texture=new SurfaceTexture(tex);SurfaceTexture target=texture;
            target.setOnFrameAvailableListener(t->{if(t==texture){pending.set(true);requestRender();}},main);
            main.post(()->listener.ready(target,maxTexture));
        }catch(Exception e){failed=true;error("GPU 预览初始化失败："+e.getMessage());}
    }
    @Override public void onSurfaceChanged(GL10 gl,int w,int h){viewW=w;viewH=h;}
    private int orientedW(){return mapping.width;}
    private int orientedH(){return mapping.height;}
    private void draw(int x,int y,int w,int h,float rx,float ry,float rw,float rh,int m,float[] g){
        GLES20.glViewport(x,y,w,h);GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,tex);
        GLES20.glUniform1i(uTex,0);GLES20.glUniformMatrix4fv(uMatrix,1,false,mapping.matrix,0);
        GLES20.glUniform4f(uRegion,rx,ry,rw,rh);GLES20.glUniform1i(uMode,m);
        GLES20.glUniform3fv(uGain,1,g,0);
        vertices.position(0);GLES20.glVertexAttribPointer(pPos,2,GLES20.GL_FLOAT,false,16,vertices);GLES20.glEnableVertexAttribArray(pPos);
        vertices.position(2);GLES20.glVertexAttribPointer(pUv,2,GLES20.GL_FLOAT,false,16,vertices);GLES20.glEnableVertexAttribArray(pUv);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
    }
    @Override public void onDrawFrame(GL10 gl){
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,0);
        GLES20.glViewport(0,0,viewW,viewH);GLES20.glClearColor(0,0,0,1);GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if(failed||texture==null)return;
        try{
            if(pending.getAndSet(false)){
                texture.updateTexImage();texture.getTransformMatrix(transform);
                mapping=FastColor.mapping(transform,streamW,streamH,rotation,rotationOffset);
                long ts=texture.getTimestamp();
                if(ts!=0&&ts!=timestamp){
                    timestamp=ts;hasFrame=true;count++;
                    long now=SystemClock.elapsedRealtime();
                    if(lastMeter==0){lastMeter=now;count=0;}
                    else if(now-lastMeter>=1000){
                        float rate=count*1000f/(now-lastMeter);lastMeter=now;count=0;main.post(()->listener.fps(rate));
                    }
                }
            }
            if(!hasFrame)return;
            if(mapping==null)mapping=FastColor.mapping(transform,streamW,streamH,rotation,rotationOffset);
            FastColor.Geometry g=FastColor.geometry(viewW,viewH,orientedW(),orientedH(),fill);geometry=g;
            draw(g.vx,viewH-g.vy-g.vh,g.vw,g.vh,(1-g.sx)/2,(1-g.sy)/2,g.sx,g.sy,mode,gains);
        }catch(Exception e){failed=true;error("实时预览失败："+e.getMessage());}
    }
    /** Read back a tiny original-texture patch only after a user taps. */
    public void calibrateAt(float x,float y){
        FastColor.Geometry g=geometry;float[] pt=g==null?null:g.point(x,y);
        if(pt==null){main.post(()->listener.calibrated(null));return;}
        queueEvent(()->{
            if(!hasFrame||failed||mapping==null){main.post(()->listener.calibrated(null));return;}
            try{
                float rw=Math.min(.06f,Math.max(.012f,32f/orientedW())),rh=Math.min(.06f,Math.max(.012f,32f/orientedH()));
                float xx=FastColor.clamp(pt[0]-rw/2,0,1-rw),yy=FastColor.clamp(pt[1]-rh/2,0,1-rh);
                byte[] pixels=read(16,16,xx,yy,rw,rh,1,new float[]{1,1,1});
                float[] result=FastColor.calibration(pixels);
                main.post(()->listener.calibrated(result));
            }catch(Exception e){main.post(()->listener.calibrated(null));error("校准采样失败："+e.getMessage());}
        });requestRender();
    }
    /** Snapshot of entire corrected stream, not cropped screen or RAW. Readback only on demand. */
    public void snapshot(){
        queueEvent(()->{
            if(!hasFrame||failed||mapping==null){error("还没有实时画面");return;}
            try{
                int w=orientedW(),h=orientedH();
                if(w>maxTexture||h>maxTexture||(long)w*h>24000000L)throw new IllegalStateException("当前分辨率超出导出内存限制，请降低预览分辨率");
                byte[] data=read(w,h,0,0,1,1,0,gains);
                main.post(()->listener.saved(data,w,h));
            }catch(Exception|OutOfMemoryError e){error("保存失败："+e.getMessage());}
        });requestRender();
    }
    private byte[] read(int w,int h,float x,float y,float rw,float rh,int m,float[] g){
        int[] f=new int[1],t=new int[1];GLES20.glGenFramebuffers(1,f,0);GLES20.glGenTextures(1,t,0);
        try{
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,t[0]);GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_NEAREST);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,w,h,0,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,null);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,f[0]);GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,GLES20.GL_COLOR_ATTACHMENT0,GLES20.GL_TEXTURE_2D,t[0],0);
            if(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)!=GLES20.GL_FRAMEBUFFER_COMPLETE)throw new IllegalStateException("GPU framebuffer");
            draw(0,0,w,h,x,y,rw,rh,m,g);
            ByteBuffer buf=ByteBuffer.allocateDirect(w*h*4);GLES20.glReadPixels(0,0,w,h,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,buf);
            int err=GLES20.glGetError();if(err!=GLES20.GL_NO_ERROR)throw new IllegalStateException("GPU "+err);
            byte[] bytes=new byte[w*h*4];buf.position(0);buf.get(bytes);return bytes;
        }finally{
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,0);GLES20.glDeleteFramebuffers(1,f,0);GLES20.glDeleteTextures(1,t,0);
        }
    }
}
