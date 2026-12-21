package com.local.meatlight;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Android-free linear color core. Alpha=0 marks clipped or unusable samples. */
public final class RawMath {
    public static final int RGGB=0, GRBG=1, GBRG=2, BGGR=3;
    private static final int[][] CFA={{0,1,1,2},{1,0,2,1},{1,2,0,1},{2,1,1,0}};
    public static final float[] IDENTITY={1,0,0,0,1,0,0,0,1};
    public static final class Frame {
        public final int width,height;
        public final float[] rgba;
        public Frame(int w,int h,float[] p) {
            if(w<1||h<1||p.length!=w*h*4) throw new IllegalArgumentException("frame");
            width=w;height=h;rgba=p;
        }
    }
    public static float clamp(float x,float lo,float hi){return Math.max(lo,Math.min(hi,x));}
    public static float linear(float x){x=clamp(x,0,1);return x<=.04045f?x/12.92f:(float)Math.pow((x+.055f)/1.055f,2.4);}
    public static float srgb(float x){x=clamp(x,0,1);return x<=.0031308f?12.92f*x:1.055f*(float)Math.pow(x,1.0/2.4)-.055f;}
    private static int sample(ByteBuffer b,int row,int stride,int x,int y){
        return b.getShort(b.position()+y*row+x*stride)&0xffff;
    }
    /** raw16 contains 16-bit little-endian samples, not packed RAW10. Rect must be in buffer coordinates.
     * phaseX/Y specify sensor CFA parity at the buffer's top left. */
    public static Frame decodeRaw(ByteBuffer raw,int row,int pixel,int left,int top,int right,int bottom,
                                  int phaseX,int phaseY,int cfa,float[] black,float white,int maxSide){
        if(cfa<0||cfa>3||pixel<2||black.length!=4||white<=0||maxSide<1||left<0||top<0)throw new IllegalArgumentException("RAW metadata");
        ByteBuffer b=raw.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int bw=(right-left)/2,bh=(bottom-top)/2;
        if(bw<1||bh<1)throw new IllegalArgumentException("RAW crop");
        int step=Math.max(1,(Math.max(bw,bh)+maxSide-1)/maxSide), w=bw/step,h=bh/step;
        if(w<1||h<1)throw new IllegalArgumentException("RAW size");
        float[] out=new float[w*h*4];
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int ox=left+2*(x*step+step/2),oy=top+2*(y*step+step/2),i=4*(y*w+x);
            boolean valid=true;
            for(int dy=0;dy<2;dy++)for(int dx=0;dx<2;dx++){
                int xx=ox+dx,yy=oy+dy,idx=(((yy+phaseY)&1)<<1)|((xx+phaseX)&1);
                int ch=CFA[cfa][idx],v=sample(b,row,pixel,xx,yy);
                float range=white-black[idx];
                if(range<=0)throw new IllegalArgumentException("white <= black");
                float n=clamp((v-black[idx])/range,0,1);
                if(n>=.985f)valid=false;
                out[i+ch]+=ch==1?n*.5f:n;
            }
            out[i+3]=valid?1:0;
        }
        return new Frame(w,h,out);
    }
    private static int u8(ByteBuffer b,int row,int pix,int x,int y){return b.get(b.position()+row*y+pix*x)&255;}
    /** YUV fallback only: limited-range BT.601 approximation, ISP output is not sensor-linear. */
    public static Frame decodeYuv(ByteBuffer y,ByteBuffer u,ByteBuffer v,int yr,int yp,int ur,int up,int vr,int vp,
                                  int l,int t,int r,int b,int maxSide){
        int sw=r-l,sh=b-t,step=Math.max(1,(Math.max(sw,sh)+maxSide-1)/maxSide),w=sw/step,h=sh/step;
        float[] o=new float[w*h*4];
        for(int j=0;j<h;j++)for(int i=0;i<w;i++){
            int x=l+i*step,y0=t+j*step,k=4*(j*w+i);
            float yy=(u8(y,yr,yp,x,y0)-16)/219f,cb=(u8(u,ur,up,x/2,y0/2)-128)/224f,cr=(u8(v,vr,vp,x/2,y0/2)-128)/224f;
            o[k]=linear(yy+1.402f*cr);o[k+1]=linear(yy-.344136f*cb-.714136f*cr);o[k+2]=linear(yy+1.772f*cb);o[k+3]=1;
        }
        return new Frame(w,h,o);
    }
    public static Frame rotate(Frame f,int degrees){
        int q=((degrees%360+360)%360)/90;
        if(q==0)return f;
        int w=(q%2==0)?f.width:f.height,h=(q%2==0)?f.height:f.width;
        float[] o=new float[w*h*4];
        for(int y=0;y<f.height;y++)for(int x=0;x<f.width;x++){
            int xx=q==1?f.height-1-y:q==2?f.width-1-x:y;
            int yy=q==1?x:q==2?f.height-1-y:f.width-1-x;
            System.arraycopy(f.rgba,4*(y*f.width+x),o,4*(yy*w+xx),4);
        }
        return new Frame(w,h,o);
    }
    public static float[] sampleReference(Frame f,float nx,float ny){
        int x=Math.round(clamp(nx,0,1)*(f.width-1)),y=Math.round(clamp(ny,0,1)*(f.height-1)),r=Math.max(3,Math.min(f.width,f.height)/50);
        float[][] a=new float[3][(2*r+1)*(2*r+1)];int n=0;
        for(int j=Math.max(0,y-r);j<=Math.min(f.height-1,y+r);j++)for(int i=Math.max(0,x-r);i<=Math.min(f.width-1,x+r);i++){
            int k=4*(j*f.width+i);if(f.rgba[k+3]<.5f)continue;
            for(int c=0;c<3;c++)a[c][n]=f.rgba[k+c];n++;
        }
        if(n<8)return null;
        float[] ref=new float[3];for(int c=0;c<3;c++){Arrays.sort(a[c],0,n);ref[c]=a[c][n/2];}
        return ref;
    }
    /** Heuristic only; favors large bright low-texture regions, not proof of neutrality. */
    public static float[] autoReference(Frame f){
        final int bins=24,sz=bins*bins;float[][] sums=new float[sz][3];int[] count=new int[sz];
        float[] p=f.rgba;
        int step=Math.max(2,Math.min(f.width,f.height)/65);
        for(int y=step;y<f.height-step;y+=step)for(int x=step;x<f.width-step;x+=step){
            int k=4*(y*f.width+x);float r=p[k],g=p[k+1],b=p[k+2],mx=Math.max(r,Math.max(g,b)),mn=Math.min(r,Math.min(g,b));
            if(p[k+3]<.5f||mx<.035f||mx>.96f||mn<.001f)continue;
            float delta=0;for(int off:new int[]{-4*step,4*step,-4*f.width*step,4*f.width*step})
                for(int c=0;c<3;c++)delta=Math.max(delta,Math.abs(p[k+c]-p[k+off+c]));
            if(delta>Math.max(.012f,mx*.15f))continue;
            float total=r+g+b;int ix=Math.min(bins-1,(int)(r/total*bins)),iy=Math.min(bins-1,(int)(b/total*bins)),z=ix*bins+iy;
            count[z]++;sums[z][0]+=r;sums[z][1]+=g;sums[z][2]+=b;
        }
        int best=0;for(int i=1;i<sz;i++)if(count[i]>count[best])best=i;
        if(count[best]<12)return null;
        for(int i=0;i<3;i++)sums[best][i]/=count[best];return sums[best];
    }
    public static float[] gains(float[] ref){
        if(ref==null||ref.length!=3)return null;
        float mx=Math.max(ref[0],Math.max(ref[1],ref[2])),mn=Math.min(ref[0],Math.min(ref[1],ref[2]));
        if(mx<.005f||mn<.0005f||mx>=.985f)return null;
        float[] g=new float[3];for(int c=0;c<3;c++)g[c]=clamp(mx/ref[c],.2f,12);
        return g;
    }
    /** Match sensor-linear RGB after an approximate camera transform; row normalization keeps neutral neutral. */
    public static float[] normalizeMatrix(float[] a){
        if(a==null||a.length!=9)return IDENTITY.clone();float[] m=a.clone();
        for(int r=0;r<3;r++){float s=m[3*r]+m[3*r+1]+m[3*r+2];if((Float.isNaN(s)||Float.isInfinite(s))||s<.1f)return IDENTITY.clone();
            for(int c=0;c<3;c++){m[3*r+c]/=s;if((Float.isNaN(m[3*r+c])||Float.isInfinite(m[3*r+c]))||Math.abs(m[3*r+c])>8)return IDENTITY.clone();}}
        return m;
    }
    public static float[] effectiveGains(float[] g,float strength,float ev){
        float e=(float)Math.pow(2,ev);return new float[]{e*(float)Math.pow(g[0],strength),e*(float)Math.pow(g[1],strength),e*(float)Math.pow(g[2],strength)};
    }
    private static int byteValue(float v){return Math.round(srgb(v)*255);}
    public static int[] argb(Frame f,float[] gain,float[] matrix,boolean mask){
        int[] pixels=new int[f.width*f.height];float[] p=f.rgba;
        for(int i=0;i<pixels.length;i++){int k=4*i;if(mask&&p[k+3]<.5f){pixels[i]=0xffff00ff;continue;}
            float r=p[k]*gain[0],g=p[k+1]*gain[1],b=p[k+2]*gain[2];
            int rr=byteValue(matrix[0]*r+matrix[1]*g+matrix[2]*b),gg=byteValue(matrix[3]*r+matrix[4]*g+matrix[5]*b),bb=byteValue(matrix[6]*r+matrix[7]*g+matrix[8]*b);
            pixels[i]=0xff000000|(rr<<16)|(gg<<8)|bb;
        }return pixels;
    }
    public static final class Stats{
        public final int[][] hist=new int[3][16];public int invalid,total;
        public float invalidFraction(){return total==0?1f:(float)invalid/total;}
    }
    public static Stats stats(Frame f){
        Stats s=new Stats();for(int k=0;k<f.rgba.length;k+=4){s.total++;if(f.rgba[k+3]<.5f){s.invalid++;continue;}
            for(int c=0;c<3;c++)s.hist[c][Math.min(15,(int)(clamp(f.rgba[k+c],0,1)*16))]++;}
        return s;
    }
    private static float luma(Frame f,int x,int y){int k=4*(y*f.width+x);return (float)Math.log(.002+f.rgba[k]+2*f.rgba[k+1]+f.rgba[k+2]);}
    private static float edge(Frame f,int x,int y){return Math.abs(luma(f,x+1,y)-luma(f,x-1,y))+Math.abs(luma(f,x,y+1)-luma(f,x,y-1));}
    public static final class Difference{
        public final Frame frame;public final float correlation,invalid,signal;public final int dx,dy;
        Difference(Frame f,float c,float i,float s,int x,int y){frame=f;correlation=c;invalid=i;signal=s;dx=x;dy=y;}
    }
    /** Coarse translational registration only; rejects low texture, large motion, weak flash and clipping.
     * Alignment and subtraction are performed on reduced linear RGB Bayer cells, not on full-resolution RAW. */
    public static Difference difference(Frame a,Frame b){
        if(a.width!=b.width||a.height!=b.height||a.width<32||a.height<32)throw new IllegalArgumentException("双帧尺寸不一致");
        int w=a.width,h=a.height,step=Math.max(3,Math.max(w,h)/110),margin=10;
        float best=-2,second=-2;int bx=0,by=0;
        // Cache edge maps at every tested pixel to avoid repeated logarithms.
        float[] ea=new float[w*h],eb=new float[w*h];
        for(int y=1;y<h-1;y++)for(int x=1;x<w-1;x++){ea[y*w+x]=edge(a,x,y);eb[y*w+x]=edge(b,x,y);}
        for(int dy=-6;dy<=6;dy++)for(int dx=-6;dx<=6;dx++){
            double sa=0,sb=0,saa=0,sbb=0,sab=0;int n=0;
            for(int y=margin;y<h-margin;y+=step)for(int x=margin;x<w-margin;x+=step){
                int ia=y*w+x,ib=(y+dy)*w+x+dx;
                if(a.rgba[4*ia+3]<.5f||b.rgba[4*ib+3]<.5f)continue;
                float x1=ea[ia],x2=eb[ib];sa+=x1;sb+=x2;saa+=x1*x1;sbb+=x2*x2;sab+=x1*x2;n++;
            }
            double va=saa-sa*sa/Math.max(1,n),vb=sbb-sb*sb/Math.max(1,n);
            float corr=n<60||va/n<.0003||vb/n<.0003?-2:(float)((sab-sa*sb/n)/Math.sqrt(va*vb));
            if(corr>best){second=best;best=corr;bx=dx;by=dy;}else if(corr>second)second=corr;
        }
        if(best<.60f||Math.abs(bx)>=6||Math.abs(by)>=6||best-second<.012f)
            throw new IllegalArgumentException("双帧配准不可靠：请保持手机静止并包含清晰纹理");
        float[] p=new float[w*h*4];int invalid=0,valid=0;double signal=0;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int k=4*(y*w+x),xx=x+bx,yy=y+by;
            if(xx<0||xx>=w||yy<0||yy>=h){invalid++;continue;}int q=4*(yy*w+xx);
            boolean ok=a.rgba[k+3]>=.5f&&b.rgba[q+3]>=.5f;
            for(int c=0;c<3;c++){float d=b.rgba[q+c]-a.rgba[k+c];if(d<-.012f)ok=false;p[k+c]=Math.max(0,d);}
            if(ok){p[k+3]=1;signal+=(p[k]+p[k+1]+p[k+2])/3;valid++;}else{invalid++;p[k]=p[k+1]=p[k+2]=0;}
        }
        float bad=(float)invalid/(w*h),sig=valid==0?0:(float)(signal/valid);
        if(bad>.25f||sig<.003f)throw new IllegalArgumentException("差分信号不足或过曝/运动区域过多");
        return new Difference(new Frame(w,h,p),best,bad,sig,bx,by);
    }
}
