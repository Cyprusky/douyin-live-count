using System;
using System.IO;
using System.Diagnostics;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Windows.Automation;
using System.Runtime.InteropServices;

// No remote debugging, browser profile or session access. Read only the
// visible document's standard Windows accessibility properties.
internal sealed class Room
{
    public IntPtr Window;
    public string Rid;
    public string Name;
    public bool InLive;

    public static string ParseAddress(string value)
    {
        Uri address;
        if (String.IsNullOrEmpty(value) || !Uri.TryCreate(value, UriKind.Absolute, out address) ||
            address.Scheme != "https" || !address.IsDefaultPort || address.UserInfo.Length != 0) return null;
        string path = address.AbsolutePath;
        Match m;
        if (address.Host == "live.douyin.com")
            m = Regex.Match(path, @"^/([0-9]{1,20})/?$");
        else if (address.Host == "www.douyin.com" || address.Host == "douyin.com")
            m = Regex.Match(path, @"^/(?:[a-zA-Z0-9_-]+/)*live/([0-9]{1,20})/?$");
        else return null;
        return m.Success ? m.Groups[1].Value : null;
    }

    public static string SafeLabel(string s)
    {
        if (String.IsNullOrWhiteSpace(s)) return "";
        string name = Regex.Replace(s, @"[\p{Cc}\p{Cf}]", "").Trim();
        if (name.Length > 32) name = name.Substring(0,31) + "…";
        return name;
    }

    public static Room Read(IntPtr h)
    {
        var result = new Room { Window=h, Name="" };
        if (h == IntPtr.Zero || !Native.Visible(h) || !Native.IsDouyin(h)) return result;
        AutomationElement main = AutomationElement.FromHandle(h);
        if (main == null) return result;
        var filter = new AndCondition(
            new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Document),
            new NotCondition(new PropertyCondition(AutomationElement.NameProperty, "")),
            new PropertyCondition(AutomationElement.IsOffscreenProperty, false));
        AutomationElement doc = main.FindFirst(TreeScope.Descendants, filter);
        if (doc == null || doc.Current.IsOffscreen) return result;
        string title = doc.Current.Name ?? "";
        result.InLive = title.Contains("的抖音直播间") || title.Contains(" - 抖音直播");
        string url = doc.GetCurrentPropertyValue(ValuePattern.ValueProperty, true) as string;
        if (String.IsNullOrEmpty(url)) {
            var legacy = AutomationProperty.LookupById(30093); // UIA_LegacyIAccessibleValuePropertyId
            if (legacy != null) url = doc.GetCurrentPropertyValue(legacy, true) as string;
        }
        result.Rid = ParseAddress(url);
        if (result.Rid != null) result.InLive = true;
        int split = title.IndexOf("的抖音直播间", StringComparison.Ordinal);
        if (split > 0) result.Name = SafeLabel(title.Substring(0, split));
        return result;
    }
}

internal static class Native
{
    [StructLayout(LayoutKind.Sequential)]
    public struct Rect { public int Left, Top, Right, Bottom; }
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out Rect rect);
    [DllImport("user32.dll")] public static extern uint GetDpiForWindow(IntPtr h);
    [DllImport("user32.dll")] public static extern bool SetProcessDpiAwarenessContext(IntPtr context);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    public static bool Visible(IntPtr h) { return h != IntPtr.Zero && IsWindowVisible(h) && !IsIconic(h); }
    public static bool IsDouyin(IntPtr h)
    {
        uint pid;
        GetWindowThreadProcessId(h, out pid);
        if(pid==0) return false;
        try { using (Process p = Process.GetProcessById((int)pid)) return String.Equals(p.ProcessName, "douyin", StringComparison.OrdinalIgnoreCase); }
        catch { return false; }
    }
    public static IntPtr VisibleDouyin(IntPtr preferred)
    {
        IntPtr front=GetForegroundWindow();
        if(Visible(front) && IsDouyin(front)) return front;
        if(Visible(preferred) && IsDouyin(preferred)) return preferred;
        IntPtr result=IntPtr.Zero;
        foreach(Process p in Process.GetProcessesByName("douyin"))
        using(p) {
            try {
                IntPtr w=p.MainWindowHandle;
                if(result==IntPtr.Zero && Visible(w)) result=w;
            } catch (InvalidOperationException) { }
        }
        return result;
    }
}

internal sealed class Reading
{
    public string Rid, Nickname, Error;
    public long Number;
    public DateTime At = DateTime.Now;
    public bool Ok { get { return String.IsNullOrEmpty(Error) && Number > 0; } }

    public static Reading Fetch(string rid)
    {
        var page = new Reading { Rid=rid };
        if (rid == null || !Regex.IsMatch(rid, @"\A[0-9]{1,20}\z")) { page.Error = "无法识别房间"; return page; }
        try {
            var req = (HttpWebRequest)WebRequest.Create("https://live.douyin.com/" + rid);
            req.CookieContainer = null;
            req.AllowAutoRedirect = false;
            req.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;
            req.UserAgent = "LiveCountWindow/1.0 (Windows)";
            req.UseDefaultCredentials = false;
            req.Timeout = 9000; req.ReadWriteTimeout = 7000;
            req.CachePolicy = new System.Net.Cache.RequestCachePolicy(System.Net.Cache.RequestCacheLevel.NoCacheNoStore);
            using (var response = (HttpWebResponse)req.GetResponse()) {
                if (response.StatusCode != HttpStatusCode.OK) { page.Error = "暂时无法读取"; return page; }
                using (var sr = new StreamReader(response.GetResponseStream(), Encoding.UTF8)) {
                    StringBuilder html = new StringBuilder(1024*512);
                    char[] buf = new char[32768];
                    int n;
                    Stopwatch clock = Stopwatch.StartNew();
                    while ((n = sr.Read(buf,0,buf.Length)) > 0) {
                        if (html.Length + n > 6000000 || clock.ElapsedMilliseconds > 10000) { page.Error = "页面读取超限"; return page; }
                        html.Append(buf,0,n);
                    }
                    page.At = DateTime.Now;
                    if (!CountParser.TryParse(html.ToString(),rid,out page.Number,out page.Nickname,out page.Error)) {
                        if (String.IsNullOrWhiteSpace(page.Error)) page.Error="暂无在线数据";
                    }
                    page.Nickname = Room.SafeLabel(page.Nickname);
                }
            }
        } catch (WebException ex) {
            using(var res = ex.Response as HttpWebResponse) {
                if(res!=null && (int)res.StatusCode == 429) page.Error = "请求较频繁";
                else if(res!=null && (int)res.StatusCode == 403) page.Error = "页面暂不可用";
                else page.Error = "网络暂不可用";
            }
        } catch { page.Error = "读取失败"; }
        return page;
    }
}
