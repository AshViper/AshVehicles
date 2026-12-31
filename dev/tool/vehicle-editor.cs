// VehicleEditor.exe: opens vehicle-editor.html (beside the exe) in its own Edge window.
// Rebuild, from dev/tool:
//   C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe /nologo /target:winexe /r:System.Windows.Forms.dll /out:VehicleEditor.exe vehicle-editor.cs
using System;
using System.Diagnostics;
using System.IO;
using System.Windows.Forms;

static class Launcher
{
    static void Main()
    {
        string page = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "vehicle-editor.html");
        if (!File.Exists(page))
        {
            MessageBox.Show("vehicle-editor.html was not found beside this exe:\n" + page, "AshVehicles");
            return;
        }
        try
        {
            Process.Start("msedge", "--app=\"" + new Uri(page).AbsoluteUri + "\"");
        }
        catch (System.ComponentModel.Win32Exception)
        {
            Process.Start(page); // no Edge: the default browser
        }
    }
}
