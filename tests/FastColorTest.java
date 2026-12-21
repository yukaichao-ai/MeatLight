package com.local.meatlight;
import java.util.Arrays;
public final class FastColorTest{
    static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
    static void near(float a,float b){ok(Math.abs(a-b)<.0001f,a+" != "+b);}
    static float[] producerMatrix(int angle,float sx,float sy,float tx,float ty){
        // AOSP convention: vertical flip * crop * rotation.
        float[] m=new float[16];m[10]=1;m[15]=1;
        int c=angle==0?1:angle==180?-1:0,s=angle==90?1:angle==270?-1:0;
        float rx=(1-c+s)/2f,ry=(1-s-c)/2f;
        m[0]=sx*c;m[1]=-sy*s;m[4]=-sx*s;m[5]=-sy*c;m[12]=tx+sx*rx;m[13]=1-ty-sy*ry;
        return m;
    }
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
        // Simulate real SurfaceTexture matrices: F * R (GL Y-flip + producer rotation).
        // Test all sensor/display combinations with and without an already rotated producer,
        // plus non-square buffers and producer crop. Shader consumes the exact tested mapping.
        for(int producer:new int[]{0,90,180,270})for(int desired:new int[]{0,90,180,270})for(int offset:new int[]{0,90,180,270}){
            float[] m=producerMatrix(producer,.9f,.8f,.04f,.07f);
            FastColor.Mapping map=FastColor.mapping(m,1920,1080,desired,offset);
            int total=FastColor.normalizeRotation(desired+offset);
            ok(map.textureRotation==producer,"producer rotation "+producer);
            ok(map.residualRotation==FastColor.normalizeRotation(total-producer),"residual rotation");
            ok(map.totalRotation==total,"total rotation");
            boolean swap=total==90||total==270;
            ok(map.width==(swap?864:1728)&&map.height==(swap?1728:864),"orientation and crop dimensions "+map.width+"x"+map.height);
            for(float x:new float[]{0,.13f,.5f,1})for(float y:new float[]{0,.29f,.5f,1}){
                float[] q=FastColor.sourceUv(x,y,total),actual=map.uv(x,y);
                near(actual[0],.04f+.9f*q[0]);near(actual[1],1-.07f-.8f*q[1]);
            }
            FastColor.Geometry geom=FastColor.geometry(1080,2400,map.width,map.height,true);
            near((map.width*geom.sx)/(map.height*geom.sy),1080f/2400);
            float[] tap=geom.point(540,1200),mid=map.uv(tap[0],tap[1]),center=map.uv(.5f,.5f);
            near(mid[0],center[0]);near(mid[1],center[1]);
        }
        FastColor.Mapping upright=FastColor.mapping(producerMatrix(90,1,1,0,0),1920,1080,90,0);
        ok(upright.width==1080&&upright.height==1920&&upright.residualRotation==0,"portrait with camera rotation already in texture");
        float[] corner=upright.uv(0,0);near(corner[0],0);near(corner[1],1);
        System.out.println("PASS calibration / locked gain / rejection / color transfer / FPS limits / three policies / fill-fit / rotation");
        System.out.println("PASS 64 producer/sensor/manual rotation combinations; 1024 UV samples; crop, dimensions, and touch alignment");
    }
}
