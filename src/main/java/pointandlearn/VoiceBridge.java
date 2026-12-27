package pointandlearn;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.google.gson.annotations.SerializedName;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

// starts voice/voice_helper.ps1 (windows speech, offline) like PythonBridge starts app.py
// helper -> java: json lines (heard a word, mic level, errors)
// java -> helper: SAY <text>, NOW <text>, HUSH, RATE <n>, LISTEN ON/OFF
public class VoiceBridge implements AutoCloseable {

    public static final int MAX_SAY_LENGTH = 1500;

    // runs on reader thread NOT swing thread
    public interface Listener {
        // mic = name of the microphone the helper listens to ("" = none)
        void onVoiceReady(boolean listening, boolean speaking, String recognizer, String voice, String mic);

        // justSaid = words the app itself said in the last 2 s, the mic hears those too
        void onHeard(String text, double confidence, String grammar, boolean whileSpeaking, String justSaid);

        void onMicLevel(int level);

        void onVoiceMessage(String message, boolean error);

        // windows says the mic has a problem: NoSignal (no sound at all), TooSoft, TooNoisy...
        default void onMicProblem(String problem) {
        }
    }

    // 1 json line, gson fills it
    static class VoiceMessage {
        String type;
        String message;
        String mic;
        String text;
        double confidence;
        String grammar;
        @SerializedName("while_speaking")
        boolean whileSpeaking;
        String said;
        boolean listening;
        boolean speaking;
        String recognizer;
        String voice;
        int value;
        String problem;
    }

    private final File projectDir;
    private final Listener listener;
    private final Gson gson = new Gson();

    private volatile Process process;
    private volatile boolean running;
    private BufferedWriter toHelper;
    private ExecutorService writer;

    public VoiceBridge(File projectDir, Listener listener) {
        this.projectDir = projectDir;
        this.listener = listener;
    }

    // listen = mic on now, ignoreTalk = dictation filter (see VoiceCommands)
    public synchronized void start(boolean listen, boolean ignoreTalk, int rate) throws IOException {
        if (running) {
            return;
        }
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            throw new IOException("Voice needs Windows (it uses the speech built into Windows).");
        }
        File script = new File(projectDir, "voice/voice_helper.ps1");
        if (!script.isFile()) {
            throw new IOException("Can't find " + script.getAbsolutePath());
        }
        List<String> command = new ArrayList<>(List.of(findPowerShell(), "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass", "-File", script.getAbsolutePath(),
                "-Words", VoiceCommands.vocabulary(), "-Rate", String.valueOf(rate)));
        if (!listen) {
            command.add("-NoListen");
        }
        if (!ignoreTalk) {
            command.add("-NoDictation");
        }
        // which mic: auto (default, skips virtual ones), "default", or part of a mic's name
        String mic = System.getenv("POINTLEARN_MIC");
        if (mic != null && !mic.isBlank()) {
            command.add("-Mic");
            command.add(mic.trim());
        }
        try {
            process = new ProcessBuilder(command).directory(projectDir).start();
        } catch (IOException e) {
            AppLog.error("couldnt start voice helper: " + String.join(" ", command), e);
            throw new IOException("Couldn't start the voice helper: " + e.getMessage(), e);
        }
        AppLog.info("started voice helper: " + String.join(" ", command));
        running = true;
        toHelper = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        writer = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "voice-writer");
            t.setDaemon(true);
            return t;
        });

        Process started = process;
        Thread reader = new Thread(() -> readLoop(started), "voice-stdout");
        reader.setDaemon(true);
        reader.start();
        Thread errors = new Thread(() -> drainStderr(started), "voice-stderr");
        errors.setDaemon(true);
        errors.start();
    }

    public boolean isRunning() {
        return running && process != null && process.isAlive();
    }

    // read text out loud (queued after whatever its saying now)
    public void say(String text) {
        String line = oneLine(text);
        if (!line.isEmpty()) {
            send("SAY " + line);
        }
    }

    // read it out right now, whatever its saying gets cut off.
    // 3 2 1 go has to be on time: queued up, every number took 1.3 s, so "go" came 2 s late (12/27)
    public void sayNow(String text) {
        String line = oneLine(text);
        if (!line.isEmpty()) {
            send("NOW " + line);
        }
    }

    // stop talking + forget the queue
    public void hush() {
        send("HUSH");
    }

    public void setRate(int rate) {
        send("RATE " + rate);
    }

    public void setListening(boolean on) {
        send(on ? "LISTEN ON" : "LISTEN OFF");
    }

    // writes on its own thread so swing never waits on the pipe
    private synchronized void send(String line) {
        if (!isRunning() || writer == null) {
            return;
        }
        BufferedWriter out = toHelper;
        writer.submit(() -> {
            try {
                out.write(line);
                out.newLine();
                out.flush();
            } catch (IOException e) {
                AppLog.warn("couldnt send to voice helper: " + e.getMessage());
            }
        });
    }

    // helper reads 1 command per line, so no newlines inside the text
    static String oneLine(String text) {
        if (text == null) {
            return "";
        }
        String s = text.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s+", " ").trim();
        return s.length() > MAX_SAY_LENGTH ? s.substring(0, MAX_SAY_LENGTH) : s;
    }

    private void readLoop(Process p) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (running && p == process && (line = in.readLine()) != null) {
                handleLine(line);
            }
        } catch (IOException e) {
            if (running && p == process) {
                AppLog.error("lost connection to voice helper", e);
            }
        }
        if (running && p == process) {
            running = false;
            String code = "";
            try {
                if (p.waitFor(2, TimeUnit.SECONDS)) {
                    code = " (exit code " + p.exitValue() + ")";
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            listener.onVoiceMessage("Voice helper stopped" + code + ". Details in logs/pointandlearn.log", true);
        }
    }

    private void drainStderr(Process p) {
        try (BufferedReader err = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = err.readLine()) != null) {
                AppLog.warn("[voice] " + line); // powershell errors end up here
            }
        } catch (IOException ignored) {
            // done
        }
    }

    void handleLine(String line) {
        if (line.isEmpty() || line.charAt(0) != '{') {
            if (!line.isBlank()) {
                AppLog.warn("[voice stdout, not json] " + line);
            }
            return;
        }
        VoiceMessage msg;
        try {
            msg = gson.fromJson(line, VoiceMessage.class);
        } catch (JsonSyntaxException e) {
            AppLog.warn("bad json from voice helper, skipped: " + e.getMessage());
            return;
        }
        if (msg == null || msg.type == null) {
            return;
        }
        switch (msg.type) {
            case "ready" -> listener.onVoiceReady(msg.listening, msg.speaking, orEmpty(msg.recognizer),
                    orEmpty(msg.voice), orEmpty(msg.mic));
            case "heard" -> listener.onHeard(msg.text, msg.confidence, msg.grammar, msg.whileSpeaking,
                    orEmpty(msg.said));
            case "level" -> listener.onMicLevel(msg.value);
            case "signal" -> {
                AppLog.info("[voice] mic signal: " + msg.problem);
                listener.onMicProblem(orEmpty(msg.problem));
            }
            case "status" -> listener.onVoiceMessage(msg.message, false);
            case "error" -> listener.onVoiceMessage(msg.message, true);
            default -> { /* ignore unknown, like "listening" */ }
        }
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    // windows powershell 5.1 has System.Speech, pwsh 7 doesnt
    private static String findPowerShell() {
        String root = System.getenv("SystemRoot");
        if (root != null) {
            File ps = new File(root, "System32/WindowsPowerShell/v1.0/powershell.exe");
            if (ps.isFile()) {
                return ps.getAbsolutePath();
            }
        }
        return "powershell.exe";
    }

    // closing stdin makes the helper quit itself, destroy is backup
    @Override
    public synchronized void close() {
        running = false;
        if (writer != null) {
            writer.shutdownNow();
            writer = null;
        }
        if (process == null) {
            return;
        }
        try {
            process.getOutputStream().close();
            if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) {
                process.destroy();
                if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                }
            }
        } catch (IOException | InterruptedException e) {
            process.destroyForcibly();
        }
        process = null;
    }
}
