package org.livecount.overlay;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.IOException;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Only the visible activity or an explicitly started overlay keeps polling alive. */
final class Monitor {
    interface Listener { void onUpdate(); }
    static String room, name="", number="", time="", error="";
    static boolean busy, showing;
    static int interval=30;
    private static boolean visible, awake=true;
    private static final ArrayList<Listener> listeners=new ArrayList<>();
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final Runnable poll=Monitor::fetch;
    private static Future<?> task;
    private static long next, lastStart=-30000, blockedUntil;
    private static int generation;

    static void add(Listener l) { if(!listeners.contains(l)) listeners.add(l); }
    static void remove(Listener l) { listeners.remove(l); }
    private static void notifyUi() { for(Listener l:new ArrayList<>(listeners)) l.onUpdate(); }
    static void screen(boolean on) { awake=on; plan(); }
    static void visible(boolean on) { visible=on; if(on) awake=true; plan(); }
    static void overlay(boolean on) { showing=on; plan(); notifyUi(); }
    static void period(int seconds) {
        interval=seconds;
        if(error.isEmpty()) next=lastStart+seconds*1000L;
        plan(); notifyUi();
    }
    static void disconnect() {
        generation++;
        if(task!=null) task.cancel(true);
        main.removeCallbacks(poll);
        busy=false;
        name=number=time=error="";
        room=null;
        notifyUi();
    }
    static void connect(String input) {
        disconnect();
        final int id=generation;
        if(SystemClock.elapsedRealtime()<blockedUntil) {
            error="访问暂受限制，请稍后再试"; notifyUi(); return;
        }
        busy=true;
        notifyUi();
        task=worker.submit(() -> {
            try {
                String found=RoomLink.resolve(input);
                main.post(() -> {
                    if(generation!=id) return;
                    room=found; busy=false;
                    next=Math.max(0,lastStart+2000);
                    plan(); notifyUi();
                });
            } catch(IOException | RuntimeException ex) {
                final String msg = ex instanceof IOException && ex.getMessage()!=null
                        ? ex.getMessage() : "无法识别，请检查直播链接";
                main.post(() -> {
                    if(generation!=id) return;
                    busy=false; error=msg; notifyUi();
                });
            }
        });
    }
    static void refresh() {
        if(busy || room==null) return;
        if(SystemClock.elapsedRealtime()<blockedUntil) {
            error="访问暂受限制，请稍后再试"; notifyUi(); return;
        }
        next=lastStart+2000;
        plan();
    }
    private static boolean canRead() { return room!=null && awake && (visible || showing); }
    private static void plan() {
        main.removeCallbacks(poll);
        if(canRead() && !busy) main.postDelayed(poll,Math.max(0,Math.max(next,blockedUntil)-SystemClock.elapsedRealtime()));
    }
    private static void fetch() {
        if(!canRead() || busy) return;
        int id=generation;
        String rid=room;
        lastStart=SystemClock.elapsedRealtime();
        busy=true;
        notifyUi();
        task=worker.submit(() -> {
            try {
                CountParser.Result result=LivePage.fetch(rid);
                main.post(() -> done(id,result,result.error,false));
            } catch(LivePage.WaitRequired e) {
                main.post(() -> done(id,null,"访问受限，5 分钟后重试",true));
            } catch(IOException | RuntimeException e) {
                main.post(() -> done(id,null,"网络不可用，请重试",false));
            }
        });
    }
    private static void done(int id, CountParser.Result result, String message, boolean limited) {
        long now=SystemClock.elapsedRealtime();
        if(limited) blockedUntil=now+300000;
        if(id!=generation) return;
        busy=false;
        if(result!=null && result.ok()) {
            name=result.nickname;
            number=NumberFormat.getIntegerInstance(Locale.US).format(result.count);
            time=new SimpleDateFormat("HH:mm:ss",Locale.US).format(new Date());
            error="";
            next=Math.max(lastStart+interval*1000L, now+1000);
        } else {
            number=time="";
            error=message;
            next=now+Math.max(60, interval)*1000L;
        }
        notifyUi();
        plan();
    }
}
