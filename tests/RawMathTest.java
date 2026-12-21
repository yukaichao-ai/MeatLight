package com.local.meatlight;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

public final class RawMathTest {
    private static int count;
    private static void eq(float a,float b,float tol){if(Math.abs(a-b)>tol||Float.isNaN(a))throw new AssertionError(a+" != "+b);}
    private static void ok(boolean a,String message){if(!a)throw new AssertionError(message);}
    private static void pass(String s){count++;System.out.println("PASS "+s);}
    public static void main(String[] args){
        int[][] cfa={{0,1,1,2},{1,0,2,1},{1,2,0,1},{2,1,1,0}};
        float[] black={64,72,80,88};float white=4095;float[] signal={.4f,.2f,.1f};
        for(int pattern=0;pattern<4;pattern++){
            ByteBuffer b=ByteBuffer.allocate(5*14).order(ByteOrder.LITTLE_ENDIAN);
            for(int y=0;y<5;y++)for(int x=0;x<5;x++){int idx=(y%2)*2+x%2;int value=Math.round(black[idx]+signal[cfa[pattern][idx]]*(white-black[idx]));b.putShort(y*14+x*2,(short)value);}
            RawMath.Frame f=RawMath.decodeRaw(b,14,2,1,1,5,5,0,0,pattern,black,white,100);
            ok(f.width==2&&f.height==2,"crop dimensions");for(int k=0;k<f.rgba.length;k+=4){for(int c=0;c<3;c++)eq(f.rgba[k+c],signal[c],.0004f);eq(f.rgba[k+3],1,0);}
        }pass("four Bayer layouts / row padding / odd crop / per-CFA black");
        ByteBuffer b=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);b.putShort(0,(short)4095);
        RawMath.Frame clip=RawMath.decodeRaw(b,4,2,0,0,2,2,0,0,0,new float[4],4095,4);
        eq(clip.rgba[3],0,0);eq(RawMath.stats(clip).invalidFraction(),1,0);pass("RAW saturation mask");
        ByteBuffer y=ByteBuffer.allocate(12),u=ByteBuffer.allocate(8),v=ByteBuffer.allocate(8);
        for(int i=0;i<y.capacity();i++)y.put(i,(byte)126);for(int i=0;i<8;i++){u.put(i,(byte)128);v.put(i,(byte)128);}
        RawMath.Frame yf=RawMath.decodeYuv(y,u,v,6,1,4,2,4,2,0,0,4,2,100);
        eq(yf.rgba[0],RawMath.linear(110f/219),.0001f);eq(yf.rgba[0],yf.rgba[1],.0001f);eq(yf.rgba[0],yf.rgba[2],.0001f);pass("YUV row and pixel strides");
        for(int i=0;i<=255;i++)eq(RawMath.srgb(RawMath.linear(i/255f)),i/255f,.00001f);pass("linear/sRGB round trip");
        float[] g=RawMath.gains(new float[]{.4f,.06f,.3f});eq(.4f*g[0],.06f*g[1],.0001f);eq(.4f*g[0],.3f*g[2],.0001f);
        ok(RawMath.gains(new float[]{.4f,0,.2f})==null,"missing green channel");
        eq(RawMath.gains(new float[]{.5f,.001f,.4f})[1],12,0);pass("neutral WB / missing channel / gain clamp");
        float[] m=RawMath.normalizeMatrix(new float[]{2,-.1f,.1f,0,.5f,.5f,-.1f,0,1.3f});for(int r=0;r<3;r++)eq(m[r*3]+m[r*3+1]+m[r*3+2],1,.00001f);
        int color=RawMath.argb(new RawMath.Frame(1,1,new float[]{.4f,.4f,.4f,1}),new float[]{1,1,1},m,true)[0];
        ok(Math.abs(((color>>16)&255)-((color>>8)&255))<=1&&Math.abs(((color>>8)&255)-(color&255))<=1,"neutral matrix");
        ok(RawMath.argb(clip,new float[]{1,1,1},RawMath.IDENTITY,true)[0]==0xffff00ff,"invalid mask");pass("matrix neutral / export mask");
        RawMath.Frame f=new RawMath.Frame(2,1,new float[]{.1f,.2f,.3f,1,.4f,.5f,.6f,1});RawMath.Frame rot=RawMath.rotate(f,90);ok(rot.width==1&&rot.height==2,"rotation dimensions");eq(rot.rgba[4],.4f,0);pass("portrait rotation");
        int w=96,h=80,dx=2,dy=-1;float[] a=new float[w*h*4],z=new float[a.length];Random rng=new Random(20261221);
        for(int yy=0;yy<h;yy++)for(int xx=0;xx<w;xx++){int k=4*(yy*w+xx);float t=.09f+rng.nextFloat()*.22f;for(int c=0;c<3;c++)a[k+c]=t*(1-c*.1f);a[k+3]=1;
            int bx=xx+dx,by=yy+dy;if(bx>=0&&bx<w&&by>=0&&by<h){int q=4*(by*w+bx);for(int c=0;c<3;c++)z[q+c]=a[k+c]*1.4f;z[q+3]=1;}}
        RawMath.Frame aa=new RawMath.Frame(w,h,a),zz=new RawMath.Frame(w,h,z);
        RawMath.Difference d=RawMath.difference(aa,zz);ok(d.dx==dx&&d.dy==dy,"registration shift "+d.dx+","+d.dy);
        int k=4*(30*w+30);for(int c=0;c<3;c++)eq(d.frame.rgba[k+c],a[k+c]*.4f,.0001f);ok(d.invalid<.1f,"valid difference");pass("translation alignment and linear flash subtraction");
        boolean reject=false;try{RawMath.difference(aa,aa);}catch(IllegalArgumentException e){reject=true;}ok(reject,"reject no flash");
        float[] flat=new float[a.length];for(int i=0;i<flat.length;i+=4){flat[i]=.2f;flat[i+1]=.2f;flat[i+2]=.2f;flat[i+3]=1;}
        reject=false;try{RawMath.difference(new RawMath.Frame(w,h,flat),new RawMath.Frame(w,h,flat));}catch(IllegalArgumentException e){reject=true;}ok(reject,"reject textureless");
        pass("reject weak flash and textureless scene");
        System.out.println("RAW regression: "+count+" passed");
    }
}
