using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Velopack;

namespace EnkTel.App;

public static class Program
{
    [STAThread]
    public static int Main(string[] args)
    {
        // Must run before anything else: on install, update and uninstall,
        // Velopack starts the app with hook arguments and expects it to exit.
        VelopackApp.Build().Run();

        WinRT.ComWrappersSupport.InitializeComWrappers();
        Application.Start(p =>
        {
            var context = new DispatcherQueueSynchronizationContext(DispatcherQueue.GetForCurrentThread());
            SynchronizationContext.SetSynchronizationContext(context);
            _ = new App(args);
        });
        return App.ExitCode;
    }
}
