package org.livecount.overlay;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** An explicit, user-started overlay. All UI and monitor callbacks run on the main thread. */
public final class OverlayService extends Service implements Monitor.Listener {
    private static final String CHANNEL = "live_count";
    private static final String STOP = "org.livecount.overlay.STOP";
    private static final int NOTIFICATION = 20;
    private static final int MINT = 0xFF54E3BB;
    private static final int MUTED = 0xFFB3BDCC;
    private static final int AMBER = 0xFFFFC778;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Context ui;
    private WindowManager windows;
    private WindowManager.LayoutParams params;
    private LinearLayout panel;
    private TextView number, state, nickname, time;
    private Bars bars;
    private int maximumSp;
    private boolean registered, active, unlocked, closing;

    private final Runnable recheck = () -> updateScreen(isUnlocked());
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            main.removeCallbacks(recheck);
            boolean off = Intent.ACTION_SCREEN_OFF.equals(intent.getAction());
            updateScreen(!off && isUnlocked());
            // Some devices deliver USER_PRESENT before Keyguard finishes dismissing.
            if (!off && !closing) main.postDelayed(recheck, 450);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        if (!allowed()) { finishOverlay(); return; }
        try {
            Notification notification = notification();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION, notification);
            }
            ui = this;
            if (Build.VERSION.SDK_INT >= 30) {
                Display display = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
                if (display != null) {
                    ui = createDisplayContext(display).createWindowContext(
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
                }
            }
            windows = ui.getSystemService(WindowManager.class);
            createPanel();
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(screen, filter);
            registered = true;
            unlocked = isUnlocked();
            panel.setVisibility(unlocked ? View.VISIBLE : View.GONE);
            windows.addView(panel, params);
            active = true;
            Monitor.screen(unlocked);
            Monitor.add(this);
            Monitor.overlay(true);
            onUpdate();
        } catch (RuntimeException unavailable) {
            // Permission can be revoked between the settings check and addView.
            Toast.makeText(this, "无法开启浮窗，请检查悬浮窗权限", Toast.LENGTH_SHORT).show();
            finishOverlay();
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!active || intent == null || STOP.equals(intent.getAction()) || !allowed()) finishOverlay();
        else updateScreen(isUnlocked());
        return START_NOT_STICKY;
    }

    private boolean allowed() {
        return !TextUtils.isEmpty(Monitor.room) && Settings.canDrawOverlays(this);
    }

    private Notification notification() {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "直播人数浮窗",
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 1,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 2,
                new Intent(this, OverlayService.class).setAction(STOP), flags);
        // Do not put a room ID, host name or viewer data on the lock screen.
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("直播人数浮窗")
                .setContentText("点此返回控制页，锁屏时暂停更新")
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true).setShowWhen(false)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat),
                        "停止浮窗", stop).build())
                .build();
    }

    private boolean isUnlocked() {
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        return getSystemService(PowerManager.class).isInteractive()
                && !lock.isKeyguardLocked() && !lock.isDeviceLocked();
    }

    private void updateScreen(boolean visible) {
        if (!active || closing) return;
        if (!allowed()) { finishOverlay(); return; }
        if (unlocked != visible) {
            unlocked = visible;
            panel.setVisibility(visible ? View.VISIBLE : View.GONE);
            Monitor.screen(visible);
        }
        if (visible) onUpdate();
    }

    @Override public void onUpdate() {
        if (!active || closing) return;
        if (!allowed()) { finishOverlay(); return; }
        if (!unlocked) return;
        if (!isUnlocked()) { updateScreen(false); return; }
        boolean failed = !TextUtils.isEmpty(Monitor.error);
        boolean hasCount = !failed && !TextUtils.isEmpty(Monitor.number);
        bars.setColor(failed ? AMBER : hasCount ? MINT : MUTED);
        int maximum = hasCount ? 20 : 13;
        if (maximumSp != maximum) {
            maximumSp = maximum;
            number.setAutoSizeTextTypeUniformWithConfiguration(11, maximum, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        number.setTextColor(failed ? AMBER : Color.WHITE);
        number.setText(hasCount ? Monitor.number : failed ? Monitor.error : "正在读取…");
        state.setText(Monitor.busy ? "更新中" : "在线");
        state.setTextColor(Monitor.busy ? MUTED : MINT);
        state.setVisibility(hasCount ? View.VISIBLE : View.GONE);
        nickname.setText(TextUtils.isEmpty(Monitor.name) ? "直播间" : Monitor.name);
        time.setText(hasCount ? Monitor.time : "点按重试");
        time.setVisibility(hasCount || (failed && !Monitor.busy) ? View.VISIBLE : View.GONE);
    }

    private int dp(int value) {
        return Math.round(value * ui.getResources().getDisplayMetrics().density);
    }

    private TextView label(int sp, int color) {
        TextView t = new TextView(ui);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(ui);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        return line;
    }

    private static LinearLayout.LayoutParams flex() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private void createPanel() {
        panel = row();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1C212B);
        bg.setCornerRadius(dp(16));
        bg.setStroke(Math.max(1, dp(1)), 0xFF394350);
        panel.setBackground(bg);
        panel.setMinimumHeight(dp(58));
        LinearLayout body = row();
        body.setPadding(dp(12), dp(6), 0, dp(6));
        body.setMinimumHeight(dp(56));
        bars = new Bars(ui);
        body.addView(bars, dp(16), dp(24));
        LinearLayout stack = new LinearLayout(ui);
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.setPadding(dp(9), 0, 0, 0);
        LinearLayout upper = row();
        number = label(20, Color.WHITE);
        number.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        number.setHorizontallyScrolling(false);
        state = label(11, MINT);
        state.setPadding(dp(5), 0, 0, 0);
        upper.addView(number, flex());
        upper.addView(state);
        LinearLayout lower = row();
        lower.setPadding(0, dp(2), 0, 0);
        nickname = label(11, MUTED);
        time = label(11, MUTED);
        time.setPadding(dp(5), 0, 0, 0);
        lower.addView(nickname, flex());
        lower.addView(time);
        stack.addView(upper);
        stack.addView(lower);
        body.addView(stack, flex());
        body.setOnClickListener(v -> { if (isUnlocked()) Monitor.refresh(); });
        body.setOnTouchListener(new Drag());
        panel.addView(body, flex());
        TextView close = label(23, MUTED);
        close.setText("×");
        close.setContentDescription("停止浮窗");
        close.setGravity(Gravity.CENTER);
        close.setOnClickListener(v -> finishOverlay());
        panel.addView(close, dp(46), dp(54));

        params = new WindowManager.LayoutParams(dp(225), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        Point size = screenSize();
        params.width = Math.min(params.width, size.x);
        params.x = Math.max(0, size.x - params.width - dp(12));
        params.y = Math.min(dp(78), Math.max(0, size.y - dp(58)));
    }

    @SuppressWarnings("deprecation")
    private Point screenSize() {
        if (Build.VERSION.SDK_INT >= 30) {
            Rect r = windows.getCurrentWindowMetrics().getBounds();
            return new Point(r.width(), r.height());
        }
        Point p = new Point();
        windows.getDefaultDisplay().getSize(p);
        return p;
    }

    private void move(int x, int y) {
        if (!active || closing || !panel.isAttachedToWindow()) return;
        Point size = screenSize();
        params.width = Math.min(dp(225), size.x);
        params.x = Math.max(0, Math.min(x, size.x - params.width));
        params.y = Math.max(0, Math.min(y, size.y - Math.max(dp(58), panel.getHeight())));
        try { windows.updateViewLayout(panel, params); }
        catch (RuntimeException lostWindow) { finishOverlay(); }
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (active && !closing) move(params.x, params.y);
    }

    private final class Drag implements View.OnTouchListener {
        final int slop = ViewConfiguration.get(ui).getScaledTouchSlop();
        float downX, downY;
        int originX, originY;
        boolean moved;

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    originX = params.x;
                    originY = params.y;
                    moved = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    int dx = Math.round(event.getRawX() - downX);
                    int dy = Math.round(event.getRawY() - downY);
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) moved = true;
                    if (moved) move(originX + dx, originY + dy);
                    break;
                case MotionEvent.ACTION_UP:
                    if (!moved) view.performClick();
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    moved = true;
                    break;
                default: break;
            }
            return true;
        }
    }

    private static final class Bars extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Bars(Context context) {
            super(context);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(MINT);
        }
        void setColor(int color) {
            if (paint.getColor() != color) { paint.setColor(color); invalidate(); }
        }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            paint.setStrokeWidth(w * 0.16f);
            canvas.drawLine(w * .16f, h * .39f, w * .16f, h * .65f, paint);
            canvas.drawLine(w * .50f, h * .15f, w * .50f, h * .85f, paint);
            canvas.drawLine(w * .84f, h * .28f, w * .84f, h * .59f, paint);
        }
    }

    private void finishOverlay() {
        closing = true;
        stopSelf();
    }

    @Override public void onDestroy() {
        closing = true;
        main.removeCallbacks(recheck);
        if (registered) unregisterReceiver(screen);
        if (active) {
            Monitor.remove(this);
            Monitor.overlay(false);
            try { windows.removeViewImmediate(panel); }
            catch (IllegalArgumentException alreadyRemoved) { /* Window was revoked. */ }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
