package com.local.meatlight;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.*;
import android.hardware.camera2.params.BlackLevelPattern;
import android.hardware.camera2.params.ColorSpaceTransform;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import java.io.File;
import java.io.FileOutputStream;
import java.util.*;

/** All camera objects and image/result matching live on one worker thread. */
public final class CameraEngine {
    public interface Listener {
        void status(String text);
        void frame(RawMath.Frame frame, float[] matrix, String diagnostics, boolean raw);
        void difference(RawMath.Difference difference,float[] matrix);
        void dng(File file);
        void capabilities(boolean raw,boolean manual,boolean flash);
    }
    private final Context context;
    private final Listener listener;
    private final int displayDegrees;
    private final HandlerThread thread=new HandlerThread("MeatLight-Camera2");
    private final Handler h;
    private final CameraManager manager;
    private CameraCharacteristics chars;
    private String id;
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private boolean raw,manual,flash,awbLock,forcedYuv,torch,locked,dngPending;
    private volatile boolean closing;
    private final LinkedHashMap<Long,Image> images=new LinkedHashMap<>();
    private final LinkedHashMap<Long,TotalCaptureResult> results=new LinkedHashMap<>();
    private TotalCaptureResult latest;
    private long exposure,duration,sequence,lastFrameMs,lastFrameTime,phaseStarted,phaseToken;
    private int iso,orientation,phase,settle;
    private Float focus;
    private boolean oldLocked,oldTorch;
    private long oldExposure,oldDuration;
    private int oldIso;
    private Float oldFocus;
    private RawMath.Frame ambient;
    private Long ambientExposure;
    private Integer ambientIso;
    private Float ambientFocus;
    private float fps=0;
    private static final int MAX_SIDE=768;
    public CameraEngine(Context context,int displayDegrees,Listener listener){
        this.context=context.getApplicationContext();this.listener=listener;this.displayDegrees=displayDegrees;
        manager=(CameraManager)this.context.getSystemService(Context.CAMERA_SERVICE);
        thread.start();h=new Handler(thread.getLooper());
    }
    public void start(boolean yuv){h.post(()->open(yuv));}
    public void close(){closing=true;h.post(()->{dispose();thread.quitSafely();});}
    private void say(String s){if(!closing)listener.status(s);}
    private boolean has(CameraCharacteristics c,int cap){int[] a=c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);if(a!=null)for(int x:a)if(x==cap)return true;return false;}
    private boolean supportsRaw(CameraCharacteristics c){
        Integer cfa=c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
        StreamConfigurationMap m=c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if(!has(c,CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)||cfa==null||cfa<0||cfa>3||m==null)return false;
        Size[] a=m.getOutputSizes(ImageFormat.RAW_SENSOR);if(a==null)return false;
        for(Size s:a)if(validRawSize(c,s))return true;return false;
    }
    private static boolean validRawSize(CameraCharacteristics c,Size s){
        Size full=c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);Rect act=c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE);
        return s.equals(full)||(act!=null&&s.getWidth()==act.width()&&s.getHeight()==act.height());
    }
    @SuppressLint("MissingPermission")
    private void open(boolean yuv){
        if(closing)return;
        try{
            forcedYuv=yuv;id=null;chars=null;latest=null;
            for(String x:manager.getCameraIdList()){
                CameraCharacteristics c=manager.getCameraCharacteristics(x);
                if(!Objects.equals(c.get(CameraCharacteristics.LENS_FACING),CameraCharacteristics.LENS_FACING_BACK))continue;
                if(id==null){id=x;chars=c;}
                if(!yuv&&supportsRaw(c)){id=x;chars=c;break;}
            }
            if(id==null){say("未发现后置摄像头；可使用兼容版导入照片。");return;}
            raw=!yuv&&supportsRaw(chars);manual=has(chars,CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR);
            flash=Boolean.TRUE.equals(chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
            awbLock=Boolean.TRUE.equals(chars.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE));
            Integer rotation=chars.get(CameraCharacteristics.SENSOR_ORIENTATION);orientation=((rotation==null?90:rotation)-displayDegrees+360)%360;
            listener.capabilities(raw,manual,flash);
            say("正在开启 Camera2："+id+" / "+(raw?"RAW_SENSOR":"YUV 降级"));
            final long token=++sequence;
            manager.openCamera(id,new CameraDevice.StateCallback(){
                @Override public void onOpened(CameraDevice d){if(closing||token!=sequence){d.close();return;}device=d;configure(token);}
                @Override public void onDisconnected(CameraDevice d){d.close();if(token==sequence&&!closing){dispose();say("相机已断开，请重新打开。");}}
                @Override public void onError(CameraDevice d,int e){d.close();if(token==sequence&&!closing)fail("Camera2 错误 "+e);}
            },h);
            h.postDelayed(()->{if(!closing&&token==sequence&&latest==null)fail("相机启动超时");},10000);
        }catch(Exception e){fail("相机开启失败："+e.getMessage());}
    }
    private Size selectSize(){
        StreamConfigurationMap m=chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes=m.getOutputSizes(raw?ImageFormat.RAW_SENSOR:ImageFormat.YUV_420_888);
        if(sizes==null||sizes.length==0)throw new IllegalStateException("无可用输出");
        Size best=null;long score=Long.MAX_VALUE;
        for(Size s:sizes){long area=(long)s.getWidth()*s.getHeight();
            if(raw){if(!validRawSize(chars,s))continue;if(area<score){score=area;best=s;}}
            else{long diff=Math.abs(area-1280L*720)+(Math.max(s.getWidth(),s.getHeight())>1920?10000000:0);
                if(diff<score){score=diff;best=s;}}
        }
        if(best==null)throw new IllegalStateException("RAW 尺寸与传感器元数据不匹配");
        return best;
    }
    private void configure(long token){
        try{
            Size sz=selectSize();reader=ImageReader.newInstance(sz.getWidth(),sz.getHeight(),raw?ImageFormat.RAW_SENSOR:ImageFormat.YUV_420_888,4);
            reader.setOnImageAvailableListener(r->onImage(r,token),h);
            device.createCaptureSession(Collections.singletonList(reader.getSurface()),new CameraCaptureSession.StateCallback(){
                @Override public void onConfigured(CameraCaptureSession s){
                    if(closing||token!=sequence){s.close();return;}session=s;
                    try{repeat();}catch(Exception e){fail("采集启动失败："+e.getMessage());}
                }
                @Override public void onConfigureFailed(CameraCaptureSession s){s.close();if(!closing&&token==sequence)fail("设备拒绝输出组合");}
            },h);
        }catch(Exception e){fail("配置输出失败："+e.getMessage());}
    }
    private void fail(String message){
        if(closing)return;boolean fallback=raw&&!forcedYuv;dispose();
        if(fallback){say(message+"；自动切换 YUV。");open(true);}else say(message+"；可返回兼容版。");
    }
    private void dispose(){
        sequence++;phaseToken++;phase=0;ambient=null;locked=false;torch=false;latest=null;dngPending=false;lastFrameTime=0;fps=0;
        if(session!=null){session.close();session=null;}if(device!=null){device.close();device=null;}
        for(Image i:images.values())i.close();images.clear();results.clear();
        if(reader!=null){reader.close();reader=null;}
    }
    private void repeat() throws CameraAccessException {
        if(session==null||device==null)return;
        CaptureRequest.Builder b=device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
        b.addTarget(reader.getSurface());b.setTag(phase);
        b.set(CaptureRequest.CONTROL_MODE,CaptureRequest.CONTROL_MODE_AUTO);
        b.set(CaptureRequest.CONTROL_AE_MODE,locked?CaptureRequest.CONTROL_AE_MODE_OFF:CaptureRequest.CONTROL_AE_MODE_ON);
        b.set(CaptureRequest.FLASH_MODE,torch?CaptureRequest.FLASH_MODE_TORCH:CaptureRequest.FLASH_MODE_OFF);
        if(locked){
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME,exposure);
            b.set(CaptureRequest.SENSOR_SENSITIVITY,iso);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION,duration);
            if(focus!=null){b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_OFF);b.set(CaptureRequest.LENS_FOCUS_DISTANCE,focus);}
            if(awbLock)b.set(CaptureRequest.CONTROL_AWB_LOCK,true);
        }else{
            int[] modes=chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            if(modes!=null)for(int v:modes)if(v==CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE){b.set(CaptureRequest.CONTROL_AF_MODE,v);break;}
            if(awbLock)b.set(CaptureRequest.CONTROL_AWB_LOCK,false);
        }
        final long token=sequence;
        session.setRepeatingRequest(b.build(),new CameraCaptureSession.CaptureCallback(){
            @Override public void onCaptureCompleted(CameraCaptureSession s,CaptureRequest req,TotalCaptureResult result){
                if(closing||token!=sequence)return;
                latest=result;
                Long ts=result.get(CaptureResult.SENSOR_TIMESTAMP);
                if(ts!=null){results.put(ts,result);match(ts);while(results.size()>12)results.remove(results.keySet().iterator().next());}
            }
            @Override public void onCaptureFailed(CameraCaptureSession s,CaptureRequest req,CaptureFailure failure){
                if(!closing&&token==sequence&&phase!=0)abortPair("补光采集失败");
            }
        },h);
    }
    private void onImage(ImageReader r,long token){
        try{
            Image i=r.acquireNextImage();if(i==null)return;
            if(closing||token!=sequence||r!=reader){i.close();return;}
            Long ts=i.getTimestamp();Image old=images.put(ts,i);if(old!=null)old.close();
            match(ts);
            while(images.size()>2){Long k=images.keySet().iterator().next();images.remove(k).close();}
        }catch(Exception e){if(!closing&&token==sequence)say("读取图像失败："+e.getMessage());}
    }
    private void match(long ts){
        Image im=images.get(ts);TotalCaptureResult res=results.get(ts);if(im==null||res==null)return;
        images.remove(ts);results.remove(ts);
        try{
            long now=SystemClock.elapsedRealtime();
            if(phase==0&&!dngPending&&now-lastFrameMs<66)return;
            if(raw&&dngPending){dngPending=false;exportDng(im,res);}
            RawMath.Frame f=decode(im,res);f=RawMath.rotate(f,orientation);
            if(lastFrameTime!=0){float inst=1000f/Math.max(1,now-lastFrameTime);fps=fps==0?inst:.85f*fps+.15f*inst;}lastFrameTime=now;lastFrameMs=now;
            float[] matrix=raw?colorMatrix(res):RawMath.IDENTITY.clone();
            if(phase!=0){handlePair(f,matrix,res,now);return;}
            String desc=String.format(Locale.US,"%s | 传感器 %d×%d → %d×%d | %.1f fps\n曝光 %.2f ms · ISO %s · %s · 补光 %s",
                raw?"RAW_SENSOR":"YUV / ISP",im.getWidth(),im.getHeight(),f.width,f.height,fps,
                value(res.get(CaptureResult.SENSOR_EXPOSURE_TIME))/1e6,String.valueOf(res.get(CaptureResult.SENSOR_SENSITIVITY)),locked?"手动曝光":"自动曝光",torch?"开":"关");
            listener.frame(f,matrix,desc,raw);
        }catch(Exception e){if(phase!=0)abortPair("差分失败："+e.getMessage());else if(raw)fail("RAW 处理失败："+e.getMessage());else say("图像处理失败："+e.getMessage());}
        finally{im.close();}
    }
    private static long value(Long x){return x==null?0:x;}
    private RawMath.Frame decode(Image im,TotalCaptureResult res){
        Image.Plane[] p=im.getPlanes();Rect crop=im.getCropRect();
        if(!raw)return RawMath.decodeYuv(p[0].getBuffer(),p[1].getBuffer(),p[2].getBuffer(),
            p[0].getRowStride(),p[0].getPixelStride(),p[1].getRowStride(),p[1].getPixelStride(),p[2].getRowStride(),p[2].getPixelStride(),
            crop.left,crop.top,crop.right,crop.bottom,MAX_SIDE);
        Rect act=chars.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE);
        Size full=chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        int phaseX=0,phaseY=0;
        if(full!=null&&full.getWidth()==im.getWidth()&&full.getHeight()==im.getHeight()){
            if(act!=null&&!crop.intersect(act))throw new IllegalArgumentException("有效 RAW 区域为空");
        }else if(act!=null&&act.width()==im.getWidth()&&act.height()==im.getHeight()){
            phaseX=act.left&1;phaseY=act.top&1;
        }else throw new IllegalArgumentException("RAW 几何不匹配");
        Integer cfa=chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
        Integer w=chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL);
        if(cfa==null||w==null)throw new IllegalArgumentException("缺少 CFA/白电平");
        float[] black=null;Integer dynWhite=null;
        if(Build.VERSION.SDK_INT>=24){black=res.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL);dynWhite=res.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL);}
        if(black==null||black.length!=4){
            BlackLevelPattern pattern=chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN);
            if(pattern==null)throw new IllegalArgumentException("缺少黑电平");black=new float[4];
            for(int y=0;y<2;y++)for(int x=0;x<2;x++)black[y*2+x]=pattern.getOffsetForIndex(x,y);
        }
        return RawMath.decodeRaw(p[0].getBuffer(),p[0].getRowStride(),p[0].getPixelStride(),
            crop.left,crop.top,crop.right,crop.bottom,phaseX,phaseY,cfa,black,dynWhite==null?w:dynWhite,MAX_SIDE);
    }
    private static float[] colorMatrix(TotalCaptureResult result){
        ColorSpaceTransform t=result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM);
        if(t==null)return RawMath.IDENTITY.clone();float[] m=new float[9];
        for(int row=0;row<3;row++)for(int col=0;col<3;col++)m[row*3+col]=t.getElement(col,row).floatValue();
        return RawMath.normalizeMatrix(m);
    }
    private boolean lockLatest(){
        if(!manual||latest==null)return false;
        Long e=latest.get(CaptureResult.SENSOR_EXPOSURE_TIME),d=latest.get(CaptureResult.SENSOR_FRAME_DURATION);
        Integer i=latest.get(CaptureResult.SENSOR_SENSITIVITY);if(e==null||d==null||i==null||e<=0||i<=0)return false;
        exposure=e;duration=Math.max(d,e);iso=i;focus=latest.get(CaptureResult.LENS_FOCUS_DISTANCE);locked=true;return true;
    }
    public void toggleLock(){h.post(()->{
        if(session==null||phase!=0)return;
        try{if(locked){locked=false;say("已恢复自动曝光");}else if(lockLatest())say("已锁定曝光、ISO 和可用焦距");else{say("设备不支持手动传感器控制，或尚未取得曝光元数据");return;}repeat();}
        catch(Exception e){locked=false;say("手动控制失败："+e.getMessage());try{repeat();}catch(Exception ignored){}}
    });}
    public void adjustExposure(boolean sensitivity,float factor){h.post(()->{
        if(session==null||phase!=0||!locked){say("请先锁定曝光");return;}
        try{
            if(sensitivity){Range<Integer> r=chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);if(r!=null)iso=r.clamp(Math.round(iso*factor));}
            else{Range<Long> r=chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);if(r!=null)exposure=r.clamp(Math.round((double)exposure*factor));Long max=chars.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION);duration=Math.max(duration,exposure);if(max!=null)duration=Math.min(duration,max);}
            repeat();say("手动曝光参数已更新");
        }catch(Exception e){say("调整失败："+e.getMessage());}
    });}
    public void toggleTorch(){h.post(()->{if(session==null||phase!=0||!flash){say("补光暂不可用");return;}try{torch=!torch;repeat();say(torch?"已请求开启补光":"已关闭补光");}catch(Exception e){torch=false;try{repeat();}catch(Exception ignored){}say("补光失败："+e.getMessage());}});}
    public void requestDng(){h.post(()->{if(!raw||session==null||phase!=0){say("只有 RAW 实时采集可导出 DNG");return;}if(dngPending)return;dngPending=true;say("正在捕获下一帧 DNG…");h.postDelayed(()->{if(dngPending){dngPending=false;say("DNG 采集超时");}},10000);});}
    private void exportDng(Image im,TotalCaptureResult res){
        File file=null;
        try{
            file=File.createTempFile("meatlight-",".dng",context.getCacheDir());
            try(DngCreator creator=new DngCreator(chars,res);FileOutputStream out=new FileOutputStream(file)){creator.setOrientation(orientation==90?6:orientation==180?3:orientation==270?8:1);creator.writeImage(out,im);}
            if(closing)file.delete();else listener.dng(file);
        }catch(Exception e){if(file!=null)file.delete();say("DNG 导出失败："+e.getMessage());}
    }
    public void startPair(){h.post(()->{
        if(!raw||!manual||!flash||session==null||phase!=0||latest==null){say("差分要求 RAW、手动曝光、补光和实时画面");return;}
        oldLocked=locked;oldTorch=torch;oldExposure=exposure;oldDuration=duration;oldIso=iso;oldFocus=focus;
        if(!lockLatest()){say("没有有效手动曝光元数据");return;}
        try{
            torch=false;ambient=null;phase=1;settle=0;phaseStarted=0;long token=++phaseToken;repeat();
            say("差分：保持手机静止，正在采集环境光 RAW");
            h.postDelayed(()->{if(!closing&&phase!=0&&token==phaseToken)abortPair("补光/曝光元数据未稳定或采集超时");},18000);
        }catch(Exception e){abortPair("差分启动失败："+e.getMessage());}
    });}
    private void handlePair(RawMath.Frame f,float[] matrix,TotalCaptureResult r,long now){
        Object tag=r.getRequest().getTag();if(!(tag instanceof Integer)||((Integer)tag)!=phase)return;
        Long e=r.get(CaptureResult.SENSOR_EXPOSURE_TIME);Integer i=r.get(CaptureResult.SENSOR_SENSITIVITY);
        Integer fm=r.get(CaptureResult.FLASH_MODE),fs=r.get(CaptureResult.FLASH_STATE);
        Float fd=r.get(CaptureResult.LENS_FOCUS_DISTANCE);
        if(e==null||i==null||Math.abs(e-exposure)>Math.max(1000,exposure/100)||Math.abs(i-iso)>Math.max(1,iso/100))return;
        if(phase==1&&(!Objects.equals(fm,CaptureRequest.FLASH_MODE_OFF)||Objects.equals(fs,CaptureResult.FLASH_STATE_FIRED)||Objects.equals(fs,CaptureResult.FLASH_STATE_PARTIAL)))return;
        if(phase==2&&(!Objects.equals(fm,CaptureRequest.FLASH_MODE_TORCH)||!Objects.equals(fs,CaptureResult.FLASH_STATE_FIRED)))return;
        if(phaseStarted==0)phaseStarted=now;
        if(++settle<3||now-phaseStarted<350)return;
        if(phase==1){
            ambient=f;ambientExposure=e;ambientIso=i;ambientFocus=fd;phase=2;torch=true;settle=0;phaseStarted=0;
            try{repeat();say("差分：正在采集白光补光 RAW");}catch(Exception ex){abortPair("无法开启补光："+ex.getMessage());}
        }else{
            if(!Objects.equals(ambientExposure,e)||!Objects.equals(ambientIso,i)||(ambientFocus!=null&&fd!=null&&Math.abs(ambientFocus-fd)>.015f)){abortPair("两帧曝光、ISO 或焦距不一致");return;}
            RawMath.Frame base=ambient;restorePair(); // turn off torch before expensive processing
            try{RawMath.Difference d=RawMath.difference(base,f);listener.difference(d,matrix);say("已完成双帧差分；点击中性参考物校准，紫色区域为无效。");}
            catch(Exception ex){say("差分被拒绝："+ex.getMessage());}
        }
    }
    private void restorePair(){
        phaseToken++;phase=0;ambient=null;torch=oldTorch;locked=oldLocked;exposure=oldExposure;duration=oldDuration;iso=oldIso;focus=oldFocus;
        try{repeat();}catch(Exception ex){torch=false;locked=false;try{repeat();}catch(Exception ignored){}say("恢复预览失败："+ex.getMessage());}
    }
    private void abortPair(String msg){if(phase!=0)restorePair();say(msg);}
}
