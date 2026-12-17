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
import java.awt.Rectangle;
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
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

// main window, camera / notebook / settings tabs
public class AppWindow extends JFrame implements SelectionController.Listener, PythonBridge.Listener {

    private static final int MAX_RECENT = 12;
    private static final Color ERROR_COLOR = new Color(200, 50, 50);
    private static final Color OK_COLOR = new Color(30, 120, 60);

    private final VocabNotebook notebook;
    private final Path settingsFile;
    private final SelectionController selection = new SelectionController(this);
    private final CameraPanel cameraPanel = new CameraPanel(selection);
    private final TextReader textReader = new TextReader();
    private final DictionaryClient dictionary = new DictionaryClient();
    private final PythonBridge bridge;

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
    private final JLabel choicesTitle = new JLabel("Pick a word:");
    private final JLabel cropPreview = new JLabel();
    private final JButton selectButton = new JButton("Select");
    private final JButton saveButton = new JButton("Save to notebook");
    private final JButton retryButton = new JButton("Retry");
    private final JTextField manualField = new JTextField();
    private final DefaultListModel<String> recentModel = new DefaultListModel<>();
    private final JLabel fpsLabel = new JLabel(" ");

    // Notebook tab
    private final DefaultTableModel tableModel = new DefaultTableModel(new Object[]{"Word", "Definition", "Date"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable table = new JTable(tableModel);

    // Settings tab
    private final JSpinner countdownSpinner = new JSpinner(new SpinnerNumberModel(3, 1, 10, 1));
    private final JSpinner drawingSpinner = new JSpinner(new SpinnerNumberModel(3, 1, 15, 1));
    private final JCheckBox gestureBox = new JCheckBox("Start a selection with a gesture (make a fist, then open your hand)");

    private DictionaryClient.Definition currentDefinition;
    private boolean loadingSettings;

    public AppWindow(VocabNotebook notebook, Path dataDir, File projectDir, List<String> helperArgs) {
        super("Point & Learn");
        this.notebook = notebook;
        this.settingsFile = dataDir.resolve("settings.properties");
        this.bridge = new PythonBridge(projectDir, helperArgs, this);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Camera", buildCameraTab());
        tabs.addTab("Vocab notebook", buildNotebookTab());
        tabs.addTab("Settings", buildSettingsTab());
        setContentPane(tabs);

        loadSettings();
        refreshTable();
        if (!textReader.isReady()) {
            setStatus("OCR data not found - run scripts/download_assets.py (see README).", true);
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

        selectButton.setFont(selectButton.getFont().deriveFont(Font.BOLD, 16f));
        selectButton.addActionListener(e -> startSelection());
        JPanel top = row(selectButton, fpsLabel);
        sidebar.add(top);
        statusLabel.setFont(statusLabel.getFont().deriveFont(12f));
        sidebar.add(left(statusLabel));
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
        definitionArea.setText("Click Select (or make a fist, then open your hand), wait for the "
                + "3-2-1 countdown, then circle a word with your fingertip.");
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
        retryButton.addActionListener(e -> startSelection());
        sidebar.add(row(saveButton, retryButton));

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
                    lookUp(word);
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
        y = field(form, c, y, "Countdown (seconds)", countdownSpinner);
        y = field(form, c, y, "Drawing time (seconds)", drawingSpinner);
        c.gridx = 0;
        c.gridy = y++;
        c.gridwidth = 2;
        form.add(gestureBox, c);
        c.gridwidth = 1;

        countdownSpinner.addChangeListener(e -> applySettings());
        drawingSpinner.addChangeListener(e -> applySettings());
        gestureBox.addActionListener(e -> applySettings());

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

    // =================================================================== selecting

    private void startSelection() {
        if (!bridge.isRunning()) {
            setStatus("The camera isn't running. Try Settings > Restart vision helper.", true);
            return;
        }
        clearChoices();
        selection.start();
        setStatus("Get ready...", false);
    }

    @Override
    public void onSelectionFinished(Rectangle box, BufferedImage crop) {
        AppLog.info("selection box " + box.x + "," + box.y + " " + box.width + "x" + box.height);
        showCropPreview(crop);
        setStatus("Reading text...", false);
        ocrWorker.submit(() -> {
            try {
                List<String> words = textReader.readWords(crop);
                SwingUtilities.invokeLater(() -> handleWords(words));
            } catch (Exception e) {
                AppLog.error("ocr failed", e);
                SwingUtilities.invokeLater(() -> {
                    selection.finishProcessing();
                    showError("Couldn't read text: " + e.getMessage());
                });
            }
        });
    }

    @Override
    public void onSelectionFailed(String reason) {
        showError(reason);
    }

    @Override
    public void onRepaint() {
        cameraPanel.repaint();
    }

    private void handleWords(List<String> words) {
        AppLog.info("ocr words: " + words);
        selection.finishProcessing();
        if (words.isEmpty()) {
            showError("No text found in that area. Hold the text closer, with good light, and try again.");
        } else if (words.size() == 1) {
            lookUp(words.get(0));
        } else {
            showChoices(words);
            setStatus("Found " + words.size() + " words - pick one.", false);
        }
    }

    private void showChoices(List<String> words) {
        choicesPanel.removeAll();
        for (String w : words.subList(0, Math.min(words.size(), 15))) {
            JButton b = new JButton(w);
            b.setMargin(new Insets(2, 4, 2, 4));
            b.addActionListener(e -> lookUp(w));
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
            lookUp(word);
        }
    }

    private void lookUp(String word) {
        setStatus("Looking up \"" + word + "\"...", false);
        wordLabel.setText(word);
        posLabel.setText(" ");
        definitionArea.setText("...");
        saveButton.setEnabled(false);
        currentDefinition = null;
        lookupWorker.submit(() -> {
            try {
                DictionaryClient.Definition d = dictionary.lookup(word);
                AppLog.info("looked up \"" + word + "\" -> " + d.word() + " (" + d.partOfSpeech() + ")");
                SwingUtilities.invokeLater(() -> showDefinition(d));
            } catch (DictionaryClient.LookupException e) {
                SwingUtilities.invokeLater(() -> {
                    definitionArea.setText("");
                    showError(e.getMessage());
                });
            }
        });
    }

    private void showDefinition(DictionaryClient.Definition d) {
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
        setStatus(notebook.contains(d.word()) ? "Already in your notebook." : "Found it.", false);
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
            return;
        }
        try {
            notebook.save();
            refreshTable();
            setStatus("Saved \"" + d.word() + "\" to your notebook.", false);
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
        Properties p = new Properties();
        p.setProperty("countdownSeconds", countdownSpinner.getValue().toString());
        p.setProperty("drawingSeconds", drawingSpinner.getValue().toString());
        p.setProperty("gestureEnabled", Boolean.toString(gestureBox.isSelected()));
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
        countdownSpinner.setValue(parseInt(p.getProperty("countdownSeconds"), 3, 1, 10));
        drawingSpinner.setValue(parseInt(p.getProperty("drawingSeconds"), 3, 1, 15));
        gestureBox.setSelected(Boolean.parseBoolean(p.getProperty("gestureEnabled", "true")));
        loadingSettings = false;
        selection.setCountdownSeconds((Integer) countdownSpinner.getValue());
        selection.setDrawingSeconds((Integer) drawingSpinner.getValue());
        selection.setGestureEnabled(gestureBox.isSelected());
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
        if (error) {
            AppLog.warn(text); // every error the user sees goes in the log too
        }
        statusLabel.setText("<html><div style='width:300px'>" + escapeHtml(text) + "</div></html>");
        statusLabel.setForeground(error ? ERROR_COLOR : OK_COLOR);
    }

    private void showError(String message) {
        setStatus(message, true);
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
        ocrWorker.shutdownNow();
        lookupWorker.shutdownNow();
        dispose();
        System.exit(0);
    }
}
