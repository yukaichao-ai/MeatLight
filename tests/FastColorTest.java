package com.local.meatlight;
import java.util.Arrays;
public final class FastColorTest{
    static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
    static void near(float a,float b){ok(Math.abs(a-b)<.0001f,a+" != "+b);}
    public static void main(String[] args){
        byte[] rgba=new byte[16*16*4];for(int i=0;i<rgba.length;i+=4){rgba[i]=(byte)214;rgba[i+1]=86;rgba[i+2]=(byte)204;rgba[i+3]=(byte)255;}
        float[] g=FastColor.calibration(rgba);ok(g!=null,"calibrate");float a=FastColor.linear(214/255f)*g[0];near(a,FastColor.linear(86/255f)*g[1]);near(a,FastColor.linear(204/255f)*g[2]);
        float[] saved=g.clone();Arrays.fill(rgba,(byte)255);ok(FastColor.calibration(rgba)==null,"saturated sample rejected");ok(Arrays.equals(g,saved),"locked gains unchanged");
        for(float v:FastColor.effective(g,0,0))near(v,1);
        for(float v:FastColor.effective(new float[]{1,1,1},1,1))near(v,2);
        for(int i=0;i<256;i++)near(FastColor.encode(FastColor.linear(i/255f)),i/255f);
        ok(FastColor.fpsLimit(16666667)==60&&FastColor.fpsLimit(33333333)==30&&FastColor.fpsLimit(0)==30,"fps limit");
        ok(FastColor.rank(1920,1080,60,0)>FastColor.rank(3840,2160,30,0),"balanced");
        ok(FastColor.rank(3840,2160,30,2)>FastColor.rank(1920,1080,60,2),"resolution");
        ok(FastColor.rank(1280,720,90,1)>FastColor.rank(1920,1080,60,1),"speed");
        FastColor.Geometry fill=FastColor.geometry(1080,2400,1080,1920,true);near(fill.sx,.8f);near(fill.sy,1);near(fill.point(540,1200)[0],.5f);
        FastColor.Geometry fit=FastColor.geometry(1080,2400,1080,1920,false);ok(fit.vh==1920&&fit.vy==240&&fit.point(500,100)==null,"fit rejects bars");
        float[] uv=FastColor.sourceUv(0,0,90);near(uv[0],0);near(uv[1],0);uv=FastColor.sourceUv(0,0,270);near(uv[0],1);near(uv[1],1);
        System.out.println("PASS calibration / locked gain / rejection / color transfer / FPS limits / three policies / fill-fit / rotation");
    }
}
