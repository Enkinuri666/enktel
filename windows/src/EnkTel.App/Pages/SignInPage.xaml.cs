using EnkTel.App.Services;
using EnkTel.Core.Setup;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;

namespace EnkTel.App.Pages;

public sealed partial class SignInPage : Page
{
    public SignInPage()
    {
        InitializeComponent();
        Loaded += (_, _) => PasteBox.Focus(FocusState.Programmatic);
    }

    private SetupLink.Result Parse() => SetupLink.Parse(PasteBox.Text, UserBox.Text, PassBox.Password, AppServices.DefaultServer);

    private void Any_Changed(object sender, TextChangedEventArgs e) => Describe();
    private void Pass_Changed(object sender, RoutedEventArgs e) => Describe();

    private void Describe()
    {
        Error.IsOpen = false;
        Detected.Text = Parse() switch
        {
            SetupLink.Xtream x => $"Server {x.Server}, user {x.Username}",
            SetupLink.NeedsCredentials n => $"Server {n.Server}. Add your username and password.",
            _ => "",
        };
    }

    private void PassBox_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == Windows.System.VirtualKey.Enter) SignIn_Click(sender, e);
    }

    private async void SignIn_Click(object sender, RoutedEventArgs e)
    {
        var parsed = Parse();
        if (parsed is SetupLink.Unrecognised u) { ShowError(u.Reason); return; }
        if (parsed is SetupLink.NeedsCredentials) { ShowError("Add your username and password."); UserBox.Focus(FocusState.Programmatic); return; }
        var x = (SetupLink.Xtream)parsed;
        var line = new XtreamLine(x.Server, x.Username, x.Password);

        SetBusy(true);
        try
        {
            var account = await AppServices.Client.LoginAsync(line);
            if (!account.Authenticated) { ShowError("The server didn't accept that username and password."); return; }
            if (!account.IsActive)
            {
                var when = account.Expires is { } exp ? $" It ended on {exp.ToLocalTime():d MMMM yyyy}." : "";
                ShowError($"This line is {account.Status.ToLowerInvariant()}.{when}");
                return;
            }
            AppServices.SignIn(line, account);
            App.Main?.SignedIn(line);
        }
        catch (XtreamException ex) { ShowError(ex.Message); }
        catch (Exception ex) { Log.Error("sign-in", ex); ShowError("Something went wrong signing in. " + ex.Message); }
        finally { SetBusy(false); }
    }

    private void SetBusy(bool busy)
    {
        SignInButton.IsEnabled = !busy;
        Busy.IsActive = busy;
        Busy.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
        SignInText.Text = busy ? "Checking your line…" : "Sign in";
    }

    private void ShowError(string msg)
    {
        Error.Message = msg;
        Error.IsOpen = true;
    }
}
