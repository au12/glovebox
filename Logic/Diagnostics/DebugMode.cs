using System.Collections.Concurrent;
using System.Globalization;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading.Channels;

namespace CarCareTracker.Diagnostics
{
    /// <summary>
    /// Debug mode: a detailed record of what the server does, for finding out why something goes wrong. Off until
    /// someone switches it on (Admin > Help and diagnostics, or a phone's own debug mode), and it switches itself off
    /// after a week. Off, it costs one check of <see cref="On"/> per request and writes nothing.
    ///
    /// On, one line per event goes to data/glovebox/debug/server-yyyyMMdd.log (UTC time, a category, what happened):
    /// every request with its status, size and time, what CANary and the phones send and what became of it, the
    /// application's own log, and errors in the browser. Lines wait in a queue and are written in the background, so
    /// no request waits for the disk. Old files go by age and size. Keys, passwords, addresses and the serial part of
    /// a VIN never reach a file (<see cref="Clean"/>).
    ///
    /// The newest warnings and errors are kept in memory whether it is on or not, so a report always has them.
    /// </summary>
    public sealed class DebugMode : IDisposable
    {
        public const int AutoOffDays = 7;
        private const long MaxFileBytes = 16L * 1024 * 1024;
        private const long MaxTotalBytes = 96L * 1024 * 1024;
        private const int KeepDays = 14;
        private const int KeepProblems = 400;

        private sealed class Stored
        {
            public bool On { get; set; }
            public long Since { get; set; }
            public long Until { get; set; }
            public string By { get; set; } = string.Empty;
        }

        private static readonly JsonSerializerOptions Json = new() { PropertyNamingPolicy = JsonNamingPolicy.CamelCase, PropertyNameCaseInsensitive = true };

        private readonly string _statePath;
        private readonly string _dir;
        private readonly object _lock = new();
        private readonly object _fileLock = new();
        private readonly Channel<string> _queue = Channel.CreateBounded<string>(new BoundedChannelOptions(20_000)
        {
            FullMode = BoundedChannelFullMode.DropWrite,
            SingleReader = true
        });
        private readonly ConcurrentQueue<string> _problems = new();
        private readonly Task _writer;
        private readonly CancellationTokenSource _stop = new();
        private volatile bool _on;
        private Stored _state = new();
        private long _dropped;
        private long _written;
        private long _asked;

        public DebugMode(string dataRoot)
        {
            _statePath = Path.Combine(dataRoot, "glovebox", "debug.json");
            _dir = Path.Combine(dataRoot, "glovebox", "debug");
            try
            {
                if (File.Exists(_statePath))
                {
                    _state = JsonSerializer.Deserialize<Stored>(File.ReadAllText(_statePath), Json) ?? new Stored();
                    _on = _state.On && (_state.Until <= 0 || _state.Until > Now());
                }
            }
            catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException)
            {
                _on = false;
            }
            _writer = Task.Run(WriteLoop);
            if (_on)
            {
                Log("debug", $"server started, debug mode still on (Glovebox {Helper.StaticHelper.GloveboxVersion})");
            }
        }

        private static long Now() => DateTimeOffset.UtcNow.ToUnixTimeSeconds();

        /// <summary>The one check everything makes before it does any work for the record.</summary>
        public bool On => _on;
        public long Since => _on ? _state.Since : 0;
        public long Until => _on ? _state.Until : 0;
        /// <summary>Where it was switched on: "the web page", or a phone's name.</summary>
        public string By => _state.By;
        /// <summary>Lines that did not fit the queue: the record has a gap there, and says so.</summary>
        public long Dropped => Interlocked.Read(ref _dropped);
        public string Folder => _dir;

        /// <summary>Switches it on for a week, or off. What was recorded stays until it is deleted or gets old.</summary>
        public void Set(bool on, string by)
        {
            lock (_lock)
            {
                if (on)
                {
                    bool was = _on;
                    _state = new Stored { On = true, Since = was ? _state.Since : Now(), Until = Now() + AutoOffDays * 86400, By = Clean(by) };
                    _on = true;
                    Log("debug", $"switched on by {_state.By} (Glovebox {Helper.StaticHelper.GloveboxVersion}, {Environment.OSVersion.VersionString}, .NET {Environment.Version})");
                }
                else
                {
                    Log("debug", $"switched off by {Clean(by)}");
                    _on = false;
                    _state = new Stored { By = _state.By };
                }
                Directory.CreateDirectory(Path.GetDirectoryName(_statePath)!);
                string tmp = _statePath + ".tmp";
                File.WriteAllText(tmp, JsonSerializer.Serialize(_state, Json));
                File.Move(tmp, _statePath, true);
            }
        }

        /// <summary>Notes one event. Callers that have to build the text check <see cref="On"/> first.</summary>
        public void Log(string category, string text)
        {
            if (!_on)
            {
                return;
            }
            string line = string.Create(CultureInfo.InvariantCulture, $"{DateTime.UtcNow:yyyy-MM-ddTHH:mm:ss.fffZ} {category} {Clean(text)}");
            Interlocked.Increment(ref _asked);
            if (!_queue.Writer.TryWrite(line))
            {
                Interlocked.Increment(ref _dropped);
                Interlocked.Increment(ref _written); /* it will never be written: whoever waits for the queue must not wait for it */
            }
        }

        /// <summary>A warning or error of the application's log: kept in memory always, and in the record when it is on.</summary>
        public void Problem(string level, string source, string text)
        {
            string line = string.Create(CultureInfo.InvariantCulture, $"{DateTime.UtcNow:yyyy-MM-ddTHH:mm:ss.fffZ} {level} {source}: {Clean(text)}");
            _problems.Enqueue(line);
            while (_problems.Count > KeepProblems && _problems.TryDequeue(out _))
            {
            }
        }

        public List<string> Problems() => _problems.ToList();

        /* ───────── what never goes into a file ───────── */

        private static readonly Regex SecretQuery = new(@"(?i)\b(api_?key|x-api-key|token|password|pass|secret|link_?code|email)([""']?\s*[=:]\s*[""']?)([^\s&""',}]+)", RegexOptions.Compiled, TimeSpan.FromMilliseconds(200));
        /* a pairing code is six digits; "error code: 5" is worth keeping */
        private static readonly Regex SixDigits = new(@"(?i)\b(code)([""']?\s*[=:]\s*[""']?)\d{6}\b", RegexOptions.Compiled, TimeSpan.FromMilliseconds(200));
        private static readonly Regex Vin = new(@"\b([A-HJ-NPR-Z0-9]{11})[A-HJ-NPR-Z0-9]{6}\b", RegexOptions.Compiled, TimeSpan.FromMilliseconds(200));
        private static readonly Regex Email = new(@"[\w.+-]{1,64}@[\w-]{1,63}(\.[\w-]{1,63})+", RegexOptions.Compiled, TimeSpan.FromMilliseconds(200));

        /// <summary>One line, no line breaks, without keys, passwords, codes, email addresses or a VIN's serial part.</summary>
        public static string Clean(string? text)
        {
            if (string.IsNullOrEmpty(text))
            {
                return string.Empty;
            }
            string s = text.Length > 4000 ? text[..4000] + "…" : text;
            var sb = new StringBuilder(s.Length);
            foreach (char c in s)
            {
                sb.Append(c is '\r' or '\n' ? '⏎' : char.IsControl(c) ? ' ' : c);
            }
            s = sb.ToString();
            try
            {
                s = SecretQuery.Replace(s, "$1$2***");
                s = SixDigits.Replace(s, "$1$2***");
                s = Vin.Replace(s, m => m.Value.Any(char.IsAsciiDigit) && m.Value.Any(char.IsAsciiLetterUpper) ? m.Groups[1].Value + "……" : m.Value);
                s = Email.Replace(s, "***@***");
            }
            catch (RegexMatchTimeoutException)
            {
                return "(a line that could not be cleaned was left out)";
            }
            return s;
        }

        /* ───────── the files ───────── */

        private async Task WriteLoop()
        {
            var batch = new List<string>();
            while (!_stop.IsCancellationRequested)
            {
                try
                {
                    if (!await _queue.Reader.WaitToReadAsync(_stop.Token))
                    {
                        return;
                    }
                    batch.Clear();
                    while (batch.Count < 2000 && _queue.Reader.TryRead(out var line))
                    {
                        batch.Add(line);
                    }
                    Write(batch);
                    Interlocked.Add(ref _written, batch.Count);
                    CheckTime();
                    await Task.Delay(250, _stop.Token); /* a few writes a second at most, however busy it is */
                }
                catch (OperationCanceledException)
                {
                    return;
                }
                catch (Exception)
                {
                    Interlocked.Add(ref _written, batch.Count); /* a full disk or a folder that can't be written: never in anyone's way */
                }
            }
        }

        private void CheckTime()
        {
            if (_on && _state.Until > 0 && _state.Until <= Now())
            {
                try
                {
                    Set(false, "itself after a week");
                }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
                {
                    _on = false;
                }
            }
        }

        private void Write(List<string> lines)
        {
            if (lines.Count == 0)
            {
                return;
            }
            lock (_fileLock)
            {
                Directory.CreateDirectory(_dir);
                string path = Path.Combine(_dir, $"server-{DateTime.UtcNow:yyyyMMdd}.log");
                if (File.Exists(path) && new FileInfo(path).Length > MaxFileBytes)
                {
                    /* a busy day: the first part of it is kept as .1, what was .1 goes */
                    File.Move(path, path + ".1", true);
                }
                File.AppendAllText(path, string.Join('\n', lines) + "\n", new UTF8Encoding(false));
                Prune();
            }
        }

        private DateTime _pruned = DateTime.MinValue;

        private void Prune()
        {
            if (DateTime.UtcNow - _pruned < TimeSpan.FromMinutes(10))
            {
                return;
            }
            _pruned = DateTime.UtcNow;
            long total = 0;
            foreach (var f in new DirectoryInfo(_dir).EnumerateFiles("server-*").OrderByDescending(f => f.LastWriteTimeUtc))
            {
                total += f.Length;
                if (total > MaxTotalBytes || DateTime.UtcNow - f.LastWriteTimeUtc > TimeSpan.FromDays(KeepDays))
                {
                    f.Delete();
                }
            }
        }

        /// <summary>Waits until what was noted so far is on disk, so a report made right after an event has it.</summary>
        public async Task FlushAsync()
        {
            long target = Interlocked.Read(ref _asked);
            for (int i = 0; i < 40 && Interlocked.Read(ref _written) < target; i++)
            {
                await Task.Delay(50);
            }
        }

        public long Bytes()
        {
            try
            {
                return Directory.Exists(_dir) ? new DirectoryInfo(_dir).EnumerateFiles("server-*").Sum(f => f.Length) : 0;
            }
            catch (IOException)
            {
                return 0;
            }
        }

        /// <summary>The newest of what was recorded, oldest line first, at most <paramref name="maxBytes"/> of it.</summary>
        public string Recorded(long maxBytes, DateTimeOffset? since = null)
        {
            if (!Directory.Exists(_dir))
            {
                return string.Empty;
            }
            lock (_fileLock)
            {
                var parts = new List<string>();
                long left = maxBytes;
                foreach (var f in new DirectoryInfo(_dir).EnumerateFiles("server-*").OrderByDescending(f => f.Name.Split('.')[0]).ThenBy(f => f.Name.EndsWith(".1")))
                {
                    if (left <= 0 || (since is { } from && f.LastWriteTimeUtc < from.UtcDateTime))
                    {
                        break;
                    }
                    using var s = new FileStream(f.FullName, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
                    long take = Math.Min(left, s.Length);
                    s.Seek(s.Length - take, SeekOrigin.Begin);
                    using var reader = new StreamReader(s, Encoding.UTF8);
                    string text = reader.ReadToEnd();
                    if (take < f.Length && text.IndexOf('\n') is int nl and >= 0)
                    {
                        text = text[(nl + 1)..]; /* not half a line */
                    }
                    parts.Add(text);
                    left -= take;
                }
                parts.Reverse();
                string all = string.Concat(parts);
                if (since is { } start)
                {
                    string stamp = start.UtcDateTime.ToString("yyyy-MM-ddTHH:mm:ss.fffZ", CultureInfo.InvariantCulture);
                    all = string.Join('\n', all.Split('\n').Where(l => l.Length < 24 || string.CompareOrdinal(l[..24], stamp) >= 0));
                }
                return all;
            }
        }

        /// <summary>Deletes what was recorded. Whether it is on stays as it is.</summary>
        public void Clear()
        {
            lock (_fileLock)
            {
                if (Directory.Exists(_dir))
                {
                    foreach (var f in new DirectoryInfo(_dir).EnumerateFiles("server-*"))
                    {
                        f.Delete();
                    }
                }
            }
            Interlocked.Exchange(ref _dropped, 0);
        }

        public void Dispose()
        {
            _queue.Writer.TryComplete();
            _writer.Wait(TimeSpan.FromSeconds(2));
            _stop.Cancel();
        }
    }

    /// <summary>Feeds the application's own log into debug mode: warnings and errors always (in memory), the rest while it is on.</summary>
    [ProviderAlias("GloveboxDebug")]
    public sealed class DebugLoggerProvider : ILoggerProvider
    {
        private readonly DebugMode _debug;
        public DebugLoggerProvider(DebugMode debug) { _debug = debug; }
        public ILogger CreateLogger(string categoryName) => new Writer(_debug, categoryName);
        public void Dispose()
        {
        }

        private sealed class Writer : ILogger
        {
            private readonly DebugMode _debug;
            private readonly string _source;
            private readonly bool _framework;

            public Writer(DebugMode debug, string category)
            {
                _debug = debug;
                _source = category[(category.LastIndexOf('.') + 1)..];
                _framework = category.StartsWith("Microsoft", StringComparison.Ordinal) || category.StartsWith("System", StringComparison.Ordinal);
            }

            public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;
            public bool IsEnabled(LogLevel level) => level >= LogLevel.Warning || (_debug.On && level >= LogLevel.Information && !_framework);

            public void Log<TState>(LogLevel level, EventId eventId, TState state, Exception? exception, Func<TState, Exception?, string> formatter)
            {
                if (!IsEnabled(level))
                {
                    return;
                }
                string text = formatter(state, exception);
                if (exception != null)
                {
                    text += $" | {exception}";
                }
                if (level >= LogLevel.Warning)
                {
                    _debug.Problem(level == LogLevel.Warning ? "WARN" : "ERROR", _source, text);
                }
                _debug.Log(level >= LogLevel.Error ? "error" : level == LogLevel.Warning ? "warn" : "log", $"{_source}: {text}");
            }
        }
    }
}
