package pointandlearn;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import javax.swing.text.JTextComponent;
import net.sourceforge.tess4j.TesseractException;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Image;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

// main window, camera / notebook / settings tabs
public class AppWindow extends JFrame implements SelectionController.Listener, PythonBridge.Listener,
        VoiceBridge.Listener {

    private static final int MAX_RECENT = 12;
    private static final Color ERROR_COLOR = new Color(200, 50, 50);
    private static final Color OK_COLOR = new Color(30, 120, 60);
    // big start/end button: green start, orange wait, red end
    private static final Color START_COLOR = new Color(25, 135, 60);
    private static final Color WAIT_COLOR = new Color(205, 125, 0);
    private static final Color END_COLOR = new Color(195, 40, 40);

    private final VocabNotebook notebook;
    private final Path settingsFile;
    private final SelectionController selection = new SelectionController(this);
    private final CameraPanel cameraPanel = new CameraPanel(selection);
    private final OcrBridge ocr;                              // reads handwriting too
    private final TextReader textReader = new TextReader();   // tesseract, backup if ocr.py isnt there
    private volatile boolean usedBackupReader;
    private final DictionaryClient dictionary = new DictionaryClient();
    private final PythonBridge bridge;
    private final VoiceBridge voice;

    // ocr + http are slow so not on swing thread
    private final ExecutorService ocrWorker = Executors.newSingleThreadExecutor(daemon("ocr"));
    private final ExecutorService lookupWorker = Executors.newSingleThreadExecutor(daemon("lookup"));

    // ~30 frames a sec, only queue 1 repaint at a time
    private final AtomicBoolean frameQueued = new AtomicBoolean(false);
    private volatile BufferedImage pendingFrame;
    private volatile PointResult pendingPoint;

    // Sidebar
    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel wordLabel = new JLabel("Point at a word");
    private final JLabel posLabel = new JLabel(" ");
    private final JTextArea definitionArea = new JTextArea();
    private final JPanel choicesPanel = new JPanel(new GridLayout(0, 3, 4, 4));
    private final JLabel choicesTitle = new JLabel("Click a word for its meaning:");
    private final JLabel cropPreview = new JLabel();
    // 12/20: saying start/end didnt work on the laptop, so a big button + the space bar do the same
    private final JButton startButton = new JButton();
    private final JButton saveButton = new JButton("Save to notebook");
    private final JTextField manualField = new JTextField();
    private final DefaultListModel<String> recentModel = new DefaultListModel<>();
    private final JLabel fpsLabel = new JLabel(" ");
    private final JLabel voiceLabel = new JLabel("Voice: off");

    // Notebook tab
    private final DefaultTableModel tableModel = new DefaultTableModel(new Object[]{"Word", "Definition", "Date"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable table = new JTable(tableModel);
    private final JTabbedPane tabs = new JTabbedPane();

    // Settings tab
    // The user chooses how long the countdown lasts in Settings.
    private final JSpinner countdownSpinner = new JSpinner(new SpinnerNumberModel(3, 1, 60, 1));
    private final JSpinner drawingSpinner = new JSpinner(new SpinnerNumberModel(3, 1, 15, 1));
    private final JCheckBox gestureBox = new JCheckBox("Start a selection with a gesture (make a fist, then open your hand)");
    private final JCheckBox endsByItselfBox = new JCheckBox("Stop drawing by itself (finger held still, circle closed or hand gone)");
    private final JCheckBox voiceCommandsBox = new JCheckBox("Voice commands: say \"start\" and \"end\" (uses the microphone)");
    private final JCheckBox readAloudBox = new JCheckBox("Read the text and messages out loud (+ beeps for your hand)");
    private final JCheckBox readMeaningBox = new JCheckBox("Also read the meaning of a pointed word (needs internet)");
    private final JCheckBox ignoreTalkBox = new JCheckBox("Ignore other talking (turn off if it keeps missing your commands in a quiet room)");
    private final JSpinner rateSpinner = new JSpinner(new SpinnerNumberModel(0, -10, 10, 1));

    private DictionaryClient.Definition currentDefinition;
    private boolean loadingSettings;

    // voice state, all on swing thread
    private boolean voiceWanted;            // startVoice() was called
    private boolean voiceStartedIgnoringTalk;
    private boolean recognizerAvailable;
    private boolean voiceListening;
    private boolean welcomed;
    private String lastSpoken = "";
    private String lastHeard = "";
    private int micLevel;
    private String micName = "";
    private boolean micSilent;        // windows says the mic sends no sound
    private boolean micSilentWarned;
    private boolean keyDown;          // space/esc/r/h held, dont repeat

    public AppWindow(VocabNotebook notebook, Path dataDir, File projectDir, List<String> helperArgs) {
        super("Point & Learn");
        this.notebook = notebook;
        this.settingsFile = dataDir.resolve("settings.properties");
        this.bridge = new PythonBridge(projectDir, helperArgs, this);
        this.voice = new VoiceBridge(projectDir, this);
        this.ocr = new OcrBridge(projectDir, message -> SwingUtilities.invokeLater(() -> setStatus(message, true,
                "The better text reader is not installed, so small print and handwriting come out wrong.")));

        tabs.addTab("Camera", buildCameraTab());
        tabs.addTab("Vocab notebook", buildNotebookTab());
        tabs.addTab("Settings", buildSettingsTab());
        setContentPane(tabs);

        loadSettings();
        refreshTable();
        installKeys();
        updateStartButton();
        if (!textReader.isReady()) {
            AppLog.warn("no eng.traineddata, so no backup reader (scripts/download_assets.py)");
        } else {
            AppLog.info("ocr data: " + textReader.getDataPath());
        }

        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdown();
            }
        });
        setSize(1200, 720);
        setMinimumSize(new Dimension(900, 560));
        setLocationRelativeTo(null);
    }

    // =================================================================== layout

    private JComponent buildCameraTab() {
        JPanel sidebar = new JPanel();
        sidebar.setLayout(new BoxLayout(sidebar, BoxLayout.Y_AXIS));
        sidebar.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        sidebar.setPreferredSize(new Dimension(360, 600));

        // big, colored, first thing on the screen. space bar does the same from anywhere
        startButton.setFont(startButton.getFont().deriveFont(Font.BOLD, 24f));
        startButton.setForeground(Color.WHITE);
        startButton.setContentAreaFilled(false);
        startButton.setOpaque(true);
        startButton.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(30, 30, 30), 2),
                BorderFactory.createEmptyBorder(14, 10, 14, 10)));
        startButton.setToolTipText("Space bar = Start / End. Esc = cancel. R = repeat. H = help.");
        startButton.addActionListener(e -> startOrEnd());
        startButton.setAlignmentX(Component.LEFT_ALIGNMENT);
        startButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 80));
        sidebar.add(startButton);
        JLabel keys = new JLabel("Space bar = Start / End    Esc = cancel    R = repeat");
        keys.setForeground(Color.GRAY);
        sidebar.add(row(keys, fpsLabel));
        statusLabel.setFont(statusLabel.getFont().deriveFont(12f));
        sidebar.add(left(statusLabel));
        voiceLabel.setFont(voiceLabel.getFont().deriveFont(12f));
        voiceLabel.setForeground(Color.GRAY);
        sidebar.add(left(voiceLabel));
        sidebar.add(Box.createVerticalStrut(10));

        wordLabel.setFont(wordLabel.getFont().deriveFont(Font.BOLD, 28f));
        posLabel.setFont(posLabel.getFont().deriveFont(Font.ITALIC, 14f));
        sidebar.add(left(wordLabel));
        sidebar.add(left(posLabel));
        sidebar.add(Box.createVerticalStrut(6));

        definitionArea.setLineWrap(true);
        definitionArea.setWrapStyleWord(true);
        definitionArea.setEditable(false);
        definitionArea.setFont(definitionArea.getFont().deriveFont(14f));
        definitionArea.setText("Press the space bar (or the Start button, or say \"start\"). "
                + "After 3-2-1-go, hold your finger still just under a word, or draw a circle around some text. "
                + "It stops by itself and reads the text out loud. You can hold the page with your other hand.\n\n"
                + "If it can't see your hand, it reads everything the camera sees.");
        JScrollPane defScroll = new JScrollPane(definitionArea);
        defScroll.setPreferredSize(new Dimension(330, 180));
        defScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        sidebar.add(defScroll);
        sidebar.add(Box.createVerticalStrut(6));

        choicesTitle.setVisible(false);
        choicesPanel.setVisible(false);
        choicesPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        sidebar.add(left(choicesTitle));
        sidebar.add(choicesPanel);

        saveButton.setEnabled(false);
        saveButton.addActionListener(e -> saveCurrentWord());
        sidebar.add(row(saveButton));

        cropPreview.setBorder(BorderFactory.createTitledBorder("What the camera read"));
        cropPreview.setPreferredSize(new Dimension(330, 90));
        cropPreview.setMaximumSize(new Dimension(Integer.MAX_VALUE, 90));
        cropPreview.setAlignmentX(Component.LEFT_ALIGNMENT);
        sidebar.add(cropPreview);
        sidebar.add(Box.createVerticalStrut(6));

        manualField.addActionListener(e -> lookUpManual());
        JButton manualButton = new JButton("Look up");
        manualButton.addActionListener(e -> lookUpManual());
        JPanel manual = new JPanel(new BorderLayout(4, 0));
        manual.add(new JLabel("Type a word: "), BorderLayout.WEST);
        manual.add(manualField, BorderLayout.CENTER);
        manual.add(manualButton, BorderLayout.EAST);
        manual.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        manual.setAlignmentX(Component.LEFT_ALIGNMENT);
        sidebar.add(manual);
        sidebar.add(Box.createVerticalStrut(8));

        sidebar.add(left(new JLabel("Recent words")));
        JList<String> recentList = new JList<>(recentModel);
        recentList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        recentList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                String word = recentList.getSelectedValue();
                if (word != null) {
                    lookUp(word, true, true);
                }
            }
        });
        JScrollPane recentScroll = new JScrollPane(recentList);
        recentScroll.setPreferredSize(new Dimension(330, 110));
        recentScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        sidebar.add(recentScroll);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(cameraPanel, BorderLayout.CENTER);
        panel.add(new JScrollPane(sidebar, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER), BorderLayout.EAST);
        return panel;
    }

    private JComponent buildNotebookTab() {
        table.setRowHeight(24);
        table.setAutoCreateRowSorter(false);
        table.setRowSorter(new TableRowSorter<>(tableModel));
        table.getColumnModel().getColumn(0).setPreferredWidth(140);
        table.getColumnModel().getColumn(1).setPreferredWidth(700);
        table.getColumnModel().getColumn(2).setPreferredWidth(100);

        JButton delete = new JButton("Delete");
        delete.addActionListener(e -> deleteSelectedRows());
        JButton export = new JButton("Export to CSV");
        export.addActionListener(e -> exportCsv());
        JLabel where = new JLabel("Saved (encrypted) in " + notebook.getFile().toAbsolutePath());
        where.setForeground(Color.GRAY);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT));
        buttons.add(delete);
        buttons.add(export);
        buttons.add(where);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(new JScrollPane(table), BorderLayout.CENTER);
        panel.add(buttons, BorderLayout.SOUTH);
        return panel;
    }

    private JComponent buildSettingsTab() {
        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(6, 6, 6, 6);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;

        JPasswordField newPassword = new JPasswordField(18);
        JPasswordField confirmPassword = new JPasswordField(18);
        JButton changePassword = new JButton("Change password");
        changePassword.addActionListener(e -> changePassword(newPassword, confirmPassword));

        int y = 0;
        y = section(form, c, y, "Notebook password");
        y = field(form, c, y, "New password", newPassword);
        y = field(form, c, y, "Confirm password", confirmPassword);
        y = field(form, c, y, "", changePassword);

        y = section(form, c, y, "Selecting");
        y = field(form, c, y, "Countdown before pointing (seconds)", countdownSpinner);
        y = field(form, c, y, "Drawing time after a gesture start (seconds)", drawingSpinner);
        c.gridx = 0;
        c.gridy = y++;
        c.gridwidth = 2;
        form.add(gestureBox, c);
        c.gridy = y++;
        form.add(endsByItselfBox, c);
        c.gridwidth = 1;

        countdownSpinner.addChangeListener(e -> {
            applySettings();
            updateStartButton();
        });
        drawingSpinner.addChangeListener(e -> applySettings());
        gestureBox.addActionListener(e -> applySettings());
        endsByItselfBox.addActionListener(e -> applySettings());

        y = section(form, c, y, "Voice (for blind and low-vision users)");
        for (JCheckBox box : new JCheckBox[]{voiceCommandsBox, readAloudBox, readMeaningBox, ignoreTalkBox}) {
            c.gridx = 0;
            c.gridy = y++;
            c.gridwidth = 2;
            form.add(box, c);
            c.gridwidth = 1;
            box.addActionListener(e -> applySettings());
        }
        y = field(form, c, y, "Speaking speed (-10 to 10)", rateSpinner);
        rateSpinner.addChangeListener(e -> applySettings());
        JLabel voiceHint = new JLabel("Start and End work with the space bar, the Start button or your voice. "
                + "Drawing stops by itself after " + SelectionController.MAX_DRAWING_SECONDS + " seconds.");
        voiceHint.setForeground(Color.GRAY);
        y = field(form, c, y, "", voiceHint);
        JButton soundSettings = new JButton("Windows sound settings (pick the microphone)");
        soundSettings.addActionListener(e -> openSoundSettings());
        y = field(form, c, y, "", soundSettings);

        y = section(form, c, y, "Camera");
        JButton restart = new JButton("Restart vision helper");
        restart.addActionListener(e -> {
            bridge.close();
            startVision();
        });
        y = field(form, c, y, "", restart);

        y = section(form, c, y, "Log file");
        Path logFile = AppLog.getFile();
        JLabel logLabel = new JLabel(logFile == null ? "(log file couldn't be opened)" : logFile.toAbsolutePath().toString());
        logLabel.setForeground(Color.GRAY);
        y = field(form, c, y, "Saved to", logLabel);
        JButton openLogs = new JButton("Open log folder");
        openLogs.setEnabled(logFile != null);
        openLogs.addActionListener(e -> openLogFolder());
        y = field(form, c, y, "", openLogs);

        c.gridy = y;
        c.weighty = 1;
        form.add(Box.createGlue(), c);

        JPanel outer = new JPanel(new BorderLayout());
        outer.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        outer.add(form, BorderLayout.NORTH);
        return outer;
    }

    private static int section(JPanel form, GridBagConstraints c, int y, String title) {
        JLabel label = new JLabel(title);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 15f));
        c.gridx = 0;
        c.gridy = y;
        c.gridwidth = 2;
        form.add(label, c);
        c.gridwidth = 1;
        return y + 1;
    }

    private static int field(JPanel form, GridBagConstraints c, int y, String label, JComponent input) {
        c.gridx = 0;
        c.gridy = y;
        form.add(new JLabel(label), c);
        c.gridx = 1;
        form.add(input, c);
        return y + 1;
    }

    private static JPanel row(JComponent... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        for (JComponent part : parts) {
            p.add(part);
        }
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, p.getPreferredSize().height));
        return p;
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    // =================================================================== vision

    // once from Main. loads the model in the background so the 1st read isnt slow
    public void startReader() {
        ocr.start();
    }

    public void startVision() {
        try {
            bridge.start();
            setStatus("Starting camera...", false);
        } catch (IOException e) {
            cameraPanel.setOverlayMessage("Camera helper didn't start");
            AppLog.error("helper didnt start", e);
            setStatus(e.getMessage(), true);
        }
    }

    // reader thread not swing
    @Override
    public void onFrame(BufferedImage frame, PointResult point) {
        pendingFrame = frame;
        pendingPoint = point;
        if (frameQueued.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> {
                frameQueued.set(false);
                BufferedImage f = pendingFrame;
                PointResult p = pendingPoint;
                selection.onFrame(f, p);
                cameraPanel.setFrame(f, p);
                fpsLabel.setText(String.format("%.0f fps%s", bridge.getFps(), p.holding() ? "  - hand" : ""));
            });
        }
    }

    // reader thread not swing
    @Override
    public void onMessage(String message, boolean error) {
        if (!error) {
            AppLog.info("[helper] " + message); // errors get logged by setStatus
        }
        SwingUtilities.invokeLater(() -> {
            setStatus(message, error);
            if (error && !bridge.isRunning()) {
                cameraPanel.setOverlayMessage(message);
            }
        });
    }

    // =================================================================== voice

    // called once from Main after the window is up
    public void startVoice() {
        voiceWanted = true;
        updateVoice();
    }

    // start / stop / change the voice helper to match the settings
    private void updateVoice() {
        boolean listen = voiceCommandsBox.isSelected();
        boolean read = readAloudBox.isSelected();
        boolean ignoreTalk = ignoreTalkBox.isSelected();
        int rate = (Integer) rateSpinner.getValue();
        if (!listen && !read) {
            voice.close();
            setListening(false);
            voiceLabel.setText("Voice: off");
            return;
        }
        if (voice.isRunning() && ignoreTalk != voiceStartedIgnoringTalk) {
            voice.close(); // the talk filter is picked when the helper starts
        }
        if (!voice.isRunning()) {
            try {
                voice.start(listen, ignoreTalk, rate);
                voiceStartedIgnoringTalk = ignoreTalk;
                voiceLabel.setText("Voice: starting...");
            } catch (IOException e) {
                AppLog.error("voice helper didnt start", e);
                setListening(false);
                voiceLabel.setText("Voice: not available");
                setStatus(e.getMessage(), true);
            }
            return;
        }
        voice.setListening(listen);
        voice.setRate(rate);
        setListening(listen && recognizerAvailable);
    }

    private void setListening(boolean on) {
        voiceListening = on;
        selection.setGestureWaitsForEnd(on); // a gesture start waits for "end" too
        updateVoiceLabel();
    }

    private void updateVoiceLabel() {
        if (!voice.isRunning()) {
            return;
        }
        if (!voiceListening) {
            voiceLabel.setText(readAloudBox.isSelected() ? "Voice: reading out loud (commands off)" : "Voice: off");
            return;
        }
        if (micSilent) {
            voiceLabel.setText("<html>Voice: the microphone sends <b>no sound</b> - use the space bar</html>");
            return;
        }
        String bars = "|".repeat(Math.max(0, Math.min(10, micLevel / 8)));
        String mic = micName.isEmpty() ? "" : " (" + escapeHtml(micName) + ")";
        voiceLabel.setText("<html>Voice: listening" + mic + " <b>" + bars + "</b>"
                + (lastHeard.isEmpty() ? "" : " &nbsp; heard: \"" + escapeHtml(lastHeard) + "\"") + "</html>");
    }

    // read out loud + remember it for "repeat"
    private void speak(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        lastSpoken = text;
        if (readAloudBox.isSelected() && voice.isRunning()) {
            voice.say(text);
        }
    }

    // the text they pointed at: right now + kept for "repeat"
    private void speakResult(String text) {
        lastSpoken = text;
        speakCue(text);
    }

    // read out loud right now (cuts off whatever its saying), not kept for "repeat" (3 2 1 go, "reading")
    private void speakCue(String text) {
        if (readAloudBox.isSelected() && voice.isRunning()) {
            voice.sayNow(text);
        }
    }

    private void hush() {
        if (voice.isRunning()) {
            voice.hush();
        }
    }

    // reader thread not swing
    @Override
    public void onVoiceReady(boolean listening, boolean speaking, String recognizer, String voiceName, String mic) {
        AppLog.info("[voice] ready. listening " + listening + ", recognizer " + recognizer + ", voice " + voiceName
                + ", mic " + (mic.isEmpty() ? "(windows default)" : mic));
        SwingUtilities.invokeLater(() -> {
            micName = mic;
            recognizerAvailable = !recognizer.isEmpty();
            setListening(listening && voiceCommandsBox.isSelected());
            if (!welcomed) {
                welcomed = true;
                speak(Narration.welcome(voiceListening));
            }
        });
    }

    // reader thread not swing
    @Override
    public void onHeard(String text, double confidence, String grammar, boolean whileSpeaking, String justSaid) {
        VoiceCommands.Command command = whileSpeaking
                ? VoiceCommands.parseWhileTalking(text, confidence, grammar, justSaid)
                : VoiceCommands.parse(text, confidence, grammar);
        String what = String.format("heard \"%s\" %.2f %s", text, confidence, grammar);
        if (whileSpeaking && command == null) {
            AppLog.info(what + " - ignored, app was talking (\"" + justSaid + "\")");
            return;
        }
        AppLog.info(what + (command == null ? " - not a command" : " -> " + command.action()));
        if (command != null) {
            SwingUtilities.invokeLater(() -> {
                micSilent = false; // it heard something, so the mic works
                lastHeard = VoiceCommands.normalize(text);
                updateVoiceLabel();
                handleVoiceCommand(command);
            });
        }
    }

    // reader thread not swing
    @Override
    public void onMicLevel(int level) {
        SwingUtilities.invokeLater(() -> {
            micLevel = level;
            if (level > 10) {
                micSilent = false;
            }
            updateVoiceLabel();
        });
    }

    // reader thread not swing
    @Override
    public void onMicProblem(String problem) {
        if (!"NoSignal".equals(problem)) {
            return;
        }
        // 12/20 laptop test: windows' default mic was a vr headset's virtual one, not a sound for 12 min
        SwingUtilities.invokeLater(() -> {
            if (!voiceListening) {
                return;
            }
            micSilent = true;
            updateVoiceLabel();
            if (!micSilentWarned) {
                micSilentWarned = true;
                AppLog.warn("microphone sends no sound (" + (micName.isEmpty() ? "windows default" : micName) + ")");
                speak("The microphone is not picking up any sound. Use the space bar to start and end instead.");
            }
        });
    }

    // reader thread not swing
    @Override
    public void onVoiceMessage(String message, boolean error) {
        if (!error) {
            AppLog.info("[voice] " + message);
            return;
        }
        SwingUtilities.invokeLater(() -> {
            setStatus(message, true);
            if (!voice.isRunning()) {
                setListening(false);
                voiceLabel.setText("Voice: stopped (Settings > turn voice off and on to restart)");
            }
        });
    }

    private void handleVoiceCommand(VoiceCommands.Command command) {
        if (!voiceListening) {
            return;
        }
        switch (command.action()) {
            case START -> {
                if (selection.getState() == SelectionController.State.IDLE) {
                    startSelection();
                }
            }
            case END -> {
                if (!selection.finishDrawing()) {
                    if (selection.getState() == SelectionController.State.COUNTDOWN) {
                        speakCue("Wait for go.");
                    } else if (selection.getState() == SelectionController.State.IDLE) {
                        speakCue("Say start first.");
                    }
                }
            }
            case REPEAT -> repeatLast();
            case CANCEL -> cancelSelection();
            case HELP -> speak(Narration.help());
        }
    }

    // =================================================================== keys + start button

    // space = start/end, esc = cancel, r = repeat, h = help. anywhere on the camera tab,
    // except while typing a word. someone who cant see the screen cant aim at a button
    private void installKeys() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(e -> {
            if (!isActive() || tabs.getSelectedIndex() != 0 || e.getComponent() instanceof JTextComponent
                    || e.isControlDown() || e.isAltDown() || e.isMetaDown()) {
                return false;
            }
            if (e.getID() == KeyEvent.KEY_TYPED) {
                char ch = Character.toLowerCase(e.getKeyChar());
                return ch == ' ' || ch == 'r' || ch == 'h' || ch == 27; // eat these, handled on press
            }
            int code = e.getKeyCode();
            if (code != KeyEvent.VK_SPACE && code != KeyEvent.VK_ESCAPE && code != KeyEvent.VK_R && code != KeyEvent.VK_H) {
                return false;
            }
            if (e.getID() == KeyEvent.KEY_RELEASED) {
                keyDown = false;
            } else if (e.getID() == KeyEvent.KEY_PRESSED && !keyDown) {
                keyDown = true; // holding space = 1 press, not start-end-start-end
                switch (code) {
                    case KeyEvent.VK_SPACE -> startOrEnd();
                    case KeyEvent.VK_ESCAPE -> cancelSelection();
                    case KeyEvent.VK_R -> repeatLast();
                    default -> speak(Narration.help());
                }
            }
            return true; // so a focused button doesnt also get the space
        });
    }

    // the big button + space bar
    private void startOrEnd() {
        switch (selection.getState()) {
            case IDLE -> startSelection();
            case COUNTDOWN -> speakCue("Wait for go.");
            case DRAWING, HAND_AWAY -> selection.finishDrawing();
            case PROCESSING -> speakCue("Still reading.");
        }
    }

    private void cancelSelection() {
        if (selection.getState() == SelectionController.State.COUNTDOWN
                || selection.getState() == SelectionController.State.DRAWING
                || selection.getState() == SelectionController.State.HAND_AWAY) {
            selection.cancel();
            setStatus("Cancelled.", false);
            speakCue("Cancelled.");
        } else {
            hush();
        }
        updateStartButton();
    }

    private void repeatLast() {
        if (!lastSpoken.isEmpty()) {
            hush();
            speakCue(lastSpoken);
        }
    }

    // text + color follow the selection state
    private void updateStartButton() {
        String text;
        Color color;
        switch (selection.getState()) {
            case IDLE -> {
                text = "Start   (" + countdownSpinner.getValue() + " s countdown)";
                color = START_COLOR;
            }
            case COUNTDOWN -> {
                text = "Get ready...  " + selection.getCountdownNumber();
                color = WAIT_COLOR;
            }
            case DRAWING -> {
                text = "End   (space bar)";
                color = END_COLOR;
            }
            case HAND_AWAY -> {
                text = "Hand away...";
                color = WAIT_COLOR;
            }
            default -> {
                text = "Reading...";
                color = Color.GRAY;
            }
        }
        if (!text.equals(startButton.getText())) {
            startButton.setText(text);
            startButton.setBackground(color);
        }
    }

    // =================================================================== selecting

    // button, space bar, "start": goes on until End (or MAX_DRAWING_SECONDS)
    private void startSelection() {
        if (!bridge.isRunning()) {
            setStatus("The camera isn't running. Try Settings > Restart vision helper.", true);
            return;
        }
        hush();
        clearChoices();
        selection.start(true);
        setStatus(selection.isEndsByItself()
                ? "Get ready... hold your finger under a word, or circle some text."
                : "Get ready... press the space bar" + (voiceListening ? " or say \"end\"" : "") + " when you're done.", false);
        updateStartButton();
    }

    @Override
    public void onSelectionFinished(SelectionController.Selection sel) {
        Rectangle box = sel.box();
        boolean whole = sel.kind() == SelectionController.Kind.WHOLE_VIEW;
        AppLog.info("selection " + sel.kind().toString().toLowerCase() + ", box " + box.x + "," + box.y
                + " " + box.width + "x" + box.height + " of " + sel.frame().getWidth() + "x" + sel.frame().getHeight());
        showCropPreview(sel.crop());
        setStatus(whole ? "No hand seen - reading the whole picture..." : "Reading text...", false);
        speakCue(whole ? "I can't see your hand. Reading everything." : "Reading.");
        ocrWorker.submit(() -> {
            try {
                List<TextReader.WordBox> words = readSelection(sel);
                SwingUtilities.invokeLater(() -> showReadResult(words, sel));
            } catch (Exception e) {
                AppLog.error("ocr failed", e);
                SwingUtilities.invokeLater(() -> {
                    selection.finishProcessing();
                    updateStartButton();
                    showError("Couldn't read text: " + e.getMessage());
                });
            }
        });
    }

    // ocr thread. the words to read out, boxes in frame px
    //   pointed: the word nearest the fingertip. nothing above the finger = look at the whole picture
    //   circled: everything inside. nothing = whole picture, words near the circle
    //   whole view: everything
    private List<TextReader.WordBox> readSelection(SelectionController.Selection sel) throws TesseractException {
        Rectangle box = sel.box();
        // circled: read a bit more than the box and pick after, words cut in half at the edge come out wrong
        Rectangle area = new Rectangle(box);
        if (sel.kind() == SelectionController.Kind.CIRCLED) {
            area.grow(Math.max(60, box.width * 35 / 100), Math.max(30, box.height * 15 / 100));
            area = area.intersection(new Rectangle(0, 0, sel.frame().getWidth(), sel.frame().getHeight()));
        }
        List<TextReader.WordBox> found = new ArrayList<>();
        for (TextReader.WordBox w : readPicture(sel.frame().getSubimage(area.x, area.y, area.width, area.height))) {
            found.add(TextReader.shift(w, area.x, area.y));
        }
        logWords("ocr words", found);
        if (sel.kind() == SelectionController.Kind.WHOLE_VIEW) {
            return found;
        }
        if (sel.pointed() && !found.isEmpty()) {
            return List.of(TextReader.nearestWord(found, sel.targetInFrame()));
        }
        List<TextReader.WordBox> circled = TextReader.circledWords(found, box);
        if (!circled.isEmpty()) {
            return circled;
        }
        SwingUtilities.invokeLater(() -> setStatus("Nothing there - looking at the whole picture...", false));
        List<TextReader.WordBox> all = readPicture(sel.frame());
        logWords("whole picture", all);
        if (all.isEmpty()) {
            return all;
        }
        if (sel.pointed()) {
            return List.of(TextReader.nearestWord(all, sel.targetInFrame()));
        }
        Rectangle near = new Rectangle(box);
        near.grow(box.width / 2, box.height / 2);
        return TextReader.circledWords(all, near);
    }

    // better reader first, tesseract if its not installed or broke
    private List<TextReader.WordBox> readPicture(BufferedImage picture) throws TesseractException {
        List<TextReader.WordBox> words = ocr.read(picture);
        usedBackupReader = words == null;
        if (words != null) {
            return words;
        }
        AppLog.warn("using tesseract (backup reader)");
        return textReader.readWordBoxes(picture);
    }

    private static void logWords(String what, List<TextReader.WordBox> words) {
        StringBuilder log = new StringBuilder();
        for (TextReader.WordBox w : words) {
            log.append(log.length() == 0 ? "" : ", ").append(w.text()).append('(').append(Math.round(w.confidence())).append(')');
        }
        AppLog.info(what + ": [" + log + "]");
    }

    @Override
    public void onSelectionFailed(String reason) {
        showError(reason);
    }

    @Override
    public void onRepaint() {
        cameraPanel.repaint();
        updateStartButton();
    }

    @Override
    public void onCountdownNumber(int number) {
        speakCue(String.valueOf(number));
        updateStartButton();
    }

    @Override
    public void onDrawingStarted() {
        speakCue("Go.");
    }

    @Override
    public void onHandAwayPlease() {
        if (readAloudBox.isSelected()) {
            Sounds.gotIt();
        }
        speakCue("Got it. Hand away.");
        setStatus("Got it! Take your hand away so I can see the text.", false);
    }

    @Override
    public void onFinishedByItself(String why) {
        AppLog.info("drawing done: " + why);
    }

    @Override
    public void onHandFound() {
        if (readAloudBox.isSelected()) {
            Sounds.handFound();
        }
    }

    @Override
    public void onHandLost() {
        if (readAloudBox.isSelected()) {
            Sounds.handLost();
        }
    }

    // read the text out loud, thats the whole job. meaning only if they turned it on
    private void showReadResult(List<TextReader.WordBox> found, SelectionController.Selection sel) {
        selection.finishProcessing();
        updateStartButton();
        List<Rectangle> boxes = new ArrayList<>();
        List<String> words = new ArrayList<>();
        for (TextReader.WordBox w : found) {
            boxes.add(w.box());
            words.add(w.text());
        }
        selection.setHighlights(boxes);
        if (found.isEmpty()) {
            boolean whole = sel.kind() == SelectionController.Kind.WHOLE_VIEW;
            // short out loud, the long one took 9 s and nobody could say "start" that long (12/27)
            showError(whole
                    ? "I couldn't see your hand, and found no words in the picture. "
                    + "Hold the text closer to the camera, with good light."
                    : "No words found there. Print or clear handwriting works, joined up writing and logos are hard. "
                    + "Hold the text closer, with good light, and try again.",
                    whole ? "I see no hand and no words. Hold the page closer." : "No words there. Hold the page closer.");
            return;
        }
        if (sel.kind() == SelectionController.Kind.CIRCLED) {
            // green box + small picture = what was really read, not the wobbly circle
            BufferedImage frame = sel.frame();
            Rectangle text = TextReader.around(found, 8, frame.getWidth(), frame.getHeight());
            selection.setLastBox(text);
            showCropPreview(frame.getSubimage(text.x, text.y, text.width, text.height));
        }
        String text = TextReader.joinText(found);
        AppLog.info("read out: \"" + text + "\"");
        currentDefinition = null;
        saveButton.setEnabled(false);
        speakResult(Narration.reading(words));
        if (words.size() == 1) {
            clearChoices();
            setStatus("Read: \"" + text + "\"" + backupNote(), false);
            lookUp(words.get(0), false, readMeaningBox.isSelected());
            return;
        }
        wordLabel.setText(words.size() + " words");
        posLabel.setText(sel.kind() == SelectionController.Kind.WHOLE_VIEW
                ? "No hand seen, so the whole picture was read" : "Inside the circle");
        definitionArea.setText(text);
        definitionArea.setCaretPosition(0);
        showChoices(TextReader.distinctWords(found));
        setStatus("Read " + words.size() + " words." + backupNote(), false);
    }

    private String backupNote() {
        return usedBackupReader ? " (basic reader, handwriting comes out wrong - see README)" : "";
    }

    private void showChoices(List<String> words) {
        choicesPanel.removeAll();
        for (String w : words.subList(0, Math.min(words.size(), 15))) {
            JButton b = new JButton(w);
            b.setMargin(new Insets(2, 4, 2, 4));
            b.addActionListener(e -> lookUp(w, true, true));
            choicesPanel.add(b);
        }
        choicesTitle.setVisible(true);
        choicesPanel.setVisible(true);
        choicesPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, choicesPanel.getPreferredSize().height));
        choicesPanel.revalidate();
        choicesPanel.repaint();
    }

    private void clearChoices() {
        choicesPanel.removeAll();
        choicesTitle.setVisible(false);
        choicesPanel.setVisible(false);
        choicesPanel.revalidate();
    }

    private void showCropPreview(BufferedImage crop) {
        int h = 64;
        int w = Math.max(1, Math.min(320, crop.getWidth() * h / Math.max(1, crop.getHeight())));
        cropPreview.setIcon(new ImageIcon(crop.getScaledInstance(w, h, Image.SCALE_SMOOTH)));
    }

    // =================================================================== dictionary

    private void lookUpManual() {
        String word = manualField.getText().trim();
        if (!word.isEmpty()) {
            clearChoices();
            lookUp(word, true, true);
        }
    }

    // sayWord = read the word first (typed/clicked), sayMeaning = read the meaning.
    // after pointing the word was already read, the meaning is only read if they turned it on,
    // and a failed lookup isnt read out then either (the reading part worked)
    private void lookUp(String word, boolean sayWord, boolean sayMeaning) {
        wordLabel.setText(word);
        posLabel.setText(" ");
        definitionArea.setText("Looking up the meaning...");
        saveButton.setEnabled(false);
        currentDefinition = null;
        lookupWorker.submit(() -> {
            try {
                DictionaryClient.Definition d = dictionary.lookup(word);
                AppLog.info("looked up \"" + word + "\" -> " + d.word() + " (" + d.partOfSpeech() + ")");
                SwingUtilities.invokeLater(() -> showDefinition(d, sayWord, sayMeaning));
            } catch (DictionaryClient.LookupException e) {
                SwingUtilities.invokeLater(() -> {
                    definitionArea.setText("Couldn't get the meaning: " + e.getMessage());
                    if (sayMeaning) {
                        setStatus(e.getMessage(), true);
                    } else {
                        AppLog.warn("meaning not shown: " + e.getMessage());
                    }
                });
            }
        });
    }

    private void showDefinition(DictionaryClient.Definition d, boolean sayWord, boolean sayMeaning) {
        currentDefinition = d;
        wordLabel.setText(d.word());
        String pos = d.partOfSpeech().isEmpty() ? "" : d.partOfSpeech();
        posLabel.setText((pos + "   " + d.phonetic()).trim().isEmpty() ? " " : pos + "   " + d.phonetic());
        StringBuilder text = new StringBuilder(d.definition());
        if (!d.example().isEmpty()) {
            text.append("\n\nExample: \"").append(d.example()).append('"');
        }
        if (!d.moreMeanings().isEmpty()) {
            text.append("\n\nAlso:\n").append(d.moreMeanings());
        }
        definitionArea.setText(text.toString());
        definitionArea.setCaretPosition(0);
        saveButton.setEnabled(true);
        addRecent(d.word());
        if (sayMeaning) {
            speak(sayWord ? Narration.definition(d) : Narration.meaning(d));
            lastSpoken = Narration.definition(d); // "repeat" = word + meaning
        }
    }

    private void addRecent(String word) {
        recentModel.removeElement(word);
        recentModel.add(0, word);
        while (recentModel.size() > MAX_RECENT) {
            recentModel.remove(recentModel.size() - 1);
        }
    }

    // =================================================================== notebook

    private void saveCurrentWord() {
        DictionaryClient.Definition d = currentDefinition;
        if (d == null) {
            return;
        }
        String definition = d.partOfSpeech().isEmpty() ? d.definition() : "(" + d.partOfSpeech() + ") " + d.definition();
        if (!notebook.add(new VocabEntry(d.word(), definition, LocalDate.now()))) {
            setStatus("\"" + d.word() + "\" is already in your notebook.", false);
            speak(Narration.spoken(d.word()) + " is already in your notebook.");
            return;
        }
        try {
            notebook.save();
            refreshTable();
            setStatus("Saved \"" + d.word() + "\" to your notebook.", false);
            speak("Saved " + Narration.spoken(d.word()) + ".");
        } catch (IOException e) {
            showError("Couldn't save the notebook: " + e.getMessage());
        }
    }

    private void refreshTable() {
        tableModel.setRowCount(0);
        for (VocabEntry e : notebook.getEntries()) {
            tableModel.addRow(new Object[]{e.word(), e.definition(), e.date().toString()});
        }
    }

    private void deleteSelectedRows() {
        int[] viewRows = table.getSelectedRows();
        if (viewRows.length == 0) {
            JOptionPane.showMessageDialog(this, "Select one or more words first.");
            return;
        }
        int answer = JOptionPane.showConfirmDialog(this,
                "Delete " + viewRows.length + " word(s) from your notebook?", "Delete", JOptionPane.YES_NO_OPTION);
        if (answer != JOptionPane.YES_OPTION) {
            return;
        }
        // view rows -> model rows, delete from bottom so indexes dont shift
        int[] modelRows = Arrays.stream(viewRows).map(table::convertRowIndexToModel).sorted().toArray();
        for (int i = modelRows.length - 1; i >= 0; i--) {
            notebook.remove(modelRows[i]);
        }
        try {
            notebook.save();
        } catch (IOException e) {
            showError("Couldn't save the notebook: " + e.getMessage());
        }
        refreshTable();
    }

    private void exportCsv() {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File("vocab.csv"));
        chooser.setFileFilter(new FileNameExtensionFilter("CSV files", "csv"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        if (!file.getName().toLowerCase().endsWith(".csv")) {
            file = new File(file.getParentFile(), file.getName() + ".csv");
        }
        try {
            notebook.exportCsv(file.toPath());
            JOptionPane.showMessageDialog(this, "Exported " + notebook.getEntries().size()
                    + " words to\n" + file.getAbsolutePath() + "\n\n(The CSV is NOT encrypted.)");
        } catch (IOException e) {
            showError("Export failed: " + e.getMessage());
        }
    }

    private void changePassword(JPasswordField first, JPasswordField second) {
        String a = new String(first.getPassword());
        String b = new String(second.getPassword());
        if (a.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Type a new password.");
        } else if (!a.equals(b)) {
            JOptionPane.showMessageDialog(this, "The two passwords don't match.");
        } else {
            try {
                notebook.changePassword(a);
                first.setText("");
                second.setText("");
                JOptionPane.showMessageDialog(this, "Password changed. The notebook was re-encrypted.");
            } catch (IOException e) {
                showError("Couldn't re-encrypt the notebook: " + e.getMessage());
            }
        }
    }

    // =================================================================== settings

    private void applySettings() {
        if (loadingSettings) {
            return; // dont save while loading
        }
        selection.setCountdownSeconds((Integer) countdownSpinner.getValue());
        selection.setDrawingSeconds((Integer) drawingSpinner.getValue());
        selection.setGestureEnabled(gestureBox.isSelected());
        selection.setEndsByItself(endsByItselfBox.isSelected());
        if (voiceWanted) {
            updateVoice();
        }
        Properties p = new Properties();
        p.setProperty("countdownSeconds", countdownSpinner.getValue().toString());
        p.setProperty("drawingSeconds", drawingSpinner.getValue().toString());
        p.setProperty("gestureEnabled", Boolean.toString(gestureBox.isSelected()));
        p.setProperty("endsByItself", Boolean.toString(endsByItselfBox.isSelected()));
        p.setProperty("voiceCommands", Boolean.toString(voiceCommandsBox.isSelected()));
        p.setProperty("readAloud", Boolean.toString(readAloudBox.isSelected()));
        p.setProperty("readMeaning", Boolean.toString(readMeaningBox.isSelected()));
        p.setProperty("ignoreTalk", Boolean.toString(ignoreTalkBox.isSelected()));
        p.setProperty("speechRate", rateSpinner.getValue().toString());
        try {
            Files.createDirectories(settingsFile.getParent());
            try (OutputStream out = Files.newOutputStream(settingsFile)) {
                p.store(out, "Point & Learn settings");
            }
        } catch (IOException e) {
            setStatus("Couldn't save settings: " + e.getMessage(), true);
        }
    }

    private void loadSettings() {
        Properties p = new Properties();
        if (Files.exists(settingsFile)) {
            try (InputStream in = Files.newInputStream(settingsFile)) {
                p.load(in);
            } catch (IOException e) {
                setStatus("Couldn't read settings, using defaults.", true);
            }
        }
        loadingSettings = true;
        countdownSpinner.setValue(parseInt(p.getProperty("countdownSeconds"), 3, 1, 60));
        drawingSpinner.setValue(parseInt(p.getProperty("drawingSeconds"), 3, 1, 15));
        gestureBox.setSelected(Boolean.parseBoolean(p.getProperty("gestureEnabled", "true")));
        endsByItselfBox.setSelected(Boolean.parseBoolean(p.getProperty("endsByItself", "true")));
        // voice on by default: someone who cant see the screen cant find the setting
        voiceCommandsBox.setSelected(Boolean.parseBoolean(p.getProperty("voiceCommands", "true")));
        readAloudBox.setSelected(Boolean.parseBoolean(p.getProperty("readAloud", "true")));
        // 12/20: the job is reading out what you point at, the meaning is extra
        readMeaningBox.setSelected(Boolean.parseBoolean(p.getProperty("readMeaning", "false")));
        ignoreTalkBox.setSelected(Boolean.parseBoolean(p.getProperty("ignoreTalk", "true")));
        rateSpinner.setValue(parseInt(p.getProperty("speechRate"), 0, -10, 10));
        loadingSettings = false;
        selection.setCountdownSeconds((Integer) countdownSpinner.getValue());
        selection.setDrawingSeconds((Integer) drawingSpinner.getValue());
        selection.setGestureEnabled(gestureBox.isSelected());
        selection.setEndsByItself(endsByItselfBox.isSelected());
    }

    private static int parseInt(String s, int fallback, int min, int max) {
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(s.trim())));
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    // =================================================================== helpers

    private void setStatus(String text, boolean error) {
        setStatus(text, error, text);
    }

    // spoken = short version for reading out
    private void setStatus(String text, boolean error, String spoken) {
        if (error) {
            AppLog.warn(text); // every error the user sees goes in the log too
            speak(spoken);     // and gets read out, cant see red text if you cant see
        }
        statusLabel.setText("<html><div style='width:230px'>" + escapeHtml(text) + "</div></html>");
        statusLabel.setForeground(error ? ERROR_COLOR : OK_COLOR);
    }

    private void showError(String message) {
        showError(message, message);
    }

    private void showError(String message, String spoken) {
        setStatus(message, true, spoken);
        if (currentDefinition == null) {
            wordLabel.setText("Hmm...");
            posLabel.setText(" ");
            definitionArea.setText(message);
        }
    }

    private static String escapeHtml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    // windows' own page for picking the microphone
    private void openSoundSettings() {
        try {
            new ProcessBuilder("explorer.exe", "ms-settings:sound").start();
        } catch (IOException e) {
            AppLog.error("couldnt open sound settings", e);
            JOptionPane.showMessageDialog(this, "Open Settings > System > Sound > Input and pick your microphone.");
        }
    }

    private void openLogFolder() {
        try {
            java.awt.Desktop.getDesktop().open(AppLog.getFile().toAbsolutePath().getParent().toFile());
        } catch (Exception e) {
            AppLog.error("couldnt open log folder", e);
            JOptionPane.showMessageDialog(this, "Log is at:\n" + AppLog.getFile().toAbsolutePath());
        }
    }

    private void shutdown() {
        AppLog.info("window closed");
        selection.cancel();
        bridge.close();
        voice.close();
        ocr.close();
        ocrWorker.shutdownNow();
        lookupWorker.shutdownNow();
        dispose();
        System.exit(0);
    }
}
