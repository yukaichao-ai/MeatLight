package com.local.meatlight;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/** Native Camera2 UI. The old WebView activity remains an explicit compatibility option. */
public final class NativeCameraActivity extends Activity {
    private static final int CAMERA=40,SAVE_JPEG=41,SAVE_DNG=42;
    private static final int BG=0xff101513, FG=0xffe9f2ec, ACCENT=0xffa8e2b4;
    private LinearPreview preview;
    private TextView status,diag,refText,strengthText,evText;
    private Histogram histogram;
    private Button pair,dng,torch,lock,live,source,compare,matrixButton;
    private CameraEngine engine;
    private int generation;
    private boolean paused=true,forceYuv=false,raw=false,manualCap=false,flashCap=false,frozen=false,manualRef=false,useMatrix=true,glReady=false;
    private int viewMode=0;
    private float strength=1,ev=0;
    private float[] gains={1,1,1},matrix=RawMath.IDENTITY.clone();
    private RawMath.Frame latest;
    private long lastAuto,lastStats;
    private String diagnostics="";
    private byte[] pendingJpeg;
    private File pendingDng;
    private boolean exportBusy;
    private static final class Incoming{
        final RawMath.Frame frame;final float[] matrix;final String diagnostics;final boolean raw;
        Incoming(RawMath.Frame f,float[] m,String d,boolean r){frame=f;matrix=m;diagnostics=d;raw=r;}
    }
    private int dp(float value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private TextView text(String s,int size){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(FG);return v;}
    private Button button(String label,Runnable action){Button b=new Button(this);b.setText(label);b.setTextSize(12);b.setAllCaps(false);b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(dp(2),0,dp(2),0);b.setOnClickListener(v->action.run());return b;}
    private LinearLayout row(LinearLayout parent,Button... buttons){
        LinearLayout r=new LinearLayout(this);r.setOrientation(LinearLayout.HORIZONTAL);
        for(Button b:buttons)r.addView(b,new LinearLayout.LayoutParams(0,dp(44),1));parent.addView(r);return r;
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ActivityManager am=(ActivityManager)getSystemService(Context.ACTIVITY_SERVICE);
        if(am.getDeviceConfigurationInfo().reqGlEsVersion<0x30000){Toast.makeText(this,"设备不支持 OpenGL ES 3.0，进入兼容版",Toast.LENGTH_LONG).show();compat();return;}
        // Remove abandoned exports from previous process sessions. No user documents are touched.
        File[] tmp=getCacheDir().listFiles((dir,name)->name.startsWith("meatlight-")&&name.endsWith(".dng"));
        if(tmp!=null)for(File f:tmp)if(System.currentTimeMillis()-f.lastModified()>24*3600000L)f.delete();
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(BG);root.setPadding(dp(8),dp(6),dp(8),dp(4));
        TextView title=text("MeatLight 0.2 · 原生相机实验版",19);title.setTextColor(ACCENT);root.addView(title);
        diag=text("正在检测后置摄像头能力…",12);root.addView(diag);
        preview=new LinearPreview(this,new LinearPreview.Callback(){
            @Override public void point(float x,float y){calibrate(x,y);}
            @Override public void error(String message){say(message);}});
        glReady=true;root.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
        status=text("点击同光照下的白色砧板/灰卡校准；紫色为无效像素。",12);status.setTextColor(ACCENT);status.setMinLines(2);root.addView(status);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);
        LinearLayout controls=new LinearLayout(this);controls.setOrientation(LinearLayout.VERTICAL);scroll.addView(controls);
        int panel=Math.min(dp(360),Math.round(getResources().getDisplayMetrics().heightPixels*.46f));root.addView(scroll,new LinearLayout.LayoutParams(-1,panel));
        source=button("自动 RAW",()->{forceYuv=!forceYuv;frozen=false;source.setText(forceYuv?"强制 YUV":"自动 RAW");restart();});
        live=button("恢复实时",()->{frozen=false;live.setText("冻结画面");manualRef=false;lastAuto=0;gains=new float[]{1,1,1};if(engine==null)start();say("实时预览");});
        live.setOnClickListener(v->{if(frozen){frozen=false;live.setText("冻结画面");manualRef=false;lastAuto=0;gains=new float[]{1,1,1};if(engine==null)start();say("实时预览");}
            else if(latest!=null){frozen=true;live.setText("恢复实时");say("已冻结校色画面；相机仍在前台采集。");}});
        live.setText("冻结画面");
        row(controls,source,live,button("兼容/导入照片",this::compat));
        torch=button("补光开关",()->{if(engine!=null)engine.toggleTorch();});lock=button("曝光锁定/解锁",()->{if(engine!=null)engine.toggleLock();});
        pair=button("RAW 补光差分",()->{if(engine!=null){frozen=false;live.setText("冻结画面");engine.startPair();}});
        row(controls,torch,lock,pair);
        row(controls,button("快门 ÷2",()->adjust(false,.5f)),button("快门 ×2",()->adjust(false,2)),button("ISO ÷2",()->adjust(true,.5f)),button("ISO ×2",()->adjust(true,2)));
        compare=button("原始/分屏",()->{viewMode=(viewMode+1)%3;compare.setText(viewMode==1?"未校色":viewMode==2?"左原/右校":"原始/分屏");redraw();});
        matrixButton=button("CCM 开",()->{useMatrix=!useMatrix;matrixButton.setText(useMatrix?"CCM 开":"CCM 关");redraw();});
        row(controls,button("自动估算",()->{manualRef=false;lastAuto=0;autoCalibrate();redraw();}),compare,matrixButton);
        strengthText=text("校色强度 100%",12);controls.addView(strengthText);SeekBar s=new SeekBar(this);s.setMax(130);s.setProgress(100);controls.addView(s);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar bar,int n,boolean user){strength=n/100f;strengthText.setText("校色强度 "+n+"%");redraw();}
            public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}
        });
        evText=text("亮度 0.0 EV",12);controls.addView(evText);SeekBar e=new SeekBar(this);e.setMax(60);e.setProgress(30);controls.addView(e);
        e.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar bar,int n,boolean user){ev=(n-30)/10f;evText.setText(String.format(Locale.US,"亮度 %+.1f EV",ev));redraw();}
            public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}
        });
        refText=text("参考 RGB：待校准（线性传感器值）",12);controls.addView(refText);
        histogram=new Histogram(this);controls.addView(histogram,new LinearLayout.LayoutParams(-1,dp(48)));
        dng=button("导出完整 DNG",()->{if(engine!=null&&!exportBusy&&pendingDng==null)engine.requestDng();});
        row(controls,dng,button("保存校正 JPEG",this::saveJpeg));
        TextView note=text("原始预览是 Bayer 降采样后的未校色伪 RGB，不是系统相机照片。CCM 为近似矩阵。差分要求静止场景；颜色不等于食品安全。",11);controls.addView(note);
        setContentView(root);updateButtons();
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA);
    }
    private void adjust(boolean iso,float factor){if(engine!=null)engine.adjustExposure(iso,factor);}
    private void say(String s){if(status!=null)status.setText(s);}
    private void compat(){startActivity(new Intent(this,MainActivity.class));finish();}
    private void updateButtons(){if(pair==null)return;pair.setEnabled(raw&&manualCap&&flashCap);dng.setEnabled(raw);torch.setEnabled(flashCap);lock.setEnabled(manualCap);matrixButton.setEnabled(raw);}
    private int displayRotation(){int r=getWindowManager().getDefaultDisplay().getRotation();return r==Surface.ROTATION_90?90:r==Surface.ROTATION_180?180:r==Surface.ROTATION_270?270:0;}
    private void start(){
        if(paused||!glReady||engine!=null||checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)return;
        final int token=++generation;AtomicReference<Incoming> newest=new AtomicReference<>();
        engine=new CameraEngine(this,displayRotation(),new CameraEngine.Listener(){
            private boolean current(){return token==generation&&!paused;}
            @Override public void status(String s){runOnUiThread(()->{if(current())say(s);});}
            @Override public void capabilities(boolean r,boolean m,boolean f){runOnUiThread(()->{if(current()){if(raw!=r){manualRef=false;lastAuto=0;gains=new float[]{1,1,1};}raw=r;manualCap=m;flashCap=f;updateButtons();}});}
            @Override public void frame(RawMath.Frame f,float[] m,String d,boolean r){
                Incoming prior=newest.getAndSet(new Incoming(f,m,d,r));
                if(prior==null)runOnUiThread(()->{Incoming in=newest.getAndSet(null);if(in!=null&&current()&&!frozen)show(in);});
            }
            @Override public void difference(RawMath.Difference d,float[] m){runOnUiThread(()->{if(!current())return;
                frozen=true;live.setText("恢复实时");latest=d.frame;matrix=m;raw=true;manualRef=false;lastAuto=0;gains=new float[]{1,1,1};
                // Difference is generally dimmer. The brightness slider can compensate without changing source data.
                diagnostics=String.format(Locale.US,"RAW 双帧差分 · 相关 %.2f · 位移 (%d,%d)\n无效 %.1f%% · 白光信号 %.4f",d.correlation,d.dx,d.dy,d.invalid*100,d.signal);
                diag.setText(diagnostics);autoCalibrate();histogram.setStats(RawMath.stats(latest));redraw();});}
            @Override public void dng(File file){runOnUiThread(()->{if(!current()||pendingDng!=null||exportBusy){file.delete();return;}pendingDng=file;openDocument(SAVE_DNG,"image/x-adobe-dng","MeatLight-"+System.currentTimeMillis()+".dng");});}
        });
        engine.start(forceYuv);
    }
    private void stop(){generation++;CameraEngine old=engine;engine=null;if(old!=null)old.close();raw=false;manualCap=false;flashCap=false;updateButtons();}
    private void restart(){stop();manualRef=false;lastAuto=0;gains=new float[]{1,1,1};start();}
    @Override protected void onResume(){super.onResume();paused=false;if(glReady){preview.onResume();start();}}
    @Override protected void onPause(){paused=true;stop();if(glReady)preview.onPause();super.onPause();}
    @Override protected void onDestroy(){if(pendingDng!=null)pendingDng.delete();pendingDng=null;pendingJpeg=null;super.onDestroy();}
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] result){super.onRequestPermissionsResult(code,p,result);if(code==CAMERA){if(result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED)start();else say("相机权限未授予；可进入兼容版导入照片。");}}
    private void show(Incoming in){
        latest=in.frame;matrix=in.matrix;diagnostics=in.diagnostics;raw=in.raw;long now=SystemClock.elapsedRealtime();
        if(!manualRef&&now-lastAuto>=900)autoCalibrate();
        if(now-lastStats>=800){lastStats=now;RawMath.Stats s=RawMath.stats(latest);histogram.setStats(s);
            diag.setText(diagnostics+String.format(Locale.US," · 无效 %.1f%%",s.invalidFraction()*100));}
        redraw();
    }
    private void autoCalibrate(){
        if(latest==null)return;lastAuto=SystemClock.elapsedRealtime();
        float[] r=RawMath.autoReference(latest),g=RawMath.gains(r);
        if(g!=null){gains=g;reference(r,false);}else refText.setText("自动估算未找到可靠参考，请点击灰卡/砧板");
    }
    private void calibrate(float x,float y){
        if(latest==null)return;
        float[] r=RawMath.sampleReference(latest,x,y),g=RawMath.gains(r);
        if(g==null){say("参考区域过暗、过曝或通道缺失；请选择其他位置或补光。");return;}
        manualRef=true;gains=g;reference(r,true);say("已锁定参考色；换光源后请重新校准。");redraw();
    }
    private void reference(float[] r,boolean locked){
        refText.setText(String.format(Locale.US,"%s参考 %.4f / %.4f / %.4f\n增益 %.2f / %.2f / %.2f%s",locked?"手动":"自动估算",r[0],r[1],r[2],gains[0],gains[1],gains[2],Math.max(gains[0],Math.max(gains[1],gains[2]))>=11.9f?"（通道不足）":""));
    }
    private float[] renderMatrix(){if(!useMatrix)return RawMath.IDENTITY;float k=Math.min(1,strength);float[] m=new float[9];for(int i=0;i<9;i++)m[i]=RawMath.IDENTITY[i]+(matrix[i]-RawMath.IDENTITY[i])*k;return m;}
    private void redraw(){if(latest!=null&&preview!=null)preview.display(latest,RawMath.effectiveGains(gains,strength,ev),renderMatrix(),viewMode,true);}
    private void saveJpeg(){
        if(latest==null||exportBusy||pendingDng!=null)return;
        exportBusy=true;RawMath.Frame f=latest;float[] g=RawMath.effectiveGains(gains,strength,ev),m=renderMatrix();
        new Thread(()->{
            try{int[] px=RawMath.argb(f,g,m,true);Bitmap bmp=Bitmap.createBitmap(px,f.width,f.height,Bitmap.Config.ARGB_8888);
                ByteArrayOutputStream out=new ByteArrayOutputStream();boolean ok=bmp.compress(Bitmap.CompressFormat.JPEG,95,out);bmp.recycle();if(!ok)throw new IOException("JPEG");
                byte[] bytes=out.toByteArray();runOnUiThread(()->{if(isFinishing()||isDestroyed()){exportBusy=false;return;}pendingJpeg=bytes;openDocument(SAVE_JPEG,"image/jpeg","MeatLight-"+System.currentTimeMillis()+".jpg");});
            }catch(Exception ex){runOnUiThread(()->{exportBusy=false;say("导出失败："+ex.getMessage());});}
        },"MeatLight-Export").start();
    }
    private void openDocument(int code,String type,String name){
        try{Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE,name);startActivityForResult(i,code);}
        catch(Exception ex){if(code==SAVE_DNG&&pendingDng!=null){pendingDng.delete();pendingDng=null;}pendingJpeg=null;exportBusy=false;say("无法打开系统保存位置");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(request!=SAVE_JPEG&&request!=SAVE_DNG)return;
        final File file=request==SAVE_DNG?pendingDng:null;final byte[] bytes=request==SAVE_JPEG?pendingJpeg:null;
        pendingDng=null;pendingJpeg=null;
        Uri uri=result==RESULT_OK&&data!=null?data.getData():null;
        if(uri==null||file==null&&bytes==null){if(file!=null)file.delete();exportBusy=false;say("已取消保存或临时文件已失效");return;}
        exportBusy=true;new Thread(()->{
            String msg;
            try(OutputStream out=getContentResolver().openOutputStream(uri,"w")){
                if(out==null)throw new IOException("无法打开目标");
                if(file!=null){try(InputStream in=new FileInputStream(file)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}}else out.write(bytes);
                msg="已保存 "+(request==SAVE_DNG?"原始 DNG":"校正 JPEG");
            }catch(Exception ex){msg="保存失败："+ex.getMessage();}
            finally{if(file!=null)file.delete();}
            final String s=msg;runOnUiThread(()->{exportBusy=false;say(s);});
        },"MeatLight-Save").start();
    }
    private static final class Histogram extends View{
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);private RawMath.Stats stats;
        Histogram(Context c){super(c);}
        void setStats(RawMath.Stats s){stats=s;invalidate();}
        @Override protected void onDraw(Canvas c){super.onDraw(c);if(stats==null)return;
            int[] colors={0xffe56d68,0xff73bd86,0xff789be8};float lane=getWidth()/3f;int max=1;
            for(int[] h:stats.hist)for(int v:h)max=Math.max(max,v);
            for(int k=0;k<3;k++){p.setColor(colors[k]);float bw=(lane-8)/16;
                for(int i=0;i<16;i++){float f=(float)Math.log1p(stats.hist[k][i])/(float)Math.log1p(max);float x=lane*k+i*bw+2;
                    c.drawRect(x,getHeight()*(1-f),x+Math.max(1,bw-1),getHeight(),p);}}
        }
    }
}
