using System;
using System.IO;
using System.Windows.Forms;
using Microsoft.Win32;

// Optional per-user startup. Opening the menu only queries the registry.
internal static class Startup
{
    const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    const string ValueName = "LiveCountWindow.Douyin.Startup";
    const string Marker = " --livecount-startup";

    static string Command()
    {
        return "\"" + Application.ExecutablePath + "\"" + Marker;
    }

    // Only manage entries written in this app's own format. The old path
    // can differ from the current one if the user moved the executable.
    static string ReadEntry(RegistryKey key)
    {
        if (key == null) return null;
        object raw = key.GetValue(ValueName, null, RegistryValueOptions.DoNotExpandEnvironmentNames);
        if (raw == null)
        {
            // Unsupported registry types may also read as null.
            foreach (string name in key.GetValueNames())
                if (String.Equals(name, ValueName, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException();
            return null;
        }
        string value = raw as string;
        if (value == null || key.GetValueKind(ValueName) != RegistryValueKind.String ||
            !value.StartsWith("\"", StringComparison.Ordinal) ||
            !value.EndsWith(".exe\"" + Marker, StringComparison.OrdinalIgnoreCase) ||
            value.IndexOf('"', 1) != value.Length - Marker.Length - 1 ||
            !Path.IsPathRooted(value.Substring(1, value.Length - Marker.Length - 2)))
            throw new InvalidOperationException();
        return value;
    }

    public static bool IsEnabled()
    {
        try
        {
            using (RegistryKey key = Registry.CurrentUser.OpenSubKey(RunKey, false))
                return String.Equals(ReadEntry(key), Command(), StringComparison.OrdinalIgnoreCase);
        }
        catch (Exception)
        {
            throw new InvalidOperationException("无法读取开机自启动设置。");
        }
    }

    public static void SetEnabled(bool value)
    {
        try
        {
            string command = Command();
            if (value && command.Length > 260) throw new InvalidOperationException();
            using (RegistryKey key = value ? Registry.CurrentUser.CreateSubKey(RunKey)
                                           : Registry.CurrentUser.OpenSubKey(RunKey, true))
            {
                if (key == null && value) throw new InvalidOperationException();
                string previous = ReadEntry(key);
                if (value)
                    key.SetValue(ValueName, command, RegistryValueKind.String);
                else if (previous != null)
                    key.DeleteValue(ValueName, false);
                if (!String.Equals(ReadEntry(key), value ? command : null, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException();
            }
        }
        catch (Exception)
        {
            throw new InvalidOperationException("无法修改开机自启动设置，请检查当前用户权限、启动项冲突或程序路径长度。");
        }
    }
}
