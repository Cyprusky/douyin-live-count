using System;
using System.Web.Script.Serialization;

internal static class ParserTests
{
    // All fixtures are synthetic. Tests never contact a live room.
    const string Rid = "00123";
    const string Nick = "示例主播（测试）";
    const string Stats = @"{""is_hidden"":false,""display_short"":""10万+"",""display_long"":""10万+在线观众"",""display_value"":123456,""display_version"":1,""incremental"":false,""display_type"":1,""display_long_anchor"":""12.3万在线观众""}";
    static readonly JavaScriptSerializer Json = new JavaScriptSerializer();
    static int done;

    static string Data(string stats)
    {
        string tricky = "{\"roomStore\":{\"roomInfo\":{\"title\":\"\\\\}}]\"}}}" + new string('x', 30000);
        return "d:[\"$\",\"$L12\",null,{\"state\":{\"roomStore\":{\"roomInfo\":{\"room\":{" +
            "\"id_str\":\"test-session\",\"status\":2,\"title\":" + Json.Serialize(tricky) +
            ",\"user_count_str\":\"12w+\",\"stream_url\":" + Json.Serialize("{\"b\":\"{\\\"k\\\":3}\"}") +
            ",\"other\":{\"room_view_stats\":{\"display_value\":42}},\"room_view_stats\":" + stats +
            "},\"roomId\":\"test-session\",\"web_rid\":\"" + Rid +
            "\",\"anchor\":{\"id_str\":\"test-anchor\",\"nickname\":\"" + Nick + "\"}}}}}]\n";
    }
    static string Script(string s)
    {
        return "<script nonce=\"abc\" >self.__pace_f.push([1," + Json.Serialize(s) + "])</script>";
    }
    static void Check(string label,string page,long expected)
    {
        string name, reason; long count;
        bool ok = CountParser.TryParse(page,Rid,out count,out name,out reason);
        if (count != expected || ok != (expected > 0) || (ok ? name != Nick || reason != "" : name != "" || reason == ""))
            throw new Exception(label + " => " + ok + " / " + count + " / " + name + " / " + reason);
        done++;
    }
    public static void Main()
    {
        string data = Data(Stats);
        string wrong = data.Replace(Rid,"999").Replace("123456","234567");
        Check("normal",Script(data),123456);
        Check("blank and wrong then live", Script(@"{""roomStore"":{}}") + Script(wrong) + Script(data),123456);
        Check("split tokens",Script(data.Substring(0,34)) + Script(data.Substring(34,125)) + Script(data.Substring(159)),123456);
        Check("split JSON escaped",Script(data.Substring(0,201)) + Script(data.Substring(201)),123456);
        Check("other room",Script(wrong),0);
        Check("no matching object",Script(data.Replace("\"roomId\":\"test-session\"","\"roomId\":\"9256\"")),0);
        Check("escaped bogus", Script(Json.Serialize(data)),0);
        Check("fake html",data,0);
        Check("total",Script(Data(Stats.Replace("10万+在线观众","15万人看过"))),0);
        Check("type 3",Script(Data(Stats.Replace("type\":1","type\":3"))),0);
        Check("incremental",Script(Data(Stats.Replace("tal\":false","tal\":true"))),0);
        Check("hidden",Script(Data(Stats.Replace("den\":false","den\":true"))),0);
        Check("missing stats",Script(Data("null")),0);
        Check("rounded",Script(Data(Stats.Replace("123456","\"10万+\""))),0);
        Check("label conflict",Script(Data(Stats.Replace("123456","7654"))),0);
        Check("exact small",Script(Data(Stats.Replace("123456","7432").Replace("10万+","7432"))),7432);
        Check("numeric string",Script(Data(Stats.Replace("123456","\"120001\""))),120001);
        Check("large cumulative",Script(Data(Stats.Replace("123456","123456,\"total_user\":2000000"))),123456);
        Check("ended",Script(data.Replace("\"status\":2","\"status\":4")),0);
        Check("empty",null,0);
        Check("broken script",Script(data.Substring(0,500)),0);
        Check("bad escape", "<script>self.__pace_f.push([1,\"\\q\"])</script>",0);
        Console.WriteLine("OK: {0} parser cases",done);
        string[] good = {"https://www.douyin.com/follow/live/"+Rid+"?mock=value",
            "https://www.douyin.com/live/"+Rid, "https://live.douyin.com/"+Rid+"/"};
        var withUserInfo = new UriBuilder("https://live.douyin.com/"+Rid) { UserName="fixture" };
        string[] bad = {"https://live.douyin.com.example.org/"+Rid, withUserInfo.Uri.AbsoluteUri,
            "file:///example", "https://www.douyin.com/?live/"+Rid, "https://www.douyin.com/live/other",
            "https://www.douyin.com/video/"+Rid,"https://live.douyin.com/","https://live.douyin.com:8888/"+Rid,
            "https://www.douyin.com/live/"+Rid+"/more", "http://www.douyin.com/live/"+Rid, ""};
        foreach(string val in good) if(Room.ParseAddress(val)!=Rid) throw new Exception("Address should match: "+val);
        foreach(string val in bad) if(Room.ParseAddress(val)!=null) throw new Exception("Invalid address: "+val);
        Console.WriteLine("OK: {0} room address cases",good.Length+bad.Length);
    }
}
