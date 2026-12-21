package com.local.meatlight;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import java.util.*;

/** Single output normal Camera2 preview session. All camera calls are serialized. */
public final class FastCamera {
    public static final class Mode{
        public final Size size;public final Range<Integer> range;public final int cap,fps,rotation;
        Mode(Size s,Range<Integer> r,int c,int o){size=s;range=r;cap=c;fps=FastColor.effectiveFps(c,r.getUpper());rotation=o;}
        public String key(){return size.getWidth()+"x"+size.getHeight();}
        public String label(){return key()+" · 最高 "+fps+" fps";}
    }
    public interface Listener{
        void modes(List<Mode> modes,boolean flash,boolean awb);
        void configured(Mode mode);
        void stats(float cameraFps,long exposure,int iso,boolean locked,boolean torch);
        void status(String message);
        void awbReady(boolean actual);
    }
    private final CameraManager manager;private final Listener listener;private final SurfaceTexture target;
    private final HandlerThread thread=new HandlerThread("MeatLight-FastCamera");private final Handler h;
    private final int displayDegrees,maxTexture,policy;
    private final String preferred;
    private CameraDevice device;private CameraCaptureSession session;private Surface surface;
    private CameraCharacteristics chars;private List<Mode> modes=new ArrayList<>();private Mode selected;
    private boolean flash,awbSupported,torch,lockAwb,waitingAwb;private int awbMatches;
    private volatile boolean closing;
    private long generation,requestId,meter;private int frames;
    public FastCamera(Context c,SurfaceTexture st,int limit,int degrees,int policy,String size,boolean wantLock,boolean wantTorch,Listener cb){
        manager=(CameraManager)c.getSystemService(Context.CAMERA_SERVICE);listener=cb;target=st;maxTexture=limit;displayDegrees=degrees;this.policy=policy;preferred=size;lockAwb=wantLock;torch=wantTorch;
        thread.start();h=new Handler(thread.getLooper());
    }
    public void start(){h.post(this::open);}
    public void close(){closing=true;h.post(()->{dispose();thread.quitSafely();});}
    private void say(String s){if(!closing)listener.status(s);}
    private List<Mode> enumerate(CameraCharacteristics c){
        StreamConfigurationMap map=c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if(map==null)return Collections.emptyList();
        Size[] sizes=map.getOutputSizes(SurfaceTexture.class);Range<Integer>[] ranges=c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if(sizes==null||ranges==null||ranges.length==0)return Collections.emptyList();
        Integer o=c.get(CameraCharacteristics.SENSOR_ORIENTATION);int rotation=FastColor.normalizeRotation((o==null?90:o)+displayDegrees);
        List<Mode> out=new ArrayList<>();
        for(Size s:sizes){
            int w=s.getWidth(),h=s.getHeight();if(Math.min(w,h)<360||w>maxTexture||h>maxTexture)continue;
            long duration;
            try{duration=map.getOutputMinFrameDuration(SurfaceTexture.class,s);}catch(Exception e){duration=0;}
            int cap=FastColor.fpsLimit(duration);Range<Integer> best=null;long score=Long.MIN_VALUE;
            for(Range<Integer> r:ranges){
                if(r.getLower()>cap+1)continue;
                int fps=FastColor.effectiveFps(cap,r.getUpper());
                long rank=(long)fps*1000000L+(r.getUpper()<=cap+1?100000:0)+r.getLower()*100L-r.getUpper();
                if(rank>score){score=rank;best=r;}
            }
            if(best!=null)out.add(new Mode(s,best,cap,rotation));
        }
        out.sort((a,b)->Long.compare(FastColor.rank(b.size.getWidth(),b.size.getHeight(),b.fps,policy),FastColor.rank(a.size.getWidth(),a.size.getHeight(),a.fps,policy)));
        return out;
    }
    @SuppressLint("MissingPermission") private void open(){
        if(closing)return;
        try{
            String id=null;
            // Keep primary rear camera selection stable. Do not switch lens just to claim more FPS.
            for(String x:manager.getCameraIdList()){
                CameraCharacteristics c=manager.getCameraCharacteristics(x);
                if(!Objects.equals(c.get(CameraCharacteristics.LENS_FACING),CameraCharacteristics.LENS_FACING_BACK))continue;
                List<Mode> list=enumerate(c);if(list.isEmpty())continue;
                id=x;chars=c;modes=list;break;
            }
            if(id==null){say("没有可用的后置 Camera2 预览；可进入照片兼容模式。");return;}
            flash=Boolean.TRUE.equals(chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
            awbSupported=Boolean.TRUE.equals(chars.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE));
            if(!flash)torch=false;if(!awbSupported)lockAwb=false;
            listener.modes(Collections.unmodifiableList(new ArrayList<>(modes)),flash,awbSupported);
            if(preferred!=null&&!preferred.isEmpty()){
                for(int i=0;i<modes.size();i++)if(modes.get(i).key().equals(preferred)){Mode m=modes.remove(i);modes.add(0,m);break;}
            }
            long token=++generation;say("正在建立实时预览…");
            manager.openCamera(id,new CameraDevice.StateCallback(){
                @Override public void onOpened(CameraDevice d){if(closing||token!=generation){d.close();return;}device=d;configure(0,token);}
                @Override public void onDisconnected(CameraDevice d){d.close();if(!closing&&token==generation){dispose();say("相机已断开，请重新连接。");}}
                @Override public void onError(CameraDevice d,int e){d.close();if(!closing&&token==generation){dispose();say("相机错误 "+e+"；请重新连接。");}}
            },h);
        }catch(Exception e){dispose();say("开启相机失败："+e.getMessage());}
    }
    private void configure(int index,long token){
        if(closing||token!=generation||device==null)return;
        if(index>=modes.size()){dispose();say("设备未能建立预览，请尝试其他分辨率或兼容模式。");return;}
        selected=modes.get(index);Mode m=selected;
        try{
            if(session!=null){session.close();session=null;}if(surface!=null){surface.release();surface=null;}
            target.setDefaultBufferSize(m.size.getWidth(),m.size.getHeight());surface=new Surface(target);
            device.createCaptureSession(Collections.singletonList(surface),new CameraCaptureSession.StateCallback(){
                @Override public void onConfigured(CameraCaptureSession s){
                    if(closing||token!=generation){s.close();return;}session=s;
                    try{listener.configured(m);repeat();say("实时取景已开启");}
                    catch(Exception e){s.close();if(session==s)session=null;configure(index+1,token);}
                }
                @Override public void onConfigureFailed(CameraCaptureSession s){s.close();if(!closing&&token==generation)configure(index+1,token);}
            },h);
        }catch(Exception e){configure(index+1,token);}
    }
    private boolean contains(int[] values,int val){if(values!=null)for(int v:values)if(v==val)return true;return false;}
    private void repeat()throws CameraAccessException{
        if(device==null||session==null)return;
        CaptureRequest.Builder b=device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);b.addTarget(surface);
        b.set(CaptureRequest.CONTROL_MODE,CaptureRequest.CONTROL_MODE_AUTO);
        // Avoid automatic HAL rotate/crop; SurfaceTexture's own transform is still honored.
        if(Build.VERSION.SDK_INT>=31&&contains(chars.get(CameraCharacteristics.SCALER_AVAILABLE_ROTATE_AND_CROP_MODES),CaptureRequest.SCALER_ROTATE_AND_CROP_NONE))
            b.set(CaptureRequest.SCALER_ROTATE_AND_CROP,CaptureRequest.SCALER_ROTATE_AND_CROP_NONE);
        b.set(CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_ON);
        b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,selected.range);
        b.set(CaptureRequest.CONTROL_AWB_MODE,CaptureRequest.CONTROL_AWB_MODE_AUTO);
        if(awbSupported)b.set(CaptureRequest.CONTROL_AWB_LOCK,lockAwb);
        if(flash)b.set(CaptureRequest.FLASH_MODE,torch?CaptureRequest.FLASH_MODE_TORCH:CaptureRequest.FLASH_MODE_OFF);
        if(contains(chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO))
            b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
        else if(contains(chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE))
            b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        if(contains(chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES),CaptureRequest.NOISE_REDUCTION_MODE_FAST))
            b.set(CaptureRequest.NOISE_REDUCTION_MODE,CaptureRequest.NOISE_REDUCTION_MODE_FAST);
        if(contains(chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES),CaptureRequest.EDGE_MODE_FAST))
            b.set(CaptureRequest.EDGE_MODE,CaptureRequest.EDGE_MODE_FAST);
        if(contains(chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES),CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF))
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
        long id=++requestId,token=generation;
        session.setRepeatingRequest(b.build(),new CameraCaptureSession.CaptureCallback(){
            @Override public void onCaptureCompleted(CameraCaptureSession s,CaptureRequest req,TotalCaptureResult result){
                if(closing||token!=generation||id!=requestId)return;
                long now=SystemClock.elapsedRealtime();frames++;
                boolean locked=Boolean.TRUE.equals(result.get(CaptureResult.CONTROL_AWB_LOCK));
                if(waitingAwb&&locked==lockAwb&&++awbMatches>=2){waitingAwb=false;listener.awbReady(locked);}
                if(meter==0){meter=now;frames=0;}
                else if(now-meter>=1000){
                    float fps=1000f*frames/(now-meter);meter=now;frames=0;
                    Long e=result.get(CaptureResult.SENSOR_EXPOSURE_TIME);Integer i=result.get(CaptureResult.SENSOR_SENSITIVITY),fs=result.get(CaptureResult.FLASH_STATE);
                    listener.stats(fps,e==null?0:e,i==null?0:i,locked,Objects.equals(fs,CaptureResult.FLASH_STATE_FIRED));
                }
            }
        },h);
    }
    public void torch(boolean value){h.post(()->{
        if(closing||session==null||!flash)return;
        try{torch=value;repeat();}catch(Exception e){torch=false;try{repeat();}catch(Exception ignored){}say("补光切换失败");}
    });}
    /** Wait for result metadata from the new locked request, not just the UI state. */
    public void awb(boolean value,boolean sampleAfter){h.post(()->{
        if(closing||session==null){if(sampleAfter&&!closing)listener.awbReady(false);return;}
        if(!awbSupported){if(sampleAfter)listener.awbReady(false);return;}
        try{
            lockAwb=value;waitingAwb=sampleAfter;awbMatches=0;repeat();long token=requestId;
            if(sampleAfter)h.postDelayed(()->{if(!closing&&token==requestId&&waitingAwb){waitingAwb=false;listener.awbReady(false);}},1800);
        }catch(Exception e){waitingAwb=false;if(sampleAfter)listener.awbReady(false);say("系统白平衡锁定失败");}
    });}
    private void dispose(){
        generation++;requestId++;waitingAwb=false;if(session!=null){session.close();session=null;}
        if(device!=null){device.close();device=null;}if(surface!=null){surface.release();surface=null;}
    }
}
