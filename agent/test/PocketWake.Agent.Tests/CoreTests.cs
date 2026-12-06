using PocketWake.Agent.Core;
using PocketWake.Agent.Platform;
using Xunit;

namespace PocketWake.Agent.Tests;

public class TopicsTests
{
    [Fact]
    public void Topics_sit_next_to_the_boards_and_keep_the_name_case()
    {
        Assert.Equal("sinkhole/pc/OFFICE-PC/set", Topics.Set("sinkhole", "OFFICE-PC"));
        Assert.Equal("home/sinkhole/pc/NAS/agent", Topics.Agent("home/sinkhole", "NAS"));
        Assert.Equal("sinkhole/pc/office-pc/remote", Topics.Remote("sinkhole", "office-pc"));
    }

    [Theory]
    [InlineData("")]
    [InlineData("a/b")]
    [InlineData("a+b")]
    [InlineData("a#")]
    [InlineData("tab\there")]
    public void Names_that_would_break_the_topic_are_refused(string name) => Assert.NotNull(Topics.NameError(name));

    [Fact]
    public void Ordinary_names_pass()
    {
        Assert.Null(Topics.NameError("OFFICE-PC"));
        Assert.NotNull(Topics.NameError(new string('a', 65)));
        Assert.Null(Topics.PrefixError("home/sinkhole"));
        Assert.NotNull(Topics.PrefixError("/sinkhole"));
        Assert.NotNull(Topics.PrefixError("sink#"));
    }
}

public class CommandTests
{
    [Theory]
    [InlineData("sleep", Command.Sleep)]
    [InlineData(" SHUTDOWN \n", Command.Shutdown)]
    [InlineData("remote on", Command.RemoteOn)]
    [InlineData("Remote Off", Command.RemoteOff)]
    public void The_four_commands(string payload, Command expected) => Assert.Equal(expected, Commands.Parse(payload));

    [Theory]
    [InlineData("")]
    [InlineData("1")]
    [InlineData("reboot")]
    [InlineData("shutdown; rm -rf /")]
    [InlineData("powershell -c whoami")]
    [InlineData("rustdesk on")]
    public void Anything_else_is_ignored(string payload) => Assert.Null(Commands.Parse(payload));
}

public class ConfigTests
{
    private const string Json = """
        {
          // comments and trailing commas are fine
          "name": "OFFICE-PC",
          "broker": { "host": "x.emqxsl.com", "username": "office-pc-agent", "password": "secret" },
          "remote": { "onDemand": true },
        }
        """;

    [Fact]
    public void Defaults_are_rustdesk_tls_port_and_the_boards_prefix()
    {
        var c = AgentConfig.Parse(Json);
        Assert.Empty(c.Errors(HostOs.Windows));
        Assert.Equal(8883, c.Broker.Port);
        Assert.Equal("sinkhole", c.Prefix);
        Assert.Equal("RustDesk", RemoteProviders.ServiceName(c.Remote, HostOs.Windows));
        Assert.Equal("rustdesk", RemoteProviders.ServiceName(c.Remote, HostOs.Linux));
        Assert.Equal("com.carriez.RustDesk_service", RemoteProviders.ServiceName(c.Remote, HostOs.MacOS));
        Assert.Equal("rustdesk --cm", RemoteProviders.SessionMatch(c.Remote));
        Assert.Equal(30, c.Remote.IdleMinutes);
        Assert.Equal(TimeSpan.FromSeconds(15), RemoteProviders.ReadyDelay(c.Remote));
        Assert.True(c.AllowSleep && c.AllowShutdown);
    }

    [Fact]
    public void The_password_never_shows_in_ToString()
    {
        var c = new AgentConfig { Broker = new BrokerConfig { Host = "h", Username = "u", Password = "s3cret-value" } };
        Assert.DoesNotContain("s3cret-value", c.ToString());
        Assert.DoesNotContain("s3cret-value", c.Broker.ToString());
        Assert.Contains("Password = ***", c.Broker.ToString());
    }

    [Fact]
    public void Ready_delay_is_the_providers_unless_set()
    {
        Assert.Equal(TimeSpan.Zero, RemoteProviders.ReadyDelay(new RemoteConfig { Provider = "anydesk" }));
        Assert.Equal(TimeSpan.FromSeconds(5), RemoteProviders.ReadyDelay(new RemoteConfig { ReadySeconds = 5 }));
        var c = AgentConfig.Parse(Json);
        Assert.Contains((c with { Remote = new RemoteConfig { ReadySeconds = 500 } }).Errors(HostOs.Windows), e => e.Contains("readySeconds"));
        Assert.DoesNotContain("readySeconds", new AgentConfig().ToJson());
    }

    [Fact]
    public void Another_provider_needs_its_service_name_and_may_have_no_session_match()
    {
        var other = new RemoteConfig { Provider = "AnyDesk", OnDemand = true };
        var c = AgentConfig.Parse(Json) with { Remote = other };
        Assert.Contains(c.Errors(HostOs.Windows), e => e.Contains("remote.service"));
        Assert.Null(RemoteProviders.SessionMatch(other));

        c = c with { Remote = other with { Service = "AnyDesk" } };
        Assert.Empty(c.Errors(HostOs.Windows));

        Assert.Null(RemoteProviders.SessionMatch(new RemoteConfig { SessionMatch = "none" }));
        Assert.Equal("anydesk --session", RemoteProviders.SessionMatch(other with { SessionMatch = "anydesk --session" }));
    }

    [Fact]
    public void Broken_configs_say_what_is_wrong()
    {
        var c = AgentConfig.Parse("""{ "name": "a/b", "broker": { "host": "mqtts://x:8883", "port": 0 } }""");
        var e = c.Errors(HostOs.Linux);
        Assert.Contains(e, x => x.Contains("/ + or #"));
        Assert.Contains(e, x => x.Contains("host name only"));
        Assert.Contains(e, x => x.Contains("port"));
        Assert.Contains(e, x => x.Contains("username"));
        Assert.Contains(e, x => x.Contains("password"));
    }

    [Fact]
    public void Client_id_is_stable_and_safe() =>
        Assert.Equal("pocketwake-agent-pc-joan-2", AgentWorker.ClientId("PC JOAN/2"));
}

public class SessionDetectorTests
{
    private static readonly string[] Windows =
    [
        "C:\\WINDOWS\\system32\\svchost.exe -k netsvcs",
        "\"C:\\Program Files\\RustDesk\\RustDesk.exe\" --tray",
        "\"C:\\Program Files\\RustDesk\\RustDesk.exe\" --service",
        "git.exe --cmd-thing",
    ];

    [Fact]
    public void Rustdesk_without_a_peer_has_no_session() => Assert.False(SessionDetector.IsOpen(Windows, "rustdesk --cm"));

    [Fact]
    public void Rustdesks_connection_manager_means_a_session()
    {
        Assert.True(SessionDetector.IsOpen([.. Windows, "\"C:\\Program Files\\RustDesk\\RustDesk.exe\" --cm"], "rustdesk --cm"));
        // Linux: /proc/<pid>/cmdline separates arguments with NULs.
        Assert.True(SessionDetector.IsOpen(["/usr/share/rustdesk/rustdesk\0--cm\0"], "rustdesk --cm"));
    }

    [Fact]
    public void Words_must_be_whole_arguments_of_the_same_process()
    {
        Assert.False(SessionDetector.IsOpen(["notepad.exe --cm", "rustdesk.exe --tray"], "rustdesk --cm"));
        Assert.False(SessionDetector.IsOpen(["rustdesk.exe --cmx"], "rustdesk --cm"));
        Assert.False(SessionDetector.IsOpen(["rustdesk.exe --cm"], ""));
    }
}

public class OnDemandPolicyTests
{
    private static readonly DateTimeOffset T0 = new(2026, 12, 6, 10, 0, 0, TimeSpan.Zero);

    [Fact]
    public void Stops_after_the_idle_time_with_no_session()
    {
        var p = new OnDemandPolicy(TimeSpan.FromMinutes(30), canDetectSessions: true);
        p.Requested(T0);
        Assert.False(p.ShouldStop(T0.AddMinutes(29), ServiceState.Running, sessionOpen: false));
        Assert.True(p.ShouldStop(T0.AddMinutes(30), ServiceState.Running, sessionOpen: false));
    }

    [Fact]
    public void An_open_session_keeps_it_running_and_restarts_the_idle_time()
    {
        var p = new OnDemandPolicy(TimeSpan.FromMinutes(30), canDetectSessions: true);
        p.Requested(T0);
        Assert.False(p.ShouldStop(T0.AddMinutes(90), ServiceState.Running, sessionOpen: true));
        Assert.False(p.ShouldStop(T0.AddMinutes(119), ServiceState.Running, sessionOpen: false));
        Assert.True(p.ShouldStop(T0.AddMinutes(120), ServiceState.Running, sessionOpen: false));
    }

    [Fact]
    public void Without_session_detection_it_never_stops_on_a_timer()
    {
        var p = new OnDemandPolicy(TimeSpan.FromMinutes(1), canDetectSessions: false);
        p.Requested(T0);
        Assert.False(p.ShouldStop(T0.AddDays(1), ServiceState.Running, sessionOpen: false));
    }

    [Fact]
    public void Nothing_to_stop_when_it_isnt_running()
    {
        var p = new OnDemandPolicy(TimeSpan.FromMinutes(1), canDetectSessions: true);
        Assert.False(p.ShouldStop(T0, ServiceState.Stopped, sessionOpen: false));
        Assert.False(p.ShouldStop(T0, ServiceState.Missing, sessionOpen: false));
    }
}

public class BrokerSecretTests
{
    private static AgentConfig Config(string password = "s3cret-value") => new()
    {
        Name = "OFFICE-PC",
        Broker = new BrokerConfig { Host = "x.emqxsl.com", Username = "office-pc-agent", Password = password },
    };

    [Fact]
    public void Windows_encrypts_the_plain_password_and_reads_it_back()
    {
        if (!OperatingSystem.IsWindows()) return;
        var enc = BrokerSecret.Protected(Config());
        Assert.NotNull(enc);
        Assert.Equal("", enc.Broker.Password);
        Assert.StartsWith(BrokerSecret.DpapiPrefix, enc.Broker.PasswordProtected);
        Assert.DoesNotContain("s3cret-value", enc.ToJson());
        Assert.Empty(enc.Errors(HostOs.Windows));
        Assert.Equal("s3cret-value", BrokerSecret.Resolve(AgentConfig.Parse(enc.ToJson()).Broker, null));
        Assert.Null(BrokerSecret.Protected(enc)); // nothing left to encrypt
    }

    [Fact]
    public void A_value_from_elsewhere_says_how_to_fix_it()
    {
        if (!OperatingSystem.IsWindows()) return;
        var b = new BrokerConfig { PasswordProtected = BrokerSecret.DpapiPrefix + Convert.ToBase64String(new byte[64]) };
        var e = Assert.Throws<InvalidOperationException>(() => BrokerSecret.Resolve(b, null));
        Assert.Contains("broker.password", e.Message);
    }

    [Fact]
    public void A_systemd_credential_wins_and_lets_the_config_go_without_a_password()
    {
        var dir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            File.WriteAllText(Path.Combine(dir, BrokerSecret.CredentialName), "from-systemd\n");
            Assert.Equal("from-systemd", BrokerSecret.Resolve(Config().Broker, dir));
            var noPassword = Config(password: "");
            Assert.Contains(noPassword.Errors(HostOs.Linux), e => e.Contains("broker.password is empty"));
            Assert.Empty(noPassword.Errors(HostOs.Linux, hasCredential: true));
            Assert.True(BrokerSecret.HasCredential(Path.Combine(dir, "agent.json"), dir));

            File.WriteAllText(Path.Combine(dir, BrokerSecret.CredentialFile), "encrypted blob");
            Assert.True(BrokerSecret.HasCredential(Path.Combine(dir, "agent.json"), null));
        }
        finally { Directory.Delete(dir, recursive: true); }
    }

    [Fact]
    public void Plain_password_still_works_and_DPAPI_values_are_refused_off_Windows()
    {
        Assert.Equal("s3cret-value", BrokerSecret.Resolve(Config().Broker, null));
        var c = Config(password: "") with { Broker = Config().Broker with { Password = "", PasswordProtected = "dpapi:AAAA" } };
        Assert.Contains(c.Errors(HostOs.Linux), e => e.Contains("passwordProtected"));
        Assert.DoesNotContain("passwordProtected", Config().ToJson());
    }

    [Fact]
    public void Save_replaces_the_file_whole()
    {
        var dir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var path = Path.Combine(dir, "agent.json");
            File.WriteAllText(path, "old");
            BrokerSecret.Save(path, Config());
            Assert.Equal("OFFICE-PC", AgentConfig.Parse(File.ReadAllText(path)).Name);
            Assert.False(File.Exists(path + ".tmp"));
        }
        finally { Directory.Delete(dir, recursive: true); }
    }
}

public class MacOsTests
{
    [Fact]
    public void Launchctl_print_is_running_only_with_its_state_line()
    {
        const string running = "system/com.carriez.RustDesk_service = {\n\tactive count = 1\n\tstate = running\n\tprogram = /Applications/RustDesk.app/Contents/MacOS/service\n}";
        const string waiting = "system/com.carriez.RustDesk_service = {\n\tactive count = 0\n\tstate = not running\n\tlast exit code = 0\n}";
        Assert.True(Launchctl.IsRunning(running));
        Assert.False(Launchctl.IsRunning(waiting));
        Assert.False(Launchctl.IsRunning(""));
    }

    [Fact]
    public void Security_arguments_keep_quotes_and_backslashes()
    {
        Assert.Equal("\"plain\"", BrokerSecret.SecurityQuote("plain"));
        Assert.Equal("\"a \\\"b\\\" c\\\\d\"", BrokerSecret.SecurityQuote("a \"b\" c\\d"));
    }

    [Fact]
    public void Keychain_password_needs_no_password_in_the_config_on_macOS_only()
    {
        var c = new AgentConfig { Name = "MAC-MINI", Broker = new BrokerConfig { Host = "broker.example.com", Username = "mac-mini-agent" } };
        Assert.Contains(c.Errors(HostOs.MacOS), e => e.Contains("broker.password is empty"));
        Assert.Empty(c.Errors(HostOs.MacOS, hasCredential: true));
    }

    // These run only on a Mac (the CI's macOS job): they read the real system, change nothing.
    [Fact]
    public void Mac_platform_reads_processes_and_launchd()
    {
        if (!OperatingSystem.IsMacOS()) return;
        var p = new MacPlatform();
        Assert.Contains(p.CommandLines(), l => l.Contains("launchd"));
        Assert.Equal(ServiceState.Missing, p.ServiceState("io.github.joanrra2.no-such-service"));
    }

    // As root on a Mac only (the CI's macOS job sets POCKETWAKE_LAUNCHD_TEST=1 and runs it
    // with sudo): the on-demand cycle on a throwaway daemon, as the agent does it.
    [Fact]
    public async Task Mac_platform_starts_and_stops_a_launchd_daemon()
    {
        if (!OperatingSystem.IsMacOS() || Environment.GetEnvironmentVariable("POCKETWAKE_LAUNCHD_TEST") != "1") return;
        const string label = "io.github.joanrra2.pocketwake-ci-dummy";
        var plist = MacPlatform.Plist(label);
        File.WriteAllText(plist, $"""
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0"><dict>
              <key>Label</key><string>{label}</string>
              <key>ProgramArguments</key><array><string>/bin/sleep</string><string>3600</string></array>
              <key>RunAtLoad</key><true/>
              <key>KeepAlive</key><true/>
            </dict></plist>
            """);
        var p = new MacPlatform();
        var timeout = TimeSpan.FromSeconds(20);
        try
        {
            Assert.Equal(ServiceState.Stopped, p.ServiceState(label)); // plist there, not loaded
            await p.StartServiceAsync(label, timeout, CancellationToken.None);
            Assert.Equal(ServiceState.Running, p.ServiceState(label));
            Assert.Contains(p.CommandLines(), l => l.Contains("/bin/sleep 3600"));
            await p.StopServiceAsync(label, timeout, CancellationToken.None); // KeepAlive must not bring it back
            await Task.Delay(2000);
            Assert.Equal(ServiceState.Stopped, p.ServiceState(label));
            await p.StartServiceAsync(label, timeout, CancellationToken.None); // loads it again
            Assert.Equal(ServiceState.Running, p.ServiceState(label));
        }
        finally
        {
            MacPlatform.Run("launchctl", "bootout", $"system/{label}");
            File.Delete(plist);
        }
    }
}
