using Microsoft.UI.Xaml;

namespace EnkTel.App;

public partial class App : Application
{
    public static int ExitCode { get; set; }
    public static MainWindow? Main { get; private set; }

    /// <summary>
    /// "--selftest CLIP REPORT": open the real window, play CLIP in the real
    /// player, write what happened to REPORT and exit. CI runs this on the
    /// Windows runner so the installer is only published if the app itself,
    /// not just libVLC, can show video.
    /// </summary>
    public static SelfTest? SelfTest { get; private set; }

    public App(string[] args)
    {
        InitializeComponent();
        var i = Array.IndexOf(args, "--selftest");
        if (i >= 0 && args.Length > i + 2) SelfTest = new SelfTest(args[i + 1], args[i + 2]);
        AppDomain.CurrentDomain.UnhandledException += (_, e) => Services.Log.Error("Unhandled (domain)", e.ExceptionObject as Exception);
        TaskScheduler.UnobservedTaskException += (_, e) => { Services.Log.Error("Unobserved task", e.Exception); e.SetObserved(); };
        UnhandledException += (_, e) =>
        {
            Services.Log.Error("Unhandled", e.Exception);
            if (SelfTest != null) { SelfTest.Fail("crash: " + e.Exception.Message); }
            e.Handled = SelfTest == null;
        };
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        Main = new MainWindow();
        Main.Activate();
        if (SelfTest != null) _ = SelfTest.RunAsync(Main);
    }
}
