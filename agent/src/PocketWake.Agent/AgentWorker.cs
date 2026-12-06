using MQTTnet;
using MQTTnet.Protocol;
using PocketWake.Agent.Core;
using PocketWake.Agent.Platform;

namespace PocketWake.Agent;

/// <summary>
/// Keeps one MQTT connection to the broker and runs the commands the app sends.
///
/// Safety rules, all on purpose:
/// <list type="bullet">
/// <item>Retained messages on the command topic are ignored: a retained "shutdown" would
/// otherwise turn the PC off on every boot.</item>
/// <item>Clean session: commands sent while the PC was off or asleep are dropped by the
/// broker instead of running on the next connect.</item>
/// <item>Only the four commands in <see cref="Commands"/>; nothing else can be run.</item>
/// <item>TLS with the system's trusted certificates; no way to turn verification off.</item>
/// </list>
/// </summary>
public sealed class AgentWorker(AgentConfig cfg, IPlatform os, ILogger<AgentWorker> log, TimeProvider clock) : BackgroundService
{
    private static readonly TimeSpan TickEvery = TimeSpan.FromSeconds(30);
    private static readonly TimeSpan ServiceTimeout = TimeSpan.FromSeconds(30);

    private readonly string _setTopic = Topics.Set(cfg.Prefix, cfg.Name);
    private readonly string _agentTopic = Topics.Agent(cfg.Prefix, cfg.Name);
    private readonly string _remoteTopic = Topics.Remote(cfg.Prefix, cfg.Name);
    private readonly string _service = RemoteProviders.ServiceName(cfg.Remote, OperatingSystem.IsWindows());
    private readonly string? _sessionMatch = RemoteProviders.SessionMatch(cfg.Remote);
    private readonly OnDemandPolicy? _policy = cfg.Remote.OnDemand
        ? new OnDemandPolicy(TimeSpan.FromMinutes(cfg.Remote.IdleMinutes), RemoteProviders.SessionMatch(cfg.Remote) != null)
        : null;
    private readonly SemaphoreSlim _gate = new(1, 1); // one command or tick at a time
    private readonly IMqttClient _client = new MqttClientFactory().CreateMqttClient();

    private ServiceState? _published;
    private Task _pause = Task.CompletedTask; // set while sleeping, so the loop doesn't reconnect
    private bool _shuttingDown;

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        log.LogInformation("Pocket Wake agent for {Name}: commands on {Topic}; remote desktop {Provider} (service {Service}{OnDemand})",
            cfg.Name, _setTopic, cfg.Remote.Provider, _service.Length > 0 ? _service : "none",
            _policy is null ? "" : $", on demand, stops after {cfg.Remote.IdleMinutes} min idle");
        if (_policy is not null && _sessionMatch is null)
            log.LogWarning("remote.sessionMatch is \"none\": the agent can't see sessions, so it only stops {Service} on \"remote off\" or at startup", _service);

        _client.ApplicationMessageReceivedAsync += e =>
        {
            var m = e.ApplicationMessage;
            if (m.Topic != _setTopic) return Task.CompletedTask;
            if (m.Retain)
            {
                log.LogWarning("Ignored a retained message on {Topic}: commands are never retained", m.Topic);
                return Task.CompletedTask;
            }
            var payload = m.ConvertPayloadToString() ?? "";
            if (Commands.Parse(payload) is not { } cmd)
            {
                log.LogWarning("Ignored an unknown command on {Topic}", m.Topic);
                return Task.CompletedTask;
            }
            // Off the client's receive loop: a command may wait for a service or sleep the PC.
            _ = Task.Run(() => RunAsync(cmd, ct), ct);
            return Task.CompletedTask;
        };

        if (_policy is not null) await StopAtStartupAsync(ct);

        var attempt = 0;
        while (!ct.IsCancellationRequested && !_shuttingDown)
        {
            await _pause.WaitAsync(ct);
            try
            {
                await ConnectAsync(ct);
                attempt = 0;
                using var timer = new PeriodicTimer(TickEvery, clock);
                do
                {
                    await TickAsync(ct);
                } while (_client.IsConnected && await timer.WaitForNextTickAsync(ct) && _client.IsConnected);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                break;
            }
            catch (Exception e)
            {
                log.LogWarning("Broker connection: {Error}", e.Message);
            }
            if (_shuttingDown) break;
            if (_pause.IsCompleted)
            {
                var wait = TimeSpan.FromSeconds(Math.Min(60, 2 << Math.Min(attempt++, 5)));
                await Task.Delay(wait, clock, ct);
            }
        }
    }

    public override async Task StopAsync(CancellationToken ct)
    {
        await base.StopAsync(ct);
        if (_client.IsConnected)
        {
            // A clean stop (service stopped, PC shutting down normally) says "offline" itself:
            // a clean disconnect doesn't trigger the last will.
            await PublishAsync(_agentTopic, AgentState.Offline, ct);
            await _client.DisconnectAsync(cancellationToken: ct);
        }
    }

    private async Task ConnectAsync(CancellationToken ct)
    {
        var b = cfg.Broker;
        var options = new MqttClientOptionsBuilder()
            .WithTcpServer(b.Host, b.Port)
            .WithTlsOptions(o => o.UseTls())
            .WithCredentials(b.Username, b.Password)
            .WithClientId(ClientId(cfg.Name))
            .WithCleanSession(true)
            .WithKeepAlivePeriod(TimeSpan.FromSeconds(30))
            .WithWillTopic(_agentTopic)
            .WithWillPayload(AgentState.Offline)
            .WithWillRetain(true)
            .WithWillQualityOfServiceLevel(MqttQualityOfServiceLevel.AtLeastOnce)
            .Build();
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromSeconds(20));
        await _client.ConnectAsync(options, timeout.Token);

        var sub = new MqttClientSubscribeOptionsBuilder()
            .WithTopicFilter(f => f.WithTopic(_setTopic).WithQualityOfServiceLevel(MqttQualityOfServiceLevel.AtLeastOnce))
            .Build();
        var result = await _client.SubscribeAsync(sub, ct);
        var code = result.Items.FirstOrDefault()?.ResultCode;
        if (code is not (MqttClientSubscribeResultCode.GrantedQoS0 or MqttClientSubscribeResultCode.GrantedQoS1 or MqttClientSubscribeResultCode.GrantedQoS2))
            log.LogError("The broker refused {Topic} ({Code}): give this agent's login permission to subscribe to it", _setTopic, code);

        _published = null; // publish everything again on every connect
        await PublishAsync(_agentTopic, AgentState.Online, ct);
        log.LogInformation("Connected to {Host}:{Port} as {User}", b.Host, b.Port, b.Username);
    }

    /// <summary>Publishes the service state when it changed; "on demand", stops an idle service.</summary>
    private async Task TickAsync(CancellationToken ct)
    {
        await _gate.WaitAsync(ct);
        try
        {
            if (_service.Length == 0) return;
            var state = os.ServiceState(_service);
            if (_policy is not null && state == ServiceState.Running)
            {
                var session = _sessionMatch is not null && SessionDetector.IsOpen(os.CommandLines(), _sessionMatch);
                if (_policy.ShouldStop(clock.GetUtcNow(), state, session))
                {
                    log.LogInformation("{Service} unused for {Min} min: stopping it", _service, cfg.Remote.IdleMinutes);
                    await os.StopServiceAsync(_service, ServiceTimeout, ct);
                    state = os.ServiceState(_service);
                }
            }
            await PublishStateAsync(state, ct);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            log.LogWarning("Checking {Service}: {Error}", _service, e.Message);
        }
        finally
        {
            _gate.Release();
        }
    }

    private async Task RunAsync(Command cmd, CancellationToken ct)
    {
        await _gate.WaitAsync(ct);
        try
        {
            log.LogInformation("Command: {Command}", cmd);
            switch (cmd)
            {
                case Command.Sleep when cfg.AllowSleep:
                    // Paused before disconnecting, so the loop waits instead of reconnecting.
                    var resumed = new TaskCompletionSource();
                    _pause = resumed.Task;
                    try
                    {
                        await GoAwayAsync(AgentState.Sleeping, ct);
                        os.Sleep();
                        await Task.Delay(os.AfterSleepDelay, clock, ct);
                    }
                    finally
                    {
                        resumed.TrySetResult();
                    }
                    break;
                case Command.Shutdown when cfg.AllowShutdown:
                    _shuttingDown = true;
                    await GoAwayAsync(AgentState.ShuttingDown, ct);
                    os.Shutdown();
                    break;
                case Command.RemoteOn when _service.Length > 0:
                    _policy?.Requested(clock.GetUtcNow());
                    if (os.ServiceState(_service) == ServiceState.Stopped)
                    {
                        await os.StartServiceAsync(_service, ServiceTimeout, ct);
                        // "running" makes the app open the session: only once the app can take it.
                        // The tick waits on the same gate, so it can't report "running" earlier.
                        var ready = RemoteProviders.ReadyDelay(cfg.Remote);
                        log.LogInformation("Started {Service}; reporting it running in {Seconds} s", _service, ready.TotalSeconds);
                        await Task.Delay(ready, clock, ct);
                    }
                    await PublishStateAsync(os.ServiceState(_service), ct);
                    break;
                case Command.RemoteOff when _service.Length > 0:
                    if (os.ServiceState(_service) == ServiceState.Running)
                        await os.StopServiceAsync(_service, ServiceTimeout, ct);
                    await PublishStateAsync(os.ServiceState(_service), ct);
                    break;
                default:
                    log.LogWarning("{Command} is turned off in this agent's config", cmd);
                    break;
            }
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            log.LogError("{Command} failed: {Error}", cmd, e.Message);
            if (cmd == Command.Shutdown) _shuttingDown = false;
        }
        finally
        {
            _gate.Release();
        }
    }

    /// <summary>
    /// Says where the PC is going and disconnects cleanly first: the retained state then
    /// stays "sleeping" / "shutting down" instead of the last will's "offline".
    /// </summary>
    private async Task GoAwayAsync(string state, CancellationToken ct)
    {
        if (!_client.IsConnected) return;
        await PublishAsync(_agentTopic, state, ct);
        await _client.DisconnectAsync(cancellationToken: ct);
    }

    /// <summary>"On demand", a boot or restart leaves the service stopped unless a session is open.</summary>
    private async Task StopAtStartupAsync(CancellationToken ct)
    {
        try
        {
            if (os.ServiceState(_service) != ServiceState.Running) return;
            if (_sessionMatch is not null && SessionDetector.IsOpen(os.CommandLines(), _sessionMatch))
            {
                log.LogInformation("{Service} has a session open: leaving it running", _service);
                _policy!.Requested(clock.GetUtcNow());
                return;
            }
            log.LogInformation("On demand: stopping {Service} until \"remote on\"", _service);
            await os.StopServiceAsync(_service, ServiceTimeout, ct);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            log.LogWarning("Stopping {Service} at startup: {Error}", _service, e.Message);
        }
    }

    private async Task PublishStateAsync(ServiceState state, CancellationToken ct)
    {
        if (state == _published || !_client.IsConnected) return;
        await PublishAsync(_remoteTopic, state.Payload(), ct);
        _published = state;
    }

    private Task PublishAsync(string topic, string payload, CancellationToken ct) =>
        _client.PublishAsync(new MqttApplicationMessageBuilder()
            .WithTopic(topic)
            .WithPayload(payload)
            .WithRetainFlag(true)
            .WithQualityOfServiceLevel(MqttQualityOfServiceLevel.AtLeastOnce)
            .Build(), ct);

    /// <summary>"pocketwake-agent-pc-joan": stable per PC, safe for any broker.</summary>
    internal static string ClientId(string name)
    {
        var safe = new string(name.ToLowerInvariant().Select(c => char.IsAsciiLetterOrDigit(c) ? c : '-').ToArray());
        return "pocketwake-agent-" + safe[..Math.Min(safe.Length, 40)];
    }
}
