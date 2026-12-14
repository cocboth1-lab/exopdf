using System;
using System.IO;
using System.Linq;
using ExoPdf.Data;
using Microsoft.UI.Xaml;

namespace ExoPdf;

public partial class App : Application
{
    public static MainWindow? Main { get; private set; }

    /// Shown in Settings and the window. Bump with every build; "b" while in public beta.
    public const string Version = "0.6.2b";

    public App()
    {
        InitializeComponent();
        UnhandledException += (_, e) =>
        {
            try { File.AppendAllText(Path.Combine(Store.Root, "crash.log"), $"{DateTime.Now:u} {e.Exception}\n\n"); } catch { }
        };
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        var cl = Environment.GetCommandLineArgs();
        if (cl.Length > 2 && cl[1] == "--selftest")
        {
            _ = System.Threading.Tasks.Task.Run(async () =>
            {
                int code = await SelfTest.Run(cl[2]);
                Environment.Exit(code);
            });
            return;
        }
        Store.Load();
        var files = Environment.GetCommandLineArgs().Skip(1).Where(File.Exists).ToList();
        Main = new MainWindow(files);
        Main.Activate();
    }
}
