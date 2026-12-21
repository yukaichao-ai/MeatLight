package com.local.meatlight;

import android.content.Context;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.view.MotionEvent;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** The preview uploads only reduced linear RGB. Gain, color transform and gamma run in fragment shader. */
public final class LinearPreview extends GLSurfaceView implements GLSurfaceView.Renderer {
    public interface Callback{void point(float x,float y);void error(String text);}
    private static final String VS="#version 300 es\nlayout(location=0) in vec2 pos; layout(location=1) in vec2 uv; out vec2 tex; void main(){tex=uv;gl_Position=vec4(pos,0.0,1.0);}";
    private static final String FS="#version 300 es\nprecision highp float; in vec2 tex; out vec4 frag; uniform sampler2D pixels; uniform vec3 gain; uniform mat3 color; uniform int viewMode; uniform int showMask; vec3 encode(vec3 x){x=clamp(x,0.0,1.0);return mix(12.92*x,1.055*pow(x,vec3(1.0/2.4))-0.055,step(vec3(0.0031308),x));} void main(){vec4 p=texture(pixels,tex);bool original=viewMode==1||(viewMode==2&&tex.x<0.5);if(!original&&showMask==1&&p.a<0.5){frag=vec4(1.0,0.0,1.0,1.0);return;}vec3 c=original?p.rgb:color*(p.rgb*gain);frag=vec4(encode(c),1.0);}";
    private static final class State{
        final RawMath.Frame frame;final float[] gain,matrix;final int mode;final boolean mask;
        State(RawMath.Frame f,float[] g,float[] m,int v,boolean k){frame=f;gain=g.clone();matrix=m.clone();mode=v;mask=k;}
    }
    private volatile State state;
    private final Callback callback;
    private int program,texture,vao,vbo,screenW,screenH,locGain,locColor,locMode,locMask;
    private RawMath.Frame uploaded;
    private FloatBuffer buffer;
    private volatile boolean failed;
    public LinearPreview(Context c,Callback cb){
        super(c);callback=cb;setEGLContextClientVersion(3);setPreserveEGLContextOnPause(true);setRenderer(this);setRenderMode(RENDERMODE_WHEN_DIRTY);
    }
    public void display(RawMath.Frame f,float[] gain,float[] matrix,int mode,boolean mask){
        state=new State(f,gain,matrix,mode,mask);requestRender();
    }
    private static int shader(int type,String source){
        int s=GLES30.glCreateShader(type);GLES30.glShaderSource(s,source);GLES30.glCompileShader(s);int[] ok=new int[1];GLES30.glGetShaderiv(s,GLES30.GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0){String err=GLES30.glGetShaderInfoLog(s);GLES30.glDeleteShader(s);throw new IllegalStateException(err);}return s;
    }
    @Override public void onSurfaceCreated(GL10 unused,EGLConfig config){
        try{
            failed=false;uploaded=null;int a=shader(GLES30.GL_VERTEX_SHADER,VS),b=shader(GLES30.GL_FRAGMENT_SHADER,FS);
            program=GLES30.glCreateProgram();GLES30.glAttachShader(program,a);GLES30.glAttachShader(program,b);GLES30.glLinkProgram(program);GLES30.glDeleteShader(a);GLES30.glDeleteShader(b);
            int[] ok=new int[1];GLES30.glGetProgramiv(program,GLES30.GL_LINK_STATUS,ok,0);if(ok[0]==0)throw new IllegalStateException(GLES30.glGetProgramInfoLog(program));
            locGain=GLES30.glGetUniformLocation(program,"gain");locColor=GLES30.glGetUniformLocation(program,"color");locMode=GLES30.glGetUniformLocation(program,"viewMode");locMask=GLES30.glGetUniformLocation(program,"showMask");
            int[] names=new int[1];GLES30.glGenTextures(1,names,0);texture=names[0];GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,texture);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_MIN_FILTER,GLES30.GL_NEAREST);GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_MAG_FILTER,GLES30.GL_NEAREST);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_WRAP_S,GLES30.GL_CLAMP_TO_EDGE);GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_WRAP_T,GLES30.GL_CLAMP_TO_EDGE);
            float[] vertices={-1,-1,0,1, 1,-1,1,1, -1,1,0,0, 1,1,1,0};
            FloatBuffer vb=ByteBuffer.allocateDirect(vertices.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();vb.put(vertices).position(0);
            GLES30.glGenVertexArrays(1,names,0);vao=names[0];GLES30.glBindVertexArray(vao);
            GLES30.glGenBuffers(1,names,0);vbo=names[0];GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,vbo);GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER,vertices.length*4,vb,GLES30.GL_STATIC_DRAW);
            GLES30.glEnableVertexAttribArray(0);GLES30.glVertexAttribPointer(0,2,GLES30.GL_FLOAT,false,16,0);
            GLES30.glEnableVertexAttribArray(1);GLES30.glVertexAttribPointer(1,2,GLES30.GL_FLOAT,false,16,8);
            GLES30.glUseProgram(program);GLES30.glUniform1i(GLES30.glGetUniformLocation(program,"pixels"),0);
            GLES30.glClearColor(0,0,0,1);
        }catch(Exception e){failed=true;post(()->callback.error("OpenGL 初始化失败："+e.getMessage()));}
    }
    @Override public void onSurfaceChanged(GL10 unused,int w,int h){screenW=w;screenH=h;}
    private static float[] transpose(float[] m){return new float[]{m[0],m[3],m[6],m[1],m[4],m[7],m[2],m[5],m[8]};}
    @Override public void onDrawFrame(GL10 unused){
        GLES30.glViewport(0,0,screenW,screenH);GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
        State s=state;if(failed||s==null||s.frame==null||screenW<1||screenH<1)return;
        try{
            RawMath.Frame f=s.frame;GLES30.glActiveTexture(GLES30.GL_TEXTURE0);GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,texture);
            if(f!=uploaded){
                if(buffer==null||buffer.capacity()<f.rgba.length)buffer=ByteBuffer.allocateDirect(f.rgba.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
                buffer.clear();buffer.put(f.rgba);buffer.flip();
                if(uploaded==null||uploaded.width!=f.width||uploaded.height!=f.height)
                    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D,0,GLES30.GL_RGBA32F,f.width,f.height,0,GLES30.GL_RGBA,GLES30.GL_FLOAT,buffer);
                else GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D,0,0,0,f.width,f.height,GLES30.GL_RGBA,GLES30.GL_FLOAT,buffer);
                uploaded=f;
            }
            float scale=Math.min((float)screenW/f.width,(float)screenH/f.height);int w=Math.round(f.width*scale),h=Math.round(f.height*scale);
            GLES30.glViewport((screenW-w)/2,(screenH-h)/2,w,h);GLES30.glUseProgram(program);
            GLES30.glUniform3fv(locGain,1,s.gain,0);GLES30.glUniformMatrix3fv(locColor,1,false,transpose(s.matrix),0);GLES30.glUniform1i(locMode,s.mode);GLES30.glUniform1i(locMask,s.mask?1:0);
            GLES30.glBindVertexArray(vao);GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP,0,4);
            int e=GLES30.glGetError();if(e!=GLES30.GL_NO_ERROR)throw new IllegalStateException("GL error "+e);
        }catch(Exception e){failed=true;post(()->callback.error("GPU 预览失败："+e.getMessage()+"；请使用兼容版。"));}
    }
    @Override public boolean onTouchEvent(MotionEvent event){
        if(event.getActionMasked()==MotionEvent.ACTION_UP){
            State s=state;if(s==null||s.frame==null)return true;
            RawMath.Frame f=s.frame;float scale=Math.min((float)getWidth()/f.width,(float)getHeight()/f.height),w=f.width*scale,h=f.height*scale;
            float x=(event.getX()-(getWidth()-w)/2)/w,y=(event.getY()-(getHeight()-h)/2)/h;
            if(x>=0&&x<=1&&y>=0&&y<=1)callback.point(x,y);
            performClick();return true;
        }return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
}
