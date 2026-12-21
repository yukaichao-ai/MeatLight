package com.local.meatlight;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

public final class LiveCameraActivity extends Activity {
    private static final int REQUEST_CAMERA=61,SAVE=62;
    private static final int WHITE=0xffeff5f2,MUTED=0xffbfcbc5,GREEN=0xff9ce8ba;
    private final Handler main=new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private LinearLayout top,bottom;
    private FastPreview preview;
    private TextView info,hint,gainBadge;
    private IconButton calibrate,torchButton,compareButton,saveButton;
    private SurfaceTexture target;
    private FastCamera camera;
    private int maxTexture=4096,epoch,policy=0,compare=0,rotationOffset=0;
    private List<FastCamera.Mode> modes=Collections.emptyList();
    private FastCamera.Mode selected;
    private String preferred="";
    private SharedPreferences prefs;
    private boolean foreground=false,locked=false,hasFlash=false,hasAwb=false,actualAwb=false,wantTorch=false,fill=true,hidden=false,awaiting=false,saving=false;
    private float[] gain={1,1,1};
    private float strength=1f,ev=0f,sampleX,sampleY,renderedFps,cameraFps;
    private long exposure;
    private int iso;
    private byte[] pendingJpeg;
    private String state="正在启动…";
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView label(String s,int size,int color){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);return t;
    }
    private GradientDrawable bg(int color,float radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;
    }
    private void immersive(){
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
    @Override public void onWindowFocusChanged(boolean focus){super.onWindowFocusChanged(focus);if(focus)immersive();}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON|WindowManager.LayoutParams.FLAG_FULLSCREEN);
        WindowManager.LayoutParams attrs=getWindow().getAttributes();
        if(Build.VERSION.SDK_INT>=28)attrs.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        if(Build.VERSION.SDK_INT>=23){
            Display display=getWindowManager().getDefaultDisplay();Display.Mode current=display.getMode(),best=current;
            for(Display.Mode m:display.getSupportedModes())if(m.getPhysicalWidth()==current.getPhysicalWidth()&&m.getPhysicalHeight()==current.getPhysicalHeight()&&m.getRefreshRate()>best.getRefreshRate())best=m;
            attrs.preferredDisplayModeId=best.getModeId();
        }
        getWindow().setAttributes(attrs);immersive();
        prefs=getSharedPreferences("live-calibration",MODE_PRIVATE);
        locked=prefs.getBoolean("locked",false);
        for(int i=0;i<3;i++)gain[i]=FastColor.clamp(prefs.getFloat("gain"+i,1),.2f,12f);
        strength=FastColor.clamp(prefs.getFloat("strength",1),0,1.3f);ev=FastColor.clamp(prefs.getFloat("ev",0),-3,3);
        fill=prefs.getBoolean("fill",true);policy=Math.max(0,Math.min(2,prefs.getInt("policy",0)));preferred=prefs.getString("size","");rotationOffset=FastColor.normalizeRotation(prefs.getInt("rotationOffset",0));
        root=new FrameLayout(this);root.setBackgroundColor(Color.BLACK);
        preview=new FastPreview(this,new FastPreview.Listener(){
            @Override public void ready(SurfaceTexture st,int max){target=st;maxTexture=max;if(foreground)restart();}
            @Override public void fps(float value){if(!foreground)return;renderedFps=value;refreshInfo();}
            @Override public void calibrated(float[] g){
                if(!foreground||!awaiting)return;awaiting=false;
                if(g==null){locked=false;if(camera!=null)camera.awb(false,false);persist();showHint("参考点过暗、过曝或缺色；请选择浅灰物体重试。");refreshControls();return;}
                gain=g.clone();locked=true;persist();refreshControls();style();
                showHint(actualAwb?"校准比例与相机白平衡已锁定":"校准比例已锁定；设备 ISP 白平衡可能继续变化");
            }
            @Override public void saved(byte[] rgba,int w,int h){if(isFinishing()||isDestroyed()){saving=false;return;}encodeSnapshot(rgba,w,h);}
            @Override public void error(String s){saving=false;awaiting=false;showHint(s);refreshControls();}
        });
        root.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        preview.setOnTouchListener((v,event)->{
            if(event.getActionMasked()==MotionEvent.ACTION_UP){
                if(hidden){hidden=false;overlay();return true;}
                if(awaiting)return true;
                if(locked){showHint("校准比例已锁定，点击下方锁定图标可重新校准。");return true;}
                beginCalibration(event.getX(),event.getY());return true;
            }return true;
        });
        makeTop();makeBottom();
        root.setOnApplyWindowInsetsListener((v,insets)->{
            int a=0,z=0,l=0,r=0;
            if(Build.VERSION.SDK_INT>=28&&insets.getDisplayCutout()!=null){
                DisplayCutout c=insets.getDisplayCutout();a=c.getSafeInsetTop();z=c.getSafeInsetBottom();l=c.getSafeInsetLeft();r=c.getSafeInsetRight();
            }
            FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)top.getLayoutParams();p.setMargins(dp(12)+l,dp(10)+a,dp(12)+r,0);top.setLayoutParams(p);
            FrameLayout.LayoutParams q=(FrameLayout.LayoutParams)bottom.getLayoutParams();q.setMargins(dp(10)+l,0,dp(10)+r,dp(10)+z);bottom.setLayoutParams(q);
            return insets;
        });
        setContentView(root);preview.rotationOffset(rotationOffset);style();refreshControls();refreshInfo();
        showHint(locked?"已载入上次锁定比例；更换环境光后请重新校准。":"点击画面中的白色砧板或中性灰色物体，自动校准并锁定。");
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.CAMERA},REQUEST_CAMERA);
    }
    private void makeTop(){
        top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);top.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout badge=new LinearLayout(this);badge.setOrientation(LinearLayout.VERTICAL);badge.setPadding(dp(12),dp(7),dp(12),dp(7));badge.setBackground(bg(0xc51a2521,15));
        TextView brand=label("●  MeatLight  ·  LIVE",12,GREEN);brand.setTypeface(null,1);badge.addView(brand);
        info=label("正在连接相机",12,WHITE);badge.addView(info);
        top.addView(badge,new LinearLayout.LayoutParams(0,-2,1));
        IconButton minimal=new IconButton("eye","隐藏",()->{hidden=true;overlay();});top.addView(minimal,new LinearLayout.LayoutParams(dp(52),dp(58)));
        IconButton settings=new IconButton("settings","设置",this::settings);top.addView(settings,new LinearLayout.LayoutParams(dp(52),dp(58)));
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(-1,-2,Gravity.TOP);p.setMargins(dp(12),dp(10),dp(12),0);root.addView(top,p);
    }
    private void makeBottom(){
        bottom=new LinearLayout(this);bottom.setOrientation(LinearLayout.VERTICAL);bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        gainBadge=label("",12,GREEN);gainBadge.setGravity(Gravity.CENTER);gainBadge.setPadding(dp(10),dp(5),dp(10),dp(5));gainBadge.setBackground(bg(0xb0182420,12));bottom.addView(gainBadge,new LinearLayout.LayoutParams(-2,-2));
        hint=label("",12,WHITE);hint.setGravity(Gravity.CENTER);hint.setPadding(dp(12),dp(6),dp(12),dp(6));hint.setBackground(bg(0xb0182420,12));hint.setMaxLines(3);
        LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2);hp.setMargins(0,dp(5),0,dp(6));bottom.addView(hint,hp);
        LinearLayout actions=new LinearLayout(this);actions.setGravity(Gravity.CENTER);actions.setPadding(dp(4),dp(4),dp(4),dp(4));actions.setBackground(bg(0xd51a2521,22));
        calibrate=new IconButton("unlock","校准",()->{
            if(awaiting)return;
            if(locked){locked=false;persist();if(camera!=null)camera.awb(false,false);showHint("校准已解锁；点击白色或灰色参考物重新校准。");}
            else{showHint("点击画面中同一光照下的白色砧板或灰卡。");}
            refreshControls();
        });
        torchButton=new IconButton("torch","补光",()->{
            if(camera==null||!hasFlash||awaiting)return;wantTorch=!wantTorch;camera.torch(wantTorch);refreshControls();
            showHint(locked?"补光变化，增益保持锁定；建议重新校准。":"补光已切换，点击中性物体进行校准。");
        });
        compareButton=new IconButton("compare","对照",()->{compare=(compare+1)%3;style();refreshControls();});
        saveButton=new IconButton("capture","保存",()->{
            if(saving||!preview.hasFrame()||awaiting)return;saving=true;refreshControls();showHint("正在保存当前校正帧…");preview.snapshot();
        });
        for(IconButton b:new IconButton[]{calibrate,torchButton,compareButton,saveButton})actions.addView(b,new LinearLayout.LayoutParams(0,dp(66),1));
        bottom.addView(actions,new LinearLayout.LayoutParams(-1,-2));FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);p.setMargins(dp(10),0,dp(10),dp(10));root.addView(bottom,p);
    }
    private void overlay(){top.setVisibility(hidden?View.GONE:View.VISIBLE);bottom.setVisibility(hidden?View.GONE:View.VISIBLE);}
    private void showHint(String s){if(hint!=null)hint.setText(s);}
    private void persist(){
        SharedPreferences.Editor e=prefs.edit().putBoolean("locked",locked).putFloat("strength",strength).putFloat("ev",ev).putBoolean("fill",fill).putInt("policy",policy).putString("size",preferred).putInt("rotationOffset",rotationOffset);
        for(int i=0;i<3;i++)e.putFloat("gain"+i,gain[i]);e.apply();
    }
    private void style(){if(preview!=null)preview.style(FastColor.effective(gain,strength,ev),compare,fill);}
    private void refreshControls(){
        if(calibrate==null)return;
        calibrate.set(locked?"lock":"unlock",awaiting?"校准中":locked?"已锁定":"校准",locked);
        torchButton.set("torch",wantTorch?"补光开":"补光",wantTorch);torchButton.setEnabled(hasFlash&&!awaiting);
        compareButton.set("compare",compare==1?"原图":compare==2?"分屏":"校正",compare!=0);
        saveButton.set("capture",saving?"保存中":"保存",false);saveButton.setEnabled(!saving);
        gainBadge.setText(String.format(Locale.US,"%s  R %.2f   G %.2f   B %.2f%s",locked?"锁定":"未锁定",gain[0],gain[1],gain[2],actualAwb?"  ·  AWB锁":""));
    }
    private void refreshInfo(){
        if(info==null)return;
        if(selected==null){info.setText(state);return;}
        info.setText(String.format(Locale.US,"%s  ·  %.0f FPS\n相机 %.0f  /  目标 ≤%d",selected.key(),renderedFps,cameraFps,selected.fps));
    }
    private int displayDegrees(){int r=getWindowManager().getDefaultDisplay().getRotation();return r==Surface.ROTATION_90?90:r==Surface.ROTATION_180?180:r==Surface.ROTATION_270?270:0;}
    private void restart(){
        stop();final int e=epoch;
        main.postDelayed(()->{if(e==epoch&&foreground)start();},250);
    }
    private void start(){
        if(!foreground||target==null||camera!=null||checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)return;
        final int e=++epoch;
        camera=new FastCamera(this,target,maxTexture,displayDegrees(),policy,preferred,locked,wantTorch,new FastCamera.Listener(){
            private boolean valid(){return foreground&&e==epoch;}
            @Override public void modes(List<FastCamera.Mode> m,boolean f,boolean a){main.post(()->{if(!valid())return;modes=m;hasFlash=f;hasAwb=a;refreshControls();});}
            @Override public void configured(FastCamera.Mode m){main.post(()->{if(!valid())return;selected=m;preview.stream(m.size.getWidth(),m.size.getHeight(),m.rotation);refreshInfo();});}
            @Override public void stats(float f,long ex,int i,boolean awb,boolean torch){main.post(()->{if(!valid())return;cameraFps=f;exposure=ex;iso=i;actualAwb=awb;refreshInfo();refreshControls();});}
            @Override public void status(String s){main.post(()->{if(!valid())return;state=s;refreshInfo();if(!s.equals("实时取景已开启"))showHint(s);});}
            @Override public void awbReady(boolean actual){main.post(()->{
                if(!valid()||!awaiting)return;actualAwb=actual;
                main.postDelayed(()->{if(valid()&&awaiting)preview.calibrateAt(sampleX,sampleY);},100);
            });}
        });
        camera.start();
    }
    private void stop(){
        epoch++;awaiting=false;actualAwb=false;FastCamera old=camera;camera=null;if(old!=null)old.close();
        selected=null;renderedFps=0;cameraFps=0;state="正在连接相机";hasFlash=false;
        if(preview!=null)preview.clear();refreshInfo();refreshControls();
    }
    @Override protected void onResume(){super.onResume();foreground=true;immersive();if(preview!=null){preview.onResume();start();}}
    @Override protected void onPause(){foreground=false;stop();if(preview!=null)preview.onPause();super.onPause();}
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] result){
        super.onRequestPermissionsResult(code,permissions,result);
        if(code==REQUEST_CAMERA){if(result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED)start();else showHint("相机未授权。可在设置里进入照片模式。");}
    }
    private void beginCalibration(float x,float y){
        if(!preview.hasFrame()||camera==null){showHint("请等待实时取景。");return;}
        awaiting=true;sampleX=x;sampleY=y;refreshControls();showHint("正在采样中性色并锁定比例…");
        if(hasAwb)camera.awb(true,true);else{actualAwb=false;preview.calibrateAt(x,y);}
        final int e=epoch;main.postDelayed(()->{if(e==epoch&&awaiting){awaiting=false;locked=false;if(camera!=null)camera.awb(false,false);refreshControls();showHint("校准超时，请重试。");}},3500);
    }
    private void settings(){
        String[] names={"性能策略 / 分辨率","校色强度与亮度","显示比例","重置校准比例","重新连接相机","导入照片 / 兼容版","关于 MeatLight","画面方向修正"};
        new AlertDialog.Builder(this).setTitle("实时取景设置").setItems(names,(d,n)->{
            switch(n){
                case 0:chooseMode();break;
                case 1:adjust();break;
                case 2:new AlertDialog.Builder(this).setTitle("取景画面").setSingleChoiceItems(new String[]{"全屏填充（裁切边缘）","完整画面（保留比例）"},fill?0:1,(a,b)->{fill=b==0;persist();style();a.dismiss();}).show();break;
                case 3:locked=false;awaiting=false;gain=new float[]{1,1,1};strength=1;ev=0;if(camera!=null)camera.awb(false,false);persist();style();refreshControls();showHint("已重置，点击中性参考物校准。");break;
                case 4:restart();break;
                case 5:startActivity(new Intent(this,MainActivity.class));break;
                case 6:new AlertDialog.Builder(this).setTitle("MeatLight 0.3.1-alpha1").setMessage("Camera2 · GPU 实时色彩校正\n相机数据：ISP 处理后的 SurfaceTexture，不使用 RAW。\n采集 "+String.format(Locale.US,"%.1f",cameraFps)+" FPS / 显示 "+String.format(Locale.US,"%.1f",renderedFps)+" FPS\nISO "+iso+" / "+String.format(Locale.US,"%.2f",exposure/1e6)+" ms\n"+preview.orientationInfo()+"\n所有运算在手机本地完成。颜色不是食品安全检测。").setPositiveButton("关闭",null).show();break;
                case 7:chooseRotation();break;
            }
        }).show();
    }
    private void chooseRotation(){
        if(awaiting||saving){showHint("请先完成校准或保存");return;}
        new AlertDialog.Builder(this).setTitle("画面方向修正")
            .setSingleChoiceItems(new String[]{"自动方向（推荐）","额外顺时针 90°","额外旋转 180°","额外逆时针 90°"},rotationOffset/90,(d,n)->{
                rotationOffset=n*90;preview.rotationOffset(rotationOffset);persist();d.dismiss();
                showHint("方向已调整；画面保持原始比例，锁定的 RGB 增益不变。");
            }).setNegativeButton("取消",null).show();
    }
    private void chooseMode(){
        List<String> labels=new ArrayList<>(Arrays.asList("自动均衡 · 优先 ≥60fps，再选高分辨率","帧率优先 · 最高公布 FPS","分辨率优先 · 最大预览流"));
        List<FastCamera.Mode> choices=new ArrayList<>(modes);for(FastCamera.Mode m:choices)labels.add(m.label());
        int checked=policy;for(int i=0;i<choices.size();i++)if(choices.get(i).key().equals(preferred))checked=i+3;
        new AlertDialog.Builder(this).setTitle("预览性能（由设备支持决定）").setSingleChoiceItems(labels.toArray(new String[0]),checked,(d,i)->{
            if(i<3){policy=i;preferred="";}else preferred=choices.get(i-3).key();
            persist();d.dismiss();restart();showHint("切换预览流；已保存的校准比例不变。");
        }).setNegativeButton("取消",null).show();
    }
    private void adjust(){
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(dp(18),dp(10),dp(18),dp(8));
        addSlider(panel,"校色强度",130,Math.round(strength*100),v->{strength=v/100f;style();persist();},v->v+"%");
        addSlider(panel,"亮度补偿",60,Math.round(ev*10)+30,v->{ev=(v-30)/10f;style();persist();},v->String.format(Locale.US,"%+.1f EV",(v-30)/10f));
        TextView note=label("滑块只调整显示效果，锁定的 R/G/B 比例不会改变。",12,WHITE);panel.addView(note);
        new AlertDialog.Builder(this).setTitle("实时校色").setView(panel).setPositiveButton("完成",null).show();
    }
    interface OnValue{void set(int v);} interface Format{String get(int v);}
    private void addSlider(LinearLayout parent,String name,int max,int value,OnValue cb,Format f){
        TextView l=label(name+"  "+f.get(value),14,WHITE);parent.addView(l);SeekBar bar=new SeekBar(this);bar.setMax(max);bar.setProgress(value);parent.addView(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int v,boolean user){l.setText(name+"  "+f.get(v));cb.set(v);}
            public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){}
        });
    }
    private void encodeSnapshot(byte[] rgba,int w,int h){
        new Thread(()->{
            try{
                Bitmap bmp=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);int[] row=new int[w];
                for(int y=0;y<h;y++){int src=(h-1-y)*w*4;for(int x=0;x<w;x++){int k=src+x*4;row[x]=0xff000000|((rgba[k]&255)<<16)|((rgba[k+1]&255)<<8)|(rgba[k+2]&255);}bmp.setPixels(row,0,w,0,y,w,1);}
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();boolean ok=bmp.compress(Bitmap.CompressFormat.JPEG,95,bytes);bmp.recycle();if(!ok)throw new IOException("JPEG 编码");
                byte[] data=bytes.toByteArray();main.post(()->{
                    if(isFinishing()||isDestroyed()){saving=false;return;}
                    pendingJpeg=data;try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/jpeg").putExtra(Intent.EXTRA_TITLE,"MeatLight-"+System.currentTimeMillis()+".jpg"),SAVE);}
                    catch(Exception ex){pendingJpeg=null;saving=false;refreshControls();showHint("无法打开保存位置");}
                });
            }catch(Exception|OutOfMemoryError ex){main.post(()->{saving=false;refreshControls();showHint("保存失败："+ex.getMessage());});}
        },"MeatLight-JPEG").start();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(request!=SAVE)return;byte[] bytes=pendingJpeg;pendingJpeg=null;Uri uri=result==RESULT_OK&&data!=null?data.getData():null;
        if(uri==null||bytes==null){saving=false;refreshControls();showHint("已取消保存");return;}
        new Thread(()->{
            String msg;try(OutputStream out=getContentResolver().openOutputStream(uri,"w")){if(out==null)throw new IOException("无法打开目标");out.write(bytes);msg="已保存校正照片";}
            catch(Exception ex){msg="保存失败："+ex.getMessage();}
            String s=msg;main.post(()->{saving=false;refreshControls();showHint(s);});
        },"MeatLight-Write").start();
    }
    /** Compact accessible line icons, rendered locally as vectors at display density. */
    private final class IconButton extends LinearLayout{
        final Glyph glyph;final TextView caption;String icon;boolean active;
        IconButton(String i,String text,Runnable click){
            super(LiveCameraActivity.this);setOrientation(VERTICAL);setGravity(Gravity.CENTER);setPadding(dp(4),dp(4),dp(4),dp(4));
            setClickable(true);setFocusable(true);setBackground(bg(0x182e4940,12));glyph=new Glyph();addView(glyph,new LinearLayout.LayoutParams(dp(28),dp(28)));
            caption=label(text,11,WHITE);caption.setGravity(Gravity.CENTER);addView(caption,new LinearLayout.LayoutParams(-1,-2));set(i,text,false);setOnClickListener(v->click.run());
        }
        void set(String i,String s,boolean a){icon=i;active=a;caption.setText(s);caption.setTextColor(a?GREEN:WHITE);setContentDescription(s);glyph.invalidate();}
        @Override public void setEnabled(boolean v){super.setEnabled(v);setAlpha(v?1f:.40f);}
        private final class Glyph extends View{
            private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
            Glyph(){super(LiveCameraActivity.this);}
            @Override protected void onDraw(Canvas c){
                c.save();c.scale(getWidth()/32f,getHeight()/32f);p.setColor(active?GREEN:WHITE);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.2f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
                if("lock".equals(icon)||"unlock".equals(icon)){
                    c.drawRoundRect(7,14,25,27,3,3,p);if("lock".equals(icon))c.drawArc(10,4,22,18,180,180,false,p);else{c.drawArc(12,4,24,18,180,180,false,p);c.drawLine(12,11,12,14,p);}
                    c.drawLine(16,19,16,23,p);
                }else if("torch".equals(icon)){
                    Path bolt=new Path();bolt.moveTo(18,3);bolt.lineTo(7,18);bolt.lineTo(15,18);bolt.lineTo(13,29);bolt.lineTo(26,12);bolt.lineTo(18,12);bolt.close();c.drawPath(bolt,p);
                }else if("compare".equals(icon)){
                    c.drawRoundRect(4,6,28,26,3,3,p);c.drawLine(16,6,16,26,p);c.drawLine(8,19,12,13,p);c.drawLine(20,13,24,19,p);
                }else if("capture".equals(icon)){
                    c.drawCircle(16,16,12,p);p.setStyle(Paint.Style.FILL);c.drawCircle(16,16,8,p);
                }else if("settings".equals(icon)){
                    c.drawCircle(16,16,5,p);for(int i=0;i<8;i++){c.save();c.rotate(45*i,16,16);c.drawLine(16,5,16,9,p);c.restore();}c.drawCircle(16,16,10,p);
                }else{
                    Path eye=new Path();eye.moveTo(3,16);eye.quadTo(16,1,29,16);eye.quadTo(16,31,3,16);c.drawPath(eye,p);c.drawCircle(16,16,4,p);
                }
                c.restore();
            }
        }
    }
}
