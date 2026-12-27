using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Text;
using System.Globalization;
using System.Net;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;
using Timer = System.Windows.Forms.Timer;

[assembly: AssemblyTitle("直播人数浮窗")]
[assembly: AssemblyDescription("显示抖音公开直播页标注的在线观众数")]
[assembly: AssemblyVersion("1.2.0.0")]

internal static class Program
{
    [STAThread]
    static void Main() {
        bool first;
        using (var gate = new Mutex(true, @"Local\DouyinLiveCountWindow.v1", out first)) {
            if (!first) {
                MessageBox.Show("浮窗已在运行。切回抖音直播间即可查看，在系统托盘可右键退出。","直播人数浮窗");
                return;
            }
            try { Native.SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch { }
            ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            using (var f = new Badge()) Application.Run();
            gate.ReleaseMutex();
        }
    }
}

internal sealed class Badge : Form
{
    readonly Timer tick = new Timer { Interval=140 };
    readonly ToolTip tip = new ToolTip { InitialDelay=300, ReshowDelay=200, AutoPopDelay=7000, ShowAlways=true };
    readonly ContextMenuStrip menu = new ContextMenuStrip();
    readonly ToolStripMenuItem current, refresh, delay, startup;
    readonly NotifyIcon tray;
    readonly Icon trayIcon;
    readonly Stopwatch clock = Stopwatch.StartNew();
    IntPtr host;
    string rid, name="", status="", lastTip="";
    long nextRead, lastFound, nextFetch, lastStart=-30000, blockedUntil;
    bool manualPending, trayReading;
    int interval=30, revision, errors;
    bool searching, fetching, dragging, quitting, hovered, moved, overClose, notified;
    bool active;
    Reading data;
    Reading recent;
    double scale=1;
    const int GlyphWidth = 204, GlyphHeight = 34;
    Point mouseStart, windowStart;
    double customX=-1, customY=-1;
    const int HoldMs = 4500;

    protected override bool ShowWithoutActivation { get { return true; } }
    protected override CreateParams CreateParams {
        get { var p=base.CreateParams; p.ExStyle |= 0x08000000; return p; } // WS_EX_NOACTIVATE
    }
    [DllImport("user32.dll")] static extern bool DestroyIcon(IntPtr handle);
    static Color Hex(string s) { return ColorTranslator.FromHtml("#"+s); }
    static GraphicsPath Round(float x,float y,float w,float h,float radius) {
        GraphicsPath path=new GraphicsPath();
        float d=2*radius;
        path.AddArc(x,y,d,d,180,90); path.AddArc(x+w-d,y,d,d,270,90);
        path.AddArc(x+w-d,y+h-d,d,d,0,90); path.AddArc(x,y+h-d,d,d,90,90); path.CloseFigure();
        return path;
    }
    internal static Icon CreateIcon() {
        using(var b=new Bitmap(32,32))
        using(var g=Graphics.FromImage(b)) {
            g.SmoothingMode=SmoothingMode.AntiAlias;
            using(var r=Round(0,0,32,32,8)) using(var bg=new SolidBrush(Hex("20232C"))) g.FillPath(bg,r);
            using(var p=new Pen(Hex("55E9C0"),4)) {
                p.StartCap=p.EndCap=LineCap.Round;
                g.DrawLine(p,9,14,9,21); g.DrawLine(p,16,8,16,24); g.DrawLine(p,23,11,23,18);
            }
            IntPtr h=b.GetHicon();
            try { using(var src=Icon.FromHandle(h)) return (Icon)src.Clone(); }
            finally { DestroyIcon(h); }
        }
    }
    internal Badge() {
        Text="直播人数浮窗";
        AutoScaleMode=AutoScaleMode.None;
        DoubleBuffered=true;
        FormBorderStyle=FormBorderStyle.None;
        ShowInTaskbar=false;
        StartPosition=FormStartPosition.Manual;
        TopMost=true;
        BackColor=Hex("1B1D27");
        trayIcon=CreateIcon();
        Icon=trayIcon;
        var unused=Handle;
        current=new ToolStripMenuItem("等待抖音直播间") { Enabled=false };
        menu.Items.Add(current);
        menu.Items.Add(new ToolStripSeparator());
        refresh=new ToolStripMenuItem("刷新人数",null,(s,e)=>RefreshCount());
        menu.Items.Add(refresh);
        delay=new ToolStripMenuItem("刷新间隔");
        foreach (int n in new int[] { 5, 20, 30, 60, 120 }) {
            var item=new ToolStripMenuItem(n+" 秒") { Tag=n };
            item.Click+=delegate(object sender, EventArgs e) {
                interval=(int)((ToolStripMenuItem)sender).Tag;
                if (errors==0 && !manualPending) nextFetch=lastStart+interval*1000L;
                UpdateInfo();
            };
            delay.DropDownItems.Add(item);
        }
        menu.Items.Add(delay);
        menu.Items.Add("恢复默认位置",null,(s,e)=>{ customX=customY=-1; Place(); });
        startup=new ToolStripMenuItem("开机自启动",null,(s,e)=>ToggleStartup());
        menu.Items.Add(startup);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("退出浮窗",null,(s,e)=>Quit());
        menu.Opening+=delegate {
            current.Text=String.IsNullOrEmpty(rid) ? "等待抖音直播间" : LabelText().Replace("&","&&");
            UpdateRefreshMenu();
            try {
                startup.Checked=Startup.IsEnabled();
                startup.Text="开机自启动";
                startup.Enabled=true;
            } catch {
                startup.Checked=false;
                startup.Text="开机自启动（无法读取）";
                startup.Enabled=false;
            }
            foreach (ToolStripMenuItem item in delay.DropDownItems) item.Checked=((int)item.Tag==interval);
        };
        ContextMenuStrip=menu;
        tray=new NotifyIcon { Icon=trayIcon, Text=Text, ContextMenuStrip=menu, Visible=true };
        tray.MouseClick+=delegate(object sender,MouseEventArgs e) {
            if(e.Button==MouseButtons.Left) menu.Show(Cursor.Position);
        };
        tick.Tick+=Tick;
        tick.Start();
        FormClosed+=delegate { Quit(); };
    }
    void ToggleStartup() {
        try {
            bool enable=!Startup.IsEnabled();
            Startup.SetEnabled(enable);
            startup.Checked=Startup.IsEnabled();
            if(startup.Checked!=enable) throw new InvalidOperationException();
        } catch {
            tray.ShowBalloonTip(3500,"直播人数浮窗","无法更改开机自启动，请检查当前用户的启动项设置。",ToolTipIcon.Warning);
        }
    }
    void UpdateRefreshMenu() {
        long remaining=blockedUntil-clock.ElapsedMilliseconds;
        string reason=null;
        if(remaining>0) reason="请等 "+((remaining+999)/1000)+" 秒";
        else if(fetching || trayReading) reason="读取中";
        else if(manualPending) reason="已安排";
        refresh.Text=reason==null ? "刷新人数" : "刷新人数（"+reason+"）";
        refresh.Enabled=reason==null;
    }
    void Quit() {
        if(quitting) return;
        quitting=true;
        tick.Stop(); tray.Visible=false; Hide();
        Application.ExitThread();
    }
    protected override void Dispose(bool disposing) {
        if(disposing) {
            tick.Dispose(); if(tray!=null) tray.Dispose();
            tip.Dispose(); menu.Dispose(); if(trayIcon!=null) trayIcon.Dispose();
        }
        base.Dispose(disposing);
    }
    void Dispatch(Action task) {
        try { if(!quitting && !IsDisposed) BeginInvoke(task); }
        catch(InvalidOperationException) { }
    }
    void ResetRoom() {
        revision++; rid=null; name=""; data=null; status=""; errors=0; nextFetch=0;
        lastFound=0; manualPending=false; Hide(); UpdateInfo();
    }
    void Tick(object sender,EventArgs args) {
        long ms=clock.ElapsedMilliseconds;
        if(quitting || dragging) return;
        if(menu.Visible) { UpdateRefreshMenu(); return; }
        IntPtr front=Native.GetForegroundWindow();
        bool same=front==host && front!=IntPtr.Zero && Native.Visible(host);
        if(!same && front!=Handle) {
            if(ms>=nextRead || active) {
                if(Native.Visible(front) && Native.IsDouyin(front)) {
                    if(host!=front) { ResetRoom(); host=front; }
                    same=true;
                }
            }
        }
        if(!same && front!=Handle) {
            if(active) { active=false; ResetRoom(); }
            if(ms>=nextRead) nextRead=ms+460;
            if(!notified && ms>1700) {
                notified=true;
                tray.ShowBalloonTip(2800,"直播人数浮窗已启动","切回抖音桌面版的直播间即可查看。右键托盘图标可退出。",ToolTipIcon.Info);
            }
            return;
        }
        notified=true;
        if(!active) { active=true; nextRead=0; }
        // Check the deadline independently of the slower room discovery loop.
        // If a room check is due or in flight, its callback verifies the room first.
        if(!searching && ms<nextRead && lastFound>0 && ms-lastFound<=HoldMs &&
           rid!=null && !fetching && ms>=nextFetch && Native.Visible(host)) StartFetch();
        if(ms>=nextRead && !searching) {
            searching=true; nextRead=ms+1600;
            IntPtr window=host; int gen=revision;
            ThreadPool.QueueUserWorkItem(delegate {
                Room r=null;
                try { r=Room.Read(window); } catch { }
                Dispatch(delegate {
                    searching=false;
                    if(!active || window!=host || gen!=revision) return;
                    if(r==null || r.Rid==null) {
                        if(r!=null && r.InLive) {
                            if(rid!=null) ResetRoom();
                            status="暂未识别房间"; lastFound=clock.ElapsedMilliseconds;
                            UpdateInfo();
                        } else if(rid!=null || Visible) ResetRoom();
                        return;
                    }
                    if(rid!=r.Rid || (name!="" && r.Name!="" && name!=r.Name)) {
                        ResetRoom(); rid=r.Rid; name=r.Name; status="正在读取…";
                        if (recent!=null && recent.Rid==rid && (name=="" || name==recent.Nickname)
                            && (DateTime.Now-recent.At).TotalSeconds<interval && (DateTime.Now-recent.At).TotalSeconds>=0) {
                            data=recent; status="";
                            nextFetch=clock.ElapsedMilliseconds+(long)((interval-(DateTime.Now-recent.At).TotalSeconds)*1000);
                        }
                        UpdateInfo();
                    }
                    lastFound=clock.ElapsedMilliseconds;
                    if(lastFound>=nextFetch && !fetching) StartFetch();
                });
            });
        }
        if(ms-lastFound>HoldMs || lastFound==0 || !Native.Visible(host)) {
            if(Visible) Hide();
            return;
        }
        if(data!=null && (DateTime.Now-data.At).TotalSeconds>interval+17) {
            data=null; status="等待新数据"; UpdateInfo();
        }
        Place();
        if(!Visible && !quitting) Show();
    }
    void StartFetch() {
        if(rid==null || fetching || trayReading || !active || quitting) return;
        long ms=clock.ElapsedMilliseconds;
        // Manual requests bypass the automatic cadence. Merge closely spaced clicks.
        int minGapMs=manualPending ? 2000 : (interval==5 ? 5000 : 8000);
        long earliest=Math.Max(lastStart+minGapMs,blockedUntil);
        if(ms<earliest) {
            nextFetch=earliest;
            if(ms<blockedUntil && data==null && status!="稍后重试") { status="稍后重试"; UpdateInfo(); }
            return;
        }
        manualPending=false;
        fetching=true;
        lastStart=ms;
        int gen=revision;
        string id=rid;
        ThreadPool.QueueUserWorkItem(delegate {
            var snapshot=Reading.Fetch(id);
            Dispatch(delegate {
                fetching=false;
                bool limited=snapshot.Error=="请求较频繁" || snapshot.Error=="页面暂不可用";
                if(limited) blockedUntil=clock.ElapsedMilliseconds+300000;
                if(gen!=revision || rid!=id || !active) return;
                bool mismatch=name.Length>0 && !String.IsNullOrEmpty(snapshot.Nickname) &&
                    !String.Equals(name,snapshot.Nickname,StringComparison.Ordinal);
                if(snapshot.Ok && !mismatch) {
                    data=recent=snapshot; errors=0; status="";
                    nextFetch=lastStart+interval*1000L;
                } else {
                    data=recent=null;
                    status=mismatch ? "房间信息不符" : snapshot.Error;
                    errors++;
                    int retry=limited ? 300 : Math.Min(300,60*errors);
                    nextFetch=clock.ElapsedMilliseconds+Math.Max(interval,retry)*1000L;
                }
                UpdateInfo();
            });
        });
    }
    void RefreshCount() {
        long ms=clock.ElapsedMilliseconds;
        if(fetching || trayReading || manualPending || ms<blockedUntil) return;
        if(!active || rid==null || Native.GetForegroundWindow()!=host) {
            RefreshFromTray();
            return;
        }
        manualPending=true;
        nextFetch=Math.Max(ms,lastStart+2000);
        nextRead=0;
        if(data==null) {status="正在读取…"; UpdateInfo();}
    }
    // Opening the notification area can move focus off the live room.
    // A manual action is allowed to re-check one visible Douyin window once.
    void RefreshFromTray() {
        trayReading=true;
        var preferred=host;
        int wait=(int)Math.Max(0,lastStart+2000-clock.ElapsedMilliseconds);
        ThreadPool.QueueUserWorkItem(delegate {
            if(wait>0) Thread.Sleep(wait);
            Room r=null;
            try { r=Room.Read(Native.VisibleDouyin(preferred)); } catch { }
            Dispatch(delegate {
                if(r==null || r.Rid==null || (active && rid!=null && rid!=r.Rid)) {
                    trayReading=false;
                    tray.ShowBalloonTip(3000,Text,"请打开抖音直播间，保持窗口可见后重试。",ToolTipIcon.Info);
                    return;
                }
                lastStart=clock.ElapsedMilliseconds;
                ThreadPool.QueueUserWorkItem(delegate {
                    var snapshot=Reading.Fetch(r.Rid);
                    Dispatch(delegate {
                        trayReading=false;
                        bool limited=snapshot.Error=="请求较频繁" || snapshot.Error=="页面暂不可用";
                        if(limited) blockedUntil=clock.ElapsedMilliseconds+300000;
                        bool matches=r.Name=="" || String.IsNullOrEmpty(snapshot.Nickname) || r.Name==snapshot.Nickname;
                        bool ok=snapshot.Ok && matches;
                        if(ok) recent=snapshot;
                        string message=ok ? snapshot.Number.ToString("N0",CultureInfo.InvariantCulture)+" 在线  ·  "+snapshot.At.ToString("HH:mm:ss")
                                          : (matches ? snapshot.Error : "房间信息不符");
                        if(active && rid==r.Rid && (name=="" || name==r.Name)) {
                            data=ok ? snapshot : null;
                            errors=ok ? 0 : errors+1;
                            status=ok ? "" : message;
                            nextFetch=ok ? lastStart+interval*1000L : Math.Max(blockedUntil,clock.ElapsedMilliseconds+60000);
                            UpdateInfo();
                        } else if(!active || rid==null) {
                            tray.ShowBalloonTip(3000,Text,message,ok ? ToolTipIcon.Info : ToolTipIcon.Warning);
                        }
                    });
                });
            });
        });
    }
    string NumberText() { return data==null ? "" : data.Number.ToString("N0",CultureInfo.InvariantCulture); }
    string LabelText() {
        string label=(data!=null && data.Nickname!="") ? data.Nickname : name;
        if(label=="") label="抖音直播";
        return label+"  ·  "+(data!=null ? NumberText()+" 在线" : status);
    }
    void UpdateInfo() {
        string text=LabelText();
        string summary=rid==null ? "直播人数浮窗 · 等待直播间" : text;
        tray.Text=summary.Length>60 ? summary.Substring(0,60) : summary;
        string detail=text+"\n"+(data!=null ? "公开页采样于 "+data.At.ToString("HH:mm:ss")+"  ·  每 "+interval+" 秒更新" : "只显示已确认的在线观众数")+
            "\n拖动可移位，右键可设置或退出";
        if(lastTip!=detail) { tip.SetToolTip(this,detail); lastTip=detail; }
        AccessibleName=text;
        Invalidate();
    }
    int Px(double n) { return (int)Math.Round(n*scale); }
    void Place() {
        Native.Rect r;
        if(!Native.GetWindowRect(host,out r)) return;
        uint dpi=Native.GetDpiForWindow(host);
        scale=dpi>0 ? Math.Max(1,dpi/96.0) : 1;
        int w=Px(GlyphWidth),h=Px(GlyphHeight);
        if(Width!=w || Height!=h || Region==null) {
            Size=new Size(w,h);
            using(var path=Round(0,0,w,h,Px(11))) {
                var old=Region; Region=new Region(path); if(old!=null)old.Dispose();
            }
        }
        int dx=r.Right-r.Left-w, dy=r.Bottom-r.Top-h;
        int x=customX>=0 ? r.Left+(int)Math.Round(customX*dx) : r.Right-Px(34)-w;
        int y=customY>=0 ? r.Top+(int)Math.Round(customY*dy) : r.Top+Px(72);
        var bounds=Screen.FromHandle(host).Bounds;
        x=Math.Max(bounds.Left,Math.Min(bounds.Right-w,x));
        y=Math.Max(bounds.Top,Math.Min(bounds.Bottom-h,y));
        if(x!=Left || y!=Top) Location=new Point(x,y);
    }
    protected override void OnMouseDown(MouseEventArgs e) {
        if(e.Button!=MouseButtons.Left) return;
        if(e.X>=Width-Px(25)) { Quit(); return; }
        mouseStart=Cursor.Position; windowStart=Location;
        Capture=true; dragging=true; moved=false;
    }
    protected override void OnMouseMove(MouseEventArgs e) {
        bool c=e.X>=Width-Px(25);
        if(c!=overClose) { overClose=c; Invalidate(); }
        Cursor=c?Cursors.Hand:Cursors.SizeAll;
        if(!dragging) return;
        Point p=Cursor.Position;
        int dx=p.X-mouseStart.X,dy=p.Y-mouseStart.Y;
        if(!moved && Math.Abs(dx)+Math.Abs(dy)<Px(4))return;
        moved=true;
        Native.Rect r;
        if(!Native.GetWindowRect(host,out r))return;
        int w=Math.Max(1,r.Right-r.Left-Width), h=Math.Max(1,r.Bottom-r.Top-Height);
        customX=Math.Max(0,Math.Min(1,(double)(windowStart.X+dx-r.Left)/w));
        customY=Math.Max(0,Math.Min(1,(double)(windowStart.Y+dy-r.Top)/h));
        Place();
    }
    protected override void OnMouseUp(MouseEventArgs e) {
        if(e.Button==MouseButtons.Left && dragging) {
            dragging=false; Capture=false;
            if(!moved) RefreshCount();
        }
    }
    protected override void OnMouseCaptureChanged(EventArgs e) { if(!Capture)dragging=false; }
    protected override void OnMouseEnter(EventArgs e) { hovered=true; Invalidate(); }
    protected override void OnMouseLeave(EventArgs e) { hovered=false; overClose=false; Invalidate(); }
    void WriteText(Graphics g,string value,string family,float size,FontStyle style,string color,float x,float w) {
        using(var f=new Font(family,size,style,GraphicsUnit.Pixel))
        using(var brush=new SolidBrush(Hex(color)))
        using(var fmt=new StringFormat(StringFormat.GenericTypographic)) {
            fmt.Alignment=StringAlignment.Center; fmt.LineAlignment=StringAlignment.Center;
            fmt.FormatFlags |= StringFormatFlags.NoWrap; fmt.Trimming=StringTrimming.EllipsisCharacter;
            g.DrawString(value,f,brush,new RectangleF(x,-0.5f,w,GlyphHeight),fmt);
        }
    }
    protected override void OnPaint(PaintEventArgs e) {
        var g=e.Graphics;
        g.ScaleTransform((float)scale,(float)scale);
        g.SmoothingMode=SmoothingMode.AntiAlias;
        g.TextRenderingHint=TextRenderingHint.AntiAliasGridFit;
        g.Clear(BackColor);
        using(var path=Round(0.5f,0.5f,GlyphWidth-1,GlyphHeight-1,10.5f))
        using(var edge=new Pen(Hex(hovered?"5A6478":"404352"),1f))g.DrawPath(edge,path);
        using(var p=new Pen(Hex(data!=null?"51E6BD":(errors>0?"F0B167":"8C93A6")),2.6f)) {
            p.StartCap=p.EndCap=LineCap.Round;
            g.DrawLine(p,12,16,12,20); g.DrawLine(p,16,11,16,23); g.DrawLine(p,20,14,20,20);
        }
        if(data!=null) {
            string num=NumberText();
            WriteText(g,num,"Segoe UI",num.Length<=7?19.5f:(num.Length<=9?17:14),FontStyle.Bold,"F5F7FF",24,84);
            using(var p=new Pen(Hex("414452"),1))g.DrawLine(p,110,11,110,23);
            WriteText(g,data.At.ToString("HH:mm:ss"),"Segoe UI",13f,FontStyle.Regular,"B4BBCC",113,64);
        } else {
            WriteText(g,status,"Microsoft YaHei UI",13,FontStyle.Regular,"D9DDED",24,151);
        }
        using(var p=new Pen(Hex(overClose?"FFFFFF":"9297AB"),1.4f)) {
            p.StartCap=p.EndCap=LineCap.Round;
            g.DrawLine(p,185,13,193,21); g.DrawLine(p,193,13,185,21);
        }
    }
}
