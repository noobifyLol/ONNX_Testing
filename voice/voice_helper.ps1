# voice helper for point & learn
# listens for a few command words + reads text out loud, w/ the speech built into windows
# (System.Speech), so no downloads and it works offline
# started by VoiceBridge.java, same idea as vision_tracker/app.py:
#   stdout: 1 json line per event   {"type":"heard","text":"start","confidence":0.91,...}
#   stdin:  1 command per line      SAY <text> | NOW <text> | HUSH | RATE <-10..10> | LISTEN ON | LISTEN OFF
#           (NOW = cut off whatever its saying)
# quits by itself when java closes stdin
#
# test w/o a mic: -InputWav file.wav listens to a wav file instead and quits at the end
# -NoDictation: only the command words, hears them better but talking can set them off
# -Mic: auto (default) = windows' default mic, unless that looks like a virtual one (a vr headset's,
#       12/20 laptop test: "Headset Microphone (Oculus Virtual Audio Device)" sent no sound at all),
#       then the real built-in mic. "default" = always windows' default. anything else = part of a mic name
param(
    [string]$Words = "start,end",
    [string]$InputWav = "",
    [int]$Rate = 0,
    [switch]$NoListen,
    [switch]$NoDictation,
    [string]$Mic = "auto"
)
$ErrorActionPreference = "Stop"

Add-Type -AssemblyName System.Speech
$speechDll = [System.Speech.Synthesis.SpeechSynthesizer].Assembly.Location

# C# bc .net events + threads are way easier there than in powershell
# (windows powershell 5.1 compiles this w/ C# 5, so no $"" strings or ?. )
Add-Type -ReferencedAssemblies $speechDll -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Speech.AudioFormat;
using System.Speech.Recognition;
using System.Speech.Synthesis;

// windows core audio, just to get the default mic's name
[ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
class PlvDeviceEnumerator {}

[Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IPlvDeviceEnumerator
{
    int NotUsed();
    [PreserveSig] int GetDefaultAudioEndpoint(int dataFlow, int role, out IPlvDevice device);
}

[Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IPlvDevice
{
    int NotUsed();
    [PreserveSig] int OpenPropertyStore(int access, out IPlvPropertyStore store);
}

[Guid("886d8eeb-8cf2-4446-8d02-cdba1dbdcf99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IPlvPropertyStore
{
    int GetCount(out int count);
    int GetAt(int index, out PlvPropertyKey key);
    [PreserveSig] int GetValue(ref PlvPropertyKey key, out PlvPropVariant value);
}

[StructLayout(LayoutKind.Sequential)]
struct PlvPropertyKey { public Guid FormatId; public int PropertyId; }

[StructLayout(LayoutKind.Explicit)]
struct PlvPropVariant { [FieldOffset(0)] public short Type; [FieldOffset(8)] public IntPtr Pointer; }

// records 1 mic w/ the old winmm waveIn api and hands the sound to the recognizer as a stream.
// System.Speech can only open windows' default mic by itself
public class PlvMicStream : Stream
{
    [StructLayout(LayoutKind.Sequential, Pack = 2)]
    struct WaveFormat { public short Tag; public short Channels; public int SampleRate; public int BytesPerSecond; public short BlockAlign; public short Bits; public short ExtraSize; }

    [StructLayout(LayoutKind.Sequential)]
    struct WaveHeader { public IntPtr Data; public int BufferLength; public int BytesRecorded; public IntPtr User; public int Flags; public int Loops; public IntPtr Next; public IntPtr Reserved; }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    public struct WaveInCaps { public short Mid; public short Pid; public int DriverVersion; [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string Name; public int Formats; public short Channels; public short Reserved; }

    [DllImport("winmm.dll")] public static extern int waveInGetNumDevs();
    [DllImport("winmm.dll", CharSet = CharSet.Unicode, EntryPoint = "waveInGetDevCapsW")] public static extern int waveInGetDevCaps(IntPtr id, ref WaveInCaps caps, int size);
    [DllImport("winmm.dll")] static extern int waveInOpen(out IntPtr handle, int id, ref WaveFormat format, IntPtr callback, IntPtr instance, int flags);
    [DllImport("winmm.dll")] static extern int waveInPrepareHeader(IntPtr handle, IntPtr header, int size);
    [DllImport("winmm.dll")] static extern int waveInAddBuffer(IntPtr handle, IntPtr header, int size);
    [DllImport("winmm.dll")] static extern int waveInStart(IntPtr handle);

    public const int Rate = 16000;
    const int BufferMs = 100;
    const int BufferCount = 8;
    const int Done = 1; // WHDR_DONE

    readonly object gate = new object();
    readonly Queue<byte[]> chunks = new Queue<byte[]>();
    readonly IntPtr[] headers = new IntPtr[BufferCount];
    readonly IntPtr[] buffers = new IntPtr[BufferCount];
    readonly int headerSize;
    readonly int flagsAt;
    readonly int recordedAt;
    IntPtr handle;
    byte[] current;
    int currentPos;
    volatile bool open = true;

    // 0-100 loudness of each 100 ms, windows doesnt send level events for a stream
    public static Action<int> OnLevel;

    public PlvMicStream(int device)
    {
        WaveFormat f = new WaveFormat();
        f.Tag = 1; // pcm
        f.Channels = 1;
        f.SampleRate = Rate;
        f.Bits = 16;
        f.BlockAlign = 2;
        f.BytesPerSecond = Rate * 2;
        int r = waveInOpen(out handle, device, ref f, IntPtr.Zero, IntPtr.Zero, 0);
        if (r != 0) throw new InvalidOperationException("couldn't open the microphone (waveIn error " + r + ")");
        headerSize = Marshal.SizeOf(typeof(WaveHeader));
        flagsAt = (int) Marshal.OffsetOf(typeof(WaveHeader), "Flags");
        recordedAt = (int) Marshal.OffsetOf(typeof(WaveHeader), "BytesRecorded");
        int bytes = Rate * 2 * BufferMs / 1000;
        for (int i = 0; i < BufferCount; i++)
        {
            buffers[i] = Marshal.AllocHGlobal(bytes);
            WaveHeader h = new WaveHeader();
            h.Data = buffers[i];
            h.BufferLength = bytes;
            headers[i] = Marshal.AllocHGlobal(headerSize);
            Marshal.StructureToPtr(h, headers[i], false);
            waveInPrepareHeader(handle, headers[i], headerSize);
            waveInAddBuffer(handle, headers[i], headerSize);
        }
        r = waveInStart(handle);
        if (r != 0) throw new InvalidOperationException("couldn't start the microphone (waveIn error " + r + ")");
        Thread pump = new Thread(Pump);
        pump.IsBackground = true;
        pump.Start();
    }

    // full buffers -> queue -> back to windows to fill again
    void Pump()
    {
        while (open)
        {
            bool any = false;
            for (int i = 0; i < BufferCount; i++)
            {
                int flags = Marshal.ReadInt32(headers[i], flagsAt);
                if ((flags & Done) == 0) continue;
                any = true;
                int n = Marshal.ReadInt32(headers[i], recordedAt);
                if (n > 0)
                {
                    byte[] chunk = new byte[n];
                    Marshal.Copy(buffers[i], chunk, 0, n);
                    Action<int> report = OnLevel;
                    if (report != null) report(Loudness(chunk));
                    lock (gate)
                    {
                        chunks.Enqueue(chunk);
                        if (chunks.Count > 50) chunks.Dequeue(); // recognizer stuck, drop old sound
                        Monitor.PulseAll(gate);
                    }
                }
                Marshal.WriteInt32(headers[i], flagsAt, flags & ~Done);
                waveInAddBuffer(handle, headers[i], headerSize);
            }
            if (!any) Thread.Sleep(10);
        }
    }

    // rms in dB: -60 dB (quiet room) = 0 .. 0 dB (as loud as it goes) = 100
    public static int Loudness(byte[] pcm16)
    {
        double sum = 0;
        int samples = pcm16.Length / 2;
        for (int i = 0; i + 1 < pcm16.Length; i += 2)
        {
            short v = (short) (pcm16[i] | (pcm16[i + 1] << 8));
            sum += (double) v * v;
        }
        if (samples == 0) return 0;
        double rms = Math.Sqrt(sum / samples) / 32768.0;
        double db = 20 * Math.Log10(Math.Max(rms, 1e-6));
        return (int) Math.Max(0, Math.Min(100, (db + 60) * 100 / 60));
    }

    // waits for sound, the recognizer reads on its own thread
    public override int Read(byte[] buffer, int offset, int count)
    {
        int done = 0;
        lock (gate)
        {
            while (done < count)
            {
                if (current == null || currentPos >= current.Length)
                {
                    while (chunks.Count == 0 && open) Monitor.Wait(gate);
                    if (chunks.Count == 0) break;
                    current = chunks.Dequeue();
                    currentPos = 0;
                }
                int n = Math.Min(count - done, current.Length - currentPos);
                Buffer.BlockCopy(current, currentPos, buffer, offset + done, n);
                currentPos += n;
                done += n;
            }
        }
        return done;
    }

    // a live stream: no length, no seeking (what System.Speech wants from one)
    public override bool CanRead { get { return true; } }
    public override bool CanSeek { get { return false; } }
    public override bool CanWrite { get { return false; } }
    public override long Length { get { return -1L; } }
    public override long Position { get { return 0L; } set { } }
    public override long Seek(long offset, SeekOrigin origin) { return 0L; }
    public override void SetLength(long value) { }
    public override void Write(byte[] buffer, int offset, int count) { throw new NotSupportedException(); }
    public override void Flush() { }
}

public static class PointLearnVoice
{
    // ignore what we hear while talking + a bit after, or it hears itself say "start"
    const double EchoWindowMs = 800;
    // words we said this long ago or less go along with "heard", java checks if its just our own voice
    const double SaidWindowMs = 2000;
    const int LevelEveryMs = 250;

    static readonly object OutLock = new object();
    static TextWriter Out;
    static SpeechSynthesizer Synth;
    static SpeechRecognitionEngine Engine;
    static volatile bool Speaking;
    static long LastSpeechEndTicks;
    static readonly Queue<KeyValuePair<long, string>> Said = new Queue<KeyValuePair<long, string>>();
    static long LastLevelTicks;
    static bool Listening;
    static readonly Dictionary<string, long> LastProblem = new Dictionary<string, long>();
    static readonly ManualResetEvent WavDone = new ManualResetEvent(false);
    public static bool UseDictation = true;
    public static string MicChoice = "auto";
    static string MicName = "";
    static PlvMicStream MicStream;
    // names of mics that are really software (vr headsets, audio routing apps), often silent
    static readonly string[] VirtualMics = { "oculus", "virtual", "vb-audio", "cable output", "voicemeeter", "steam streaming" };

    public static int Run(string wordsCsv, string inputWav, int rate, bool noListen)
    {
        Out = new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false));
        ((StreamWriter) Out).AutoFlush = true;
        bool wavMode = !string.IsNullOrEmpty(inputWav);

        string voiceName = "";
        if (!wavMode)
        {
            try
            {
                Synth = new SpeechSynthesizer();
                Synth.SetOutputToDefaultAudioDevice();
                Synth.Rate = Clamp(rate, -10, 10);
                Synth.StateChanged += OnSynthState;
                Synth.SpeakProgress += OnSpokenWord;
                voiceName = Synth.Voice.Name;
            }
            catch (Exception e)
            {
                Synth = null;
                Error("Can't read out loud: " + e.Message);
            }
        }

        string recognizerName = "";
        try
        {
            recognizerName = SetUpRecognizer(wordsCsv, inputWav);
        }
        catch (Exception e)
        {
            Engine = null;
            Error("Voice commands don't work: " + e.Message);
        }

        if (Engine != null && (wavMode || !noListen))
        {
            StartListening();
        }

        Emit("{\"type\":\"ready\",\"listening\":" + Bool(Listening)
                + ",\"speaking\":" + Bool(Synth != null)
                + ",\"recognizer\":" + Json(recognizerName)
                + ",\"voice\":" + Json(voiceName)
                + ",\"mic\":" + Json(MicName) + "}");

        if (wavMode)
        {
            WavDone.WaitOne(TimeSpan.FromSeconds(60));
            return 0;
        }

        ReadCommands();
        // java closed stdin = quit. windows speech takes ~6 s to clean up nicely
        // (cancel, dispose, exit), so just end the process, the os lets go of the mic + speakers
        try { Out.Flush(); } catch (Exception) { }
        System.Diagnostics.Process.GetCurrentProcess().Kill();
        return 0;
    }

    static string SetUpRecognizer(string wordsCsv, string inputWav)
    {
        RecognizerInfo info = PickRecognizer();
        if (info == null)
        {
            throw new InvalidOperationException("no English speech recognizer is installed. "
                    + "Add English (United States) speech in Settings > Time & language > Speech");
        }
        Engine = new SpeechRecognitionEngine(info);

        // the command words
        List<string> words = new List<string>();
        foreach (string w in wordsCsv.Split(','))
        {
            string t = w.Trim().ToLowerInvariant();
            if (t.Length > 0 && !words.Contains(t)) words.Add(t);
        }
        GrammarBuilder gb = new GrammarBuilder(new Choices(words.ToArray()));
        gb.Culture = info.Culture;
        Grammar commands = new Grammar(gb);
        commands.Name = "commands";
        Engine.LoadGrammar(commands);

        // dictation catches everything else people say, so a sentence like
        // "lets start the movie" comes back as that sentence and not as "start".
        // downside: a lone "end" often comes back as "and", java maps that back
        if (UseDictation)
        {
            try
            {
                DictationGrammar dictation = new DictationGrammar();
                dictation.Name = "dictation";
                Engine.LoadGrammar(dictation);
            }
            catch (Exception e)
            {
                Status("dictation filter not available: " + e.Message);
            }
        }

        if (string.IsNullOrEmpty(inputWav))
        {
            SetUpMic();
        }
        else
        {
            Engine.SetInputToWaveFile(inputWav);
        }

        Engine.SpeechRecognized += OnRecognized;
        Engine.AudioLevelUpdated += OnLevel;
        Engine.AudioSignalProblemOccurred += OnSignalProblem;
        Engine.RecognizeCompleted += delegate { WavDone.Set(); };
        return info.Description;
    }

    // windows' default mic, unless it looks virtual (or -Mic names another one): then record that one ourselves
    static void SetUpMic()
    {
        string defaultName = DefaultMicName();
        string choice = (MicChoice ?? "auto").Trim().ToLowerInvariant();
        if (choice == "default" || (choice == "auto" && defaultName.Length > 0 && !LooksVirtual(defaultName)))
        {
            Engine.SetInputToDefaultAudioDevice(); // throws if theres no mic
            MicName = defaultName;
            return;
        }
        int best = -1;
        int bestScore = 0;
        string bestName = "";
        int count = PlvMicStream.waveInGetNumDevs();
        for (int i = 0; i < count; i++)
        {
            PlvMicStream.WaveInCaps caps = new PlvMicStream.WaveInCaps();
            if (PlvMicStream.waveInGetDevCaps((IntPtr) i, ref caps, Marshal.SizeOf(typeof(PlvMicStream.WaveInCaps))) != 0) continue;
            string name = caps.Name ?? "";
            string lower = name.ToLowerInvariant();
            int score;
            if (choice != "auto") score = lower.Contains(choice) ? 10 : 0;
            else if (LooksVirtual(name)) score = 0;
            else if (lower.Contains("array")) score = 3;   // laptop built-in mics
            else if (lower.Contains("mic")) score = 2;
            else score = 1;
            if (score > bestScore)
            {
                best = i;
                bestScore = score;
                bestName = name;
            }
        }
        if (best < 0)
        {
            Status("no other microphone found, using windows' default: " + defaultName);
            Engine.SetInputToDefaultAudioDevice();
            MicName = defaultName;
            return;
        }
        PlvMicStream.OnLevel = EmitLevel;
        MicStream = new PlvMicStream(best);
        Engine.SetInputToAudioStream(MicStream,
                new SpeechAudioFormatInfo(PlvMicStream.Rate, AudioBitsPerSample.Sixteen, AudioChannel.Mono));
        MicName = bestName.Trim(); // windows cuts these names at 31 letters
        if (defaultName.Length > 0)
        {
            Status("windows' default mic \"" + defaultName + "\" looks virtual, listening to \"" + MicName + "\" instead");
        }
    }

    static bool LooksVirtual(string name)
    {
        string lower = name.ToLowerInvariant();
        foreach (string v in VirtualMics)
        {
            if (lower.Contains(v)) return true;
        }
        return false;
    }

    // "" if windows has no default mic or the lookup fails
    static string DefaultMicName()
    {
        try
        {
            IPlvDeviceEnumerator devices = (IPlvDeviceEnumerator) new PlvDeviceEnumerator();
            IPlvDevice device;
            if (devices.GetDefaultAudioEndpoint(1, 0, out device) != 0 || device == null) return ""; // capture, console
            IPlvPropertyStore store;
            if (device.OpenPropertyStore(0, out store) != 0) return "";
            PlvPropertyKey friendlyName = new PlvPropertyKey();
            friendlyName.FormatId = new Guid("a45c254e-df1c-4efd-8020-67d146a850e0");
            friendlyName.PropertyId = 14;
            PlvPropVariant value;
            if (store.GetValue(ref friendlyName, out value) != 0 || value.Pointer == IntPtr.Zero) return "";
            return Marshal.PtrToStringUni(value.Pointer) ?? "";
        }
        catch (Exception)
        {
            return "";
        }
    }

    // same language as windows if its english, else any english one
    static RecognizerInfo PickRecognizer()
    {
        RecognizerInfo english = null;
        foreach (RecognizerInfo r in SpeechRecognitionEngine.InstalledRecognizers())
        {
            if (r.Culture.Equals(CultureInfo.CurrentUICulture) && r.Culture.TwoLetterISOLanguageName == "en")
            {
                return r;
            }
            if (english == null && r.Culture.TwoLetterISOLanguageName == "en")
            {
                english = r;
            }
        }
        return english;
    }

    static void StartListening()
    {
        if (Engine == null || Listening) return;
        try
        {
            Engine.RecognizeAsync(RecognizeMode.Multiple);
            Listening = true;
        }
        catch (Exception e)
        {
            Error("Couldn't start listening: " + e.Message);
        }
    }

    static void StopListening()
    {
        if (Engine == null || !Listening) return;
        Engine.RecognizeAsyncCancel();
        Listening = false;
    }

    static void ReadCommands()
    {
        TextReader input = new StreamReader(Console.OpenStandardInput(), new UTF8Encoding(false));
        string line;
        while ((line = input.ReadLine()) != null)
        {
            try
            {
                if (line.StartsWith("SAY "))
                {
                    string text = line.Substring(4).Trim();
                    if (Synth != null && text.Length > 0)
                    {
                        Speaking = true; // set now, the event comes a bit later
                        Synth.SpeakAsync(text);
                    }
                }
                else if (line.StartsWith("NOW "))
                {
                    string text = line.Substring(4).Trim();
                    if (Synth != null && text.Length > 0)
                    {
                        Synth.SpeakAsyncCancelAll();
                        Speaking = true;
                        Synth.SpeakAsync(text);
                    }
                }
                else if (line == "HUSH")
                {
                    if (Synth != null) Synth.SpeakAsyncCancelAll();
                }
                else if (line.StartsWith("RATE "))
                {
                    int r;
                    if (Synth != null && int.TryParse(line.Substring(5).Trim(), out r)) Synth.Rate = Clamp(r, -10, 10);
                }
                else if (line == "LISTEN ON")
                {
                    StartListening();
                    Emit("{\"type\":\"listening\",\"on\":" + Bool(Listening) + "}");
                }
                else if (line == "LISTEN OFF")
                {
                    StopListening();
                    Emit("{\"type\":\"listening\",\"on\":false}");
                }
            }
            catch (Exception e)
            {
                Error("Voice helper: " + e.Message);
            }
        }
    }

    // ------------------------------------------------------------------ events

    static void OnSynthState(object sender, System.Speech.Synthesis.StateChangedEventArgs e)
    {
        if (e.State == SynthesizerState.Speaking)
        {
            Speaking = true;
        }
        else
        {
            Speaking = false;
            Interlocked.Exchange(ref LastSpeechEndTicks, DateTime.UtcNow.Ticks);
        }
    }

    // every word as the voice gets to it
    static void OnSpokenWord(object sender, SpeakProgressEventArgs e)
    {
        lock (Said)
        {
            Said.Enqueue(new KeyValuePair<long, string>(DateTime.UtcNow.Ticks, e.Text));
        }
    }

    static string JustSaid()
    {
        long oldest = DateTime.UtcNow.Ticks - (long) (SaidWindowMs * 10000);
        lock (Said)
        {
            while (Said.Count > 0 && Said.Peek().Key < oldest) Said.Dequeue();
            StringBuilder sb = new StringBuilder();
            foreach (KeyValuePair<long, string> word in Said) sb.Append(sb.Length == 0 ? "" : " ").Append(word.Value);
            return sb.ToString();
        }
    }

    static void OnRecognized(object sender, SpeechRecognizedEventArgs e)
    {
        double sinceSpeech = (DateTime.UtcNow.Ticks - Interlocked.Read(ref LastSpeechEndTicks)) / 10000.0;
        bool echo = Speaking || sinceSpeech < EchoWindowMs;
        string grammar = e.Result.Grammar == null ? "" : e.Result.Grammar.Name;
        Emit("{\"type\":\"heard\",\"text\":" + Json(e.Result.Text)
                + ",\"confidence\":" + e.Result.Confidence.ToString("0.00", CultureInfo.InvariantCulture)
                + ",\"grammar\":" + Json(grammar)
                + ",\"while_speaking\":" + Bool(echo)
                + ",\"said\":" + Json(JustSaid()) + "}");
    }

    static void OnLevel(object sender, AudioLevelUpdatedEventArgs e)
    {
        EmitLevel(e.AudioLevel);
    }

    static void EmitLevel(int level)
    {
        long now = DateTime.UtcNow.Ticks;
        if ((now - LastLevelTicks) / 10000 < LevelEveryMs) return;
        LastLevelTicks = now;
        Emit("{\"type\":\"level\",\"value\":" + level + "}");
    }

    // TooNoisy, TooSoft, NoSignal ... max 1 per kind every 10 s
    static void OnSignalProblem(object sender, AudioSignalProblemOccurredEventArgs e)
    {
        string kind = e.AudioSignalProblem.ToString();
        long now = DateTime.UtcNow.Ticks;
        lock (LastProblem)
        {
            long last;
            if (LastProblem.TryGetValue(kind, out last) && (now - last) / 10000 < 10000) return;
            LastProblem[kind] = now;
        }
        Emit("{\"type\":\"signal\",\"problem\":" + Json(kind) + "}");
    }

    // ------------------------------------------------------------------ output

    static void Status(string message)
    {
        Emit("{\"type\":\"status\",\"message\":" + Json(message) + "}");
    }

    static void Error(string message)
    {
        Emit("{\"type\":\"error\",\"message\":" + Json(message) + "}");
    }

    static void Emit(string jsonLine)
    {
        lock (OutLock)
        {
            try { Out.WriteLine(jsonLine); } catch (Exception) { }
        }
    }

    static string Bool(bool b)
    {
        return b ? "true" : "false";
    }

    static int Clamp(int v, int lo, int hi)
    {
        return Math.Max(lo, Math.Min(hi, v));
    }

    static string Json(string s)
    {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        foreach (char c in s)
        {
            switch (c)
            {
                case '"': sb.Append("\\\""); break;
                case '\\': sb.Append("\\\\"); break;
                case '\n': sb.Append("\\n"); break;
                case '\r': sb.Append("\\r"); break;
                case '\t': sb.Append("\\t"); break;
                default:
                    if (c < ' ') sb.Append("\\u").Append(((int) c).ToString("x4"));
                    else sb.Append(c);
                    break;
            }
        }
        return sb.Append('"').ToString();
    }
}
'@

[PointLearnVoice]::UseDictation = -not $NoDictation
[PointLearnVoice]::MicChoice = $Mic
exit [PointLearnVoice]::Run($Words, $InputWav, $Rate, [bool]$NoListen)
