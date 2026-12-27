package org.livecount.overlay;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity implements Monitor.Listener {
    static final int WHITE=0xFFF4F7F9, MUTED=0xFFABB6C3, ACCENT=0xFF5AE9BE;
    static final int PANEL=0xFF1B2029, LINE=0xFF303741, BASE=0xFF101318;
    static final int WRAP=ViewGroup.LayoutParams.WRAP_CONTENT, FULL=ViewGroup.LayoutParams.MATCH_PARENT;
    static final int[] PERIODS={5,20,30,60,120};
    private EditText input;
    private TextView count, source, state, action, note, paste, exit, overlayHint;
    private final TextView[] choices=new TextView[PERIODS.length];
    private Switch toggle;
    private boolean changed, editing, grantPending, requestPending;
    private int dp(float n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private GradientDrawable shape(int color, int radius, int edge) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radius));
        if(edge!=0) d.setStroke(dp(1),edge);
        return d;
    }
    private void clickable(View v, int color, int radius, View.OnClickListener handler) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x227A96A6),shape(color,radius,0),null));
        v.setFocusable(true); v.setOnClickListener(handler);
    }
    private LinearLayout column(boolean horizontal) {
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(horizontal?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        if(horizontal) l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    private TextView text(String value,int size,int color,boolean bold) {
        TextView t=new TextView(this);
        t.setText(value); t.setTextSize(size); t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif",bold?Typeface.BOLD:Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        return t;
    }
    private void add(LinearLayout p,View child,int top) {
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(FULL,WRAP);
        lp.topMargin=dp(top); p.addView(child,lp);
    }
    private void flex(LinearLayout p,View child) { p.addView(child,new LinearLayout.LayoutParams(0,WRAP,1)); }
    private TextView button(String label,int size,int color,int back,int height,View.OnClickListener click) {
        TextView b=text(label,size,color,true);
        b.setGravity(Gravity.CENTER); b.setMinHeight(dp(height));
        clickable(b,back,14,click); return b;
    }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if(Build.VERSION.SDK_INT>=30) getWindow().setDecorFitsSystemWindows(false);
        ScrollView root=new ScrollView(this);
        root.setBackgroundColor(BASE); root.setFillViewport(true);
        if(Build.VERSION.SDK_INT>=30) {
            root.setOnApplyWindowInsetsListener((v,w)->{
                android.graphics.Insets i=w.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left,i.top,i.right,i.bottom);
                return w;
            });
        }
        FrameLayout frame=new FrameLayout(this);
        LinearLayout page=column(false);
        page.setPadding(dp(22),dp(19),dp(22),dp(28));
        int maxWidth=getResources().getConfiguration().screenWidthDp>560 ? dp(540) : FULL;
        frame.addView(page,new FrameLayout.LayoutParams(maxWidth,WRAP,Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        root.addView(frame,new FrameLayout.LayoutParams(FULL,WRAP));
        LinearLayout title=column(true);
        ImageView icon=new ImageView(this); icon.setImageResource(R.drawable.ic_live);
        title.addView(icon,dp(35),dp(35));
        TextView app=text("直播人数浮窗",20,WHITE,true); app.setPadding(dp(11),0,0,0);
        flex(title,app);
        TextView help=button("?",18,MUTED,PANEL,40,v->help());
        help.setContentDescription("使用帮助和隐私说明"); title.addView(help,dp(40),dp(40));
        add(page,title,0);

        LinearLayout card=column(false);
        GradientDrawable panel=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF163C37,0xFF162A2B,0xFF18222A});
        panel.setCornerRadius(dp(24)); panel.setStroke(dp(1),0xFF2A4845);
        card.setBackground(panel); card.setPadding(dp(21),dp(19),dp(20),dp(19));
        LinearLayout caption=column(true);
        flex(caption,text("在线观众",15,0xFFC3DAD6,true));
        state=text("",12,ACCENT,true); state.setGravity(Gravity.CENTER);
        state.setPadding(dp(10),dp(5),dp(10),dp(5)); state.setBackground(shape(0x66111F21,16,0)); caption.addView(state);
        add(card,caption,0);
        LinearLayout display=column(true);
        count=text("—",47,WHITE,true);
        count.setSingleLine(); count.setHorizontallyScrolling(false); count.setFontFeatureSettings("tnum");
        count.setAutoSizeTextTypeUniformWithConfiguration(20,48,1,TypedValue.COMPLEX_UNIT_SP);
        display.addView(count,new LinearLayout.LayoutParams(0,dp(69),1));
        View bars = new View(this) {
            final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
            final float[] lengths={.12f,.28f,.54f,.27f,.60f,.93f,.49f,.21f,.53f,.71f,.37f,.15f};
            @Override public void onDraw(Canvas c) {
                float step=getWidth()/12f,cy=getHeight()/2f;
                paint.setStrokeWidth(step*.47f); paint.setStrokeCap(Paint.Cap.ROUND);
                for(int n=0;n<12;n++) {
                    paint.setColor(ACCENT); paint.setAlpha(55+(int)(lengths[n]*184));
                    c.drawLine((n+.5f)*step,cy*(1-lengths[n]),(n+.5f)*step,cy*(1+lengths[n]),paint);
                }
            }
        };
        display.addView(bars,dp(86),dp(45)); add(card,display,6);
        source=text("",13,0xFFB3C6C7,false); source.setMaxLines(2); source.setEllipsize(TextUtils.TruncateAt.END);
        add(card,source,6); add(page,card,22);

        LinearLayout row=column(true);
        flex(row,text("直播间链接",16,WHITE,true));
        exit=button("断开连接",13,MUTED,0,36,v->{ stopOverlay(); clear(); Monitor.disconnect(); });
        row.addView(exit); row.setMinimumHeight(dp(36)); add(page,row,19);
        LinearLayout field=column(true);
        field.setBackground(shape(PANEL,14,LINE)); field.setPadding(dp(15),dp(4),dp(5),dp(4));
        input=new EditText(this); input.setTextColor(WHITE); input.setHintTextColor(0xFF96A1B0);
        input.setHint("粘贴分享链接或输入网页房间号");
        input.setTextSize(14); input.setBackground(null);
        input.setPadding(0,dp(12),dp(5),dp(12)); input.setSingleLine();
        input.setSaveEnabled(false); input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_GO|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8192)});
        input.setOnEditorActionListener((v,id,event)->{ if(id==EditorInfo.IME_ACTION_GO){submit();return true;}return false; });
        flex(field,input);
        paste=button("粘贴",14,ACCENT,0xFF23332F,42,v->{
            if(input.length()>0) clear(); else paste();
        });
        field.addView(paste,dp(53),dp(44));
        add(page,field,6);
        action=button("查看人数",17,0xFF0C2721,ACCENT,54,v->submit());
        add(page,action,13);
        note=text("",13,MUTED,false); note.setLineSpacing(dp(3),1);
        note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(page,note,12);
        add(page,text("刷新间隔",16,WHITE,true),26);
        LinearLayout intervals=column(true); intervals.setBackground(shape(PANEL,14,0));
        intervals.setPadding(dp(4),dp(4),dp(4),dp(4));
        for(int i=0;i<PERIODS.length;i++) {
            int value=PERIODS[i];
            choices[i]=button(value+" 秒",14,WHITE,0,42,v->Monitor.period(value));
            flex(intervals,choices[i]);
        }
        add(page,intervals,12);
        LinearLayout floating=column(true);
        floating.setPadding(dp(16),dp(16),dp(15),dp(16));
        LinearLayout words=column(false);
        add(words,text("悬浮窗",16,WHITE,true),0);
        overlayHint=text("在其他应用上方显示人数",13,MUTED,false);
        add(words,overlayHint,5); flex(floating,words);
        toggle=new Switch(this); toggle.setClickable(false); toggle.setFocusable(false);
        toggle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        floating.addView(toggle);
        clickable(floating,PANEL,16,v->toggleOverlay());
        add(page,floating,21);
        TextView privacy=text("换直播间时，请重新分享或粘贴链接。",13,MUTED,false);
        privacy.setLineSpacing(dp(3),1); add(page,privacy,13);
        setContentView(root);
        input.addTextChangedListener(new TextWatcher() {
            public void onTextChanged(CharSequence s,int a,int before,int count) {}
            public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
            public void afterTextChanged(Editable s) {
                paste.setText(s.length()==0?"粘贴":"清空");
                if(!editing) { changed=true; onUpdate(); }
            }
        });
        if(Monitor.room!=null) setInput(Monitor.room,false);
        if(saved==null) receive(getIntent());
        onUpdate();
    }
    private void setInput(String s,boolean user) {
        editing=true; input.setText(s); input.setSelection(input.length()); editing=false;
        changed=user; onUpdate();
    }
    private void clear() { setInput("",true); }
    private void paste() {
        try {
            ClipData clip=getSystemService(ClipboardManager.class).getPrimaryClip();
            if(clip!=null && clip.getItemCount()>0) {
                CharSequence data=clip.getItemAt(0).getText();
                if(!TextUtils.isEmpty(data)){ setInput(data.toString(),true); return; }
            }
        } catch(RuntimeException ignored) { }
        toast("请长按输入框粘贴链接");
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); receive(intent);
    }
    private void receive(Intent intent) {
        if(intent!=null && Intent.ACTION_SEND.equals(intent.getAction()) && "text/plain".equals(intent.getType())) {
            try {
                CharSequence data=intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
                if(!TextUtils.isEmpty(data)) setInput(data.toString(),true);
            } catch(RuntimeException ignored) { toast("请手动粘贴直播间链接"); }
            setIntent(new Intent(this,MainActivity.class));
        }
    }
    @Override protected void onStart() { super.onStart(); Monitor.add(this); Monitor.visible(true); onUpdate(); }
    @Override protected void onStop() { Monitor.remove(this); Monitor.visible(false); super.onStop(); }
    @Override protected void onResume() {
        super.onResume();
        if(grantPending) {
            grantPending=false;
            if(Settings.canDrawOverlays(this)) startOverlay();
            else toast("仍可在应用内查看人数");
        }
        onUpdate();
    }
    private void toast(String str) { Toast.makeText(this,str,Toast.LENGTH_SHORT).show(); }
    private void submit() {
        if(!changed && Monitor.room!=null) { Monitor.refresh(); return; }
        String str=input.getText().toString().trim();
        if(str.isEmpty()){ input.requestFocus(); toast("请先粘贴直播间链接"); return; }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(),0);
        input.clearFocus(); changed=false;
        stopOverlay(); Monitor.connect(str);
    }
    private void stopOverlay() {
        if(Monitor.showing) stopService(new Intent(this,OverlayService.class));
    }
    private void toggleOverlay() {
        if(Monitor.showing) {stopOverlay(); return;}
        if(Monitor.number.isEmpty() || changed) { toast("请先查询当前直播间人数"); return; }
        if(!Settings.canDrawOverlays(this)) {
            new AlertDialog.Builder(this).setTitle("允许显示悬浮窗")
                .setMessage("请在系统设置中找到「直播人数浮窗」，允许显示在其他应用上层，然后返回。浮窗只跟踪这次输入的直播间。")
                .setPositiveButton("前往设置",(d,w)->{
                    grantPending=true;
                    try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName()))); }
                    catch(RuntimeException e) {
                        try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); }
                        catch(RuntimeException ignored){ grantPending=false; toast("请在系统设置中手动开启悬浮窗权限"); }
                    }
                }).setNegativeButton("取消",null).show();
        } else startOverlay();
    }
    private void startOverlay() {
        if(Monitor.room==null || changed || !Settings.canDrawOverlays(this)) return;
        if(Build.VERSION.SDK_INT>=33 && !requestPending
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            requestPending=true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},71);
            return;
        }
        try { startForegroundService(new Intent(this,OverlayService.class)); }
        catch(RuntimeException e) { toast("无法启动浮窗，请检查系统权限"); }
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==71) { requestPending=true; startOverlay(); }
    }
    @Override public void onUpdate() {
        boolean known=Monitor.room!=null;
        boolean failed=!Monitor.error.isEmpty();
        boolean has=!Monitor.number.isEmpty();
        boolean busy=Monitor.busy;
        if(known && !changed && !input.getText().toString().equals(Monitor.room)) {
            editing=true; input.setText(Monitor.room); input.setSelection(input.length()); editing=false;
        }
        count.setText(has?Monitor.number:"—");
        state.setText(failed?"暂不可用":busy?"查询中":has?"●  已连接":"未连接");
        state.setTextColor(failed?0xFFFFC578:has||busy?ACCENT:0xFFB2C8C8);
        source.setText(has?(Monitor.name.isEmpty()?"当前直播间":Monitor.name)+"  ·  "+Monitor.time+" 采样":
                busy?"正在核对公开直播页…":failed?"没有可确认的在线人数":"连接直播间后显示具体人数");
        exit.setVisibility(known || busy?View.VISIBLE:View.INVISIBLE);
        action.setText(busy&&!changed?"正在查询…":known&&!changed?"刷新人数":known&&input.length()>0?"切换直播间":"查看人数");
        action.setEnabled(!busy || changed);
        action.setAlpha(action.isEnabled()?1f:.72f);
        note.setTextColor((failed&&!changed)||(known&&changed) ?0xFFFFC578:MUTED);
        if(known && changed) {
            note.setText(input.length()==0 ? "仍在显示原直播间，请粘贴新的链接。" : "仍在显示原直播间，请点「切换直播间」。");
        } else {
            note.setText(failed&&!changed?Monitor.error:known?"数据来自公开直播页，可能有短暂延迟。":"在抖音直播间点「分享」→「复制链接」，然后粘贴到这里。");
        }
        toggle.setChecked(Monitor.showing);
        ((View)toggle.getParent()).setContentDescription("悬浮窗，"+(Monitor.showing?"已开启":"已关闭"));
        overlayHint.setText(Monitor.showing?"点人数刷新，拖动可移位":"在其他应用上方显示人数");
        for(int i=0;i<choices.length;i++) {
            boolean selected=PERIODS[i]==Monitor.interval;
            choices[i].setSelected(selected);
            choices[i].setTextColor(selected?ACCENT:MUTED);
            choices[i].setBackground(shape(selected?0xFF204239:Color.TRANSPARENT,11,0));
        }
    }
    private void help() {
        new AlertDialog.Builder(this).setTitle("使用帮助")
            .setMessage("1. 复制抖音直播间的分享链接，或在系统分享菜单选择「直播人数浮窗」。点「查看人数」才会查询。\n\n2. 短链无法识别时，粘贴浏览器里的 live.douyin.com/数字 地址，或只输入最后的网页房间号。\n\n3. 开启浮窗后可切回抖音。换房需重新分享，锁屏会暂停。5 秒刷新更耗流量。\n\n本工具只访问抖音公开页面，不需要账号、无障碍服务或录屏权限，不保存观看记录。")
            .setPositiveButton("知道了",null).show();
    }
}
