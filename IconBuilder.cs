using System.IO;
class IconBuilder {
    static void Main() {
        using (var icon=Badge.CreateIcon())
        using (var file=File.Create("LiveCount.ico")) icon.Save(file);
    }
}
