package com.local.meatlight;

import java.util.Arrays;

/** Pure Java helpers shared by UI, renderer and host regression tests. */
public final class FastColor {
    private FastColor(){}
    public static float clamp(float v,float a,float b){return Math.max(a,Math.min(b,v));}
    public static float linear(float v){return v<=.04045f?v/12.92f:(float)Math.pow((v+.055f)/1.055f,2.4);}
    public static float encode(float v){v=clamp(v,0,1);return v<=.0031308f?12.92f*v:1.055f*(float)Math.pow(v,1f/2.4f)-.055f;}
    // Gain is calculated from the original (not already corrected) texture.
    public static float[] calibration(byte[] rgba){
        float[][] p=new float[3][rgba.length/4];int n=0;
        for(int i=0;i+3<rgba.length;i+=4){
            int r=rgba[i]&255,g=rgba[i+1]&255,b=rgba[i+2]&255;
            if(Math.max(r,Math.max(g,b))>=250||Math.min(r,Math.min(g,b))<12)continue;
            p[0][n]=r;p[1][n]=g;p[2][n]=b;n++;
        }
        if(n<Math.max(8,rgba.length/16))return null;
        float[] ref=new float[3];for(int c=0;c<3;c++){Arrays.sort(p[c],0,n);ref[c]=linear(p[c][n/2]/255f);}
        float target=Math.max(ref[0],Math.max(ref[1],ref[2]))*.97f;
        if(target<.02f)return null;
        float[] gain=new float[3];for(int c=0;c<3;c++)gain[c]=clamp(target/Math.max(ref[c],.0001f),.2f,12f);
        return gain;
    }
    public static float[] effective(float[] gain,float strength,float ev){
        float e=(float)Math.pow(2,ev);float[] g=new float[3];
        for(int c=0;c<3;c++)g[c]=(float)Math.pow(gain[c],strength)*e;
        return g;
    }
    // A 0 min frame duration means "unknown", not unlimited FPS.
    public static int fpsLimit(long ns){return ns<=0?30:Math.max(1,(int)Math.floor(1e9/ns+.15));}
    public static int effectiveFps(int cap,int upper){return Math.min(cap,upper);}
    // Policy 0: highest resolution at >=30 fps, aiming for >=60 when practical.
    // Policy 1: max FPS first. Policy 2: maximum resolution first.
    public static long rank(int width,int height,int fps,int policy){
        long area=(long)width*height;
        if(policy==1)return fps*1000000000L+area;
        if(policy==2)return area*1000L+fps;
        int band=fps>=50?3:fps>=29?2:fps>=24?1:0;
        return band*100000000000L+area*100L+fps;
    }
    public static final class Geometry {
        public final int vx,vy,vw,vh;public final float sx,sy;
        Geometry(int x,int y,int w,int h,float a,float b){vx=x;vy=y;vw=w;vh=h;sx=a;sy=b;}
        public float[] point(float x,float y){
            // Android touch Y is top-down; viewport is centered.
            float nx=(x-vx)/vw,ny=(y-vy)/vh;
            if(nx<0||nx>1||ny<0||ny>1)return null;
            return new float[]{.5f+(nx-.5f)*sx,.5f+(ny-.5f)*sy};
        }
    }
    public static Geometry geometry(int w,int h,int sw,int sh,boolean fill){
        if(w<1||h<1||sw<1||sh<1)return new Geometry(0,0,Math.max(1,w),Math.max(1,h),1,1);
        float a=(float)w/h,b=(float)sw/sh;
        if(fill)return new Geometry(0,0,w,h,Math.min(1,a/b),Math.min(1,b/a));
        int dw=Math.max(1,Math.min(w,Math.round(h*b))),dh=Math.max(1,Math.min(h,Math.round(w/b)));
        return new Geometry((w-dw)/2,(h-dh)/2,dw,dh,1,1);
    }
    public static int normalizeRotation(int degrees){return ((degrees%360)+360)%360;}
    /** The producer transform includes the GL Y flip and usually the camera sensor rotation.
     * For rear camera buffers, undo the Y flip when reading its first basis vector.
     * Scale and crop are kept in the original matrix, not removed by this detection. */
    public static int textureRotation(float[] m){
        float x=m[0],y=-m[1];
        if(Math.abs(x)+Math.abs(y)<1e-6f)return 0;
        if(Math.abs(x)>=Math.abs(y))return x>=0?0:180;
        return y>=0?90:270;
    }
    public static final class Mapping {
        public final float[] matrix;
        public final int width,height,textureRotation,residualRotation,totalRotation;
        Mapping(float[] m,int w,int h,int t,int r,int d){matrix=m;width=w;height=h;textureRotation=t;residualRotation=r;totalRotation=d;}
        public float[] uv(float x,float y){return new float[]{matrix[0]*x+matrix[4]*y+matrix[12],matrix[1]*x+matrix[5]*y+matrix[13]};}
    }
    /**
     * Screen top-left UV -> actual external texture UV.
     * Camera transform M already contains a producer rotation; apply only the residual.
     * Derive the output dimensions from the composed pixel-space basis, including crop.
     * Every caller (preview, tap calibration and snapshot) uses the same mapping.
     */
    public static Mapping mapping(float[] m,int sw,int sh,int desired,int offset){
        int total=normalizeRotation(desired+offset),producer=textureRotation(m),residual=normalizeRotation(total-producer);
        float[] a=sourceUv(0,0,residual),b=sourceUv(1,0,residual),c=sourceUv(0,1,residual);
        float ax=b[0]-a[0],ay=b[1]-a[1],bx=c[0]-a[0],by=c[1]-a[1];
        float[] combined=new float[16];
        combined[0]=m[0]*ax+m[4]*ay;combined[1]=m[1]*ax+m[5]*ay;
        combined[4]=m[0]*bx+m[4]*by;combined[5]=m[1]*bx+m[5]*by;
        combined[12]=m[0]*a[0]+m[4]*a[1]+m[12];combined[13]=m[1]*a[0]+m[5]*a[1]+m[13];
        combined[10]=1;combined[15]=1;
        int w=Math.max(1,(int)Math.round(Math.hypot(combined[0]*sw,combined[1]*sh)));
        int h=Math.max(1,(int)Math.round(Math.hypot(combined[4]*sw,combined[5]*sh)));
        return new Mapping(combined,w,h,producer,residual,total);
    }
    public static float[] sourceUv(float x,float y,int rotation){
        switch(normalizeRotation(rotation)){case 90:return new float[]{y,x};case 180:return new float[]{1-x,y};case 270:return new float[]{1-y,1-x};default:return new float[]{x,1-y};}
    }
}
