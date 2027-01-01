// vehicle-editor.exe: the editor's HTML carried inside one file and opened in an Edge app window.
// Build from this folder, and again after changing the HTML:
//   C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe /nologo /target:winexe /out:vehicle-editor.exe /resource:vehicle-editor.html,editor /r:System.Windows.Forms.dll vehicle-editor-exe.cs
using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Windows.Forms;

static class Program
{
    static void Main()
    {
        try
        {
            string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "AshVehicles");
            Directory.CreateDirectory(dir);
            string page = Path.Combine(dir, "vehicle-editor.html");
            using (Stream from = Assembly.GetExecutingAssembly().GetManifestResourceStream("editor"))
            using (FileStream to = File.Create(page))
                from.CopyTo(to);
            Process.Start("msedge.exe", "--app=\"" + new Uri(page).AbsoluteUri + "\"");
        }
        catch (Exception e)
        {
            MessageBox.Show(e.Message, "AshVehicles Vehicle Editor");
        }
    }
}
