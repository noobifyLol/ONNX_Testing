# voice helper for point & learn
# listens for a few command words + reads text out loud, w/ the speech built into windows
# (System.Speech), so no downloads and it works offline
# started by VoiceBridge.java, same idea as vision_tracker/app.py:
#   stdout: 1 json line per event   {"type":"heard","text":"start","confidence":0.91,...}
#   stdin:  1 command per line      SAY <text> | HUSH | RATE <-10..10> | LISTEN ON | LISTEN OFF
# quits by itself when java closes stdin
#
# test w/o a mic: -InputWav file.wav listens to a wav file instead and quits at the end
# -NoDictation: only the command words, hears them better but talking can set them off
param(
    [string]$Words = "start,end",
    [string]$InputWav = "",
    [int]$Rate = 0,
    [switch]$NoListen,
    [switch]$NoDictation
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
using System.Text;
using System.Threading;
using System.Speech.Recognition;
using System.Speech.Synthesis;

public static class PointLearnVoice
{
    // ignore what we hear while talking + a bit after, or it hears itself say "start"
    const double EchoWindowMs = 800;
    const int LevelEveryMs = 250;

    static readonly object OutLock = new object();
    static TextWriter Out;
    static SpeechSynthesizer Synth;
    static SpeechRecognitionEngine Engine;
    static volatile bool Speaking;
    static long LastSpeechEndTicks;
    static long LastLevelTicks;
    static bool Listening;
    static readonly Dictionary<string, long> LastProblem = new Dictionary<string, long>();
    static readonly ManualResetEvent WavDone = new ManualResetEvent(false);
    public static bool UseDictation = true;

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
                + ",\"voice\":" + Json(voiceName) + "}");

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
            Engine.SetInputToDefaultAudioDevice(); // throws if theres no mic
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

    static void OnRecognized(object sender, SpeechRecognizedEventArgs e)
    {
        double sinceSpeech = (DateTime.UtcNow.Ticks - Interlocked.Read(ref LastSpeechEndTicks)) / 10000.0;
        bool echo = Speaking || sinceSpeech < EchoWindowMs;
        string grammar = e.Result.Grammar == null ? "" : e.Result.Grammar.Name;
        Emit("{\"type\":\"heard\",\"text\":" + Json(e.Result.Text)
                + ",\"confidence\":" + e.Result.Confidence.ToString("0.00", CultureInfo.InvariantCulture)
                + ",\"grammar\":" + Json(grammar)
                + ",\"while_speaking\":" + Bool(echo) + "}");
    }

    static void OnLevel(object sender, AudioLevelUpdatedEventArgs e)
    {
        long now = DateTime.UtcNow.Ticks;
        if ((now - LastLevelTicks) / 10000 < LevelEveryMs) return;
        LastLevelTicks = now;
        Emit("{\"type\":\"level\",\"value\":" + e.AudioLevel + "}");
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
exit [PointLearnVoice]::Run($Words, $InputWav, $Rate, [bool]$NoListen)
