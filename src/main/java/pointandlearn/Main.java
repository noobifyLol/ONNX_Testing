package pointandlearn;

import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.GridLayout;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

// point & learn - point at word, app reads + defines it
// args go straight to python, like --fake or --camera 1
public class Main {

    public static void main(String[] args) {
        File projectDir = findProjectDir();
        AppLog.init(projectDir.toPath().resolve("logs"));
        AppLog.info("---- app start. java " + System.getProperty("java.version") + ", "
                + System.getProperty("os.name") + ", project " + projectDir + ", args " + List.of(args));
        // any crash anywhere (swing thread too) ends up in the log
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> AppLog.error("uncaught exception in " + t.getName(), e));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            AppLog.info("---- app closed");
            AppLog.close();
        }));

        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // default look is fine
            }

            Path dataDir = Path.of(System.getProperty("user.home"), ".pointandlearn");
            VocabNotebook notebook = new VocabNotebook(dataDir.resolve("notebook.dat"));
            if (!unlock(notebook)) {
                AppLog.info("no notebook unlocked, quitting");
                System.exit(0);
                return;
            }

            AppLog.info("notebook open, " + notebook.getEntries().size() + " words");
            AppWindow window = new AppWindow(notebook, dataDir, projectDir, List.of(args));
            window.setVisible(true);
            window.startVision();
            window.startReader();
            window.startVoice();
        });
    }

    // ask pw + unlock. false = user gave up
    private static boolean unlock(VocabNotebook notebook) {
        if (!notebook.fileExists()) {
            String password = askNewPassword();
            if (password == null) {
                return false;
            }
            try {
                notebook.open(password);
                notebook.save();
                return true;
            } catch (Exception e) {
                AppLog.error("couldnt create notebook", e);
                JOptionPane.showMessageDialog(null, "Couldn't create the notebook: " + e.getMessage());
                return false;
            }
        }

        while (true) {
            JPasswordField field = new JPasswordField(18);
            int ok = JOptionPane.showConfirmDialog(null, new Object[]{"Notebook password:", field},
                    "Point & Learn - unlock notebook", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) {
                return false;
            }
            String password = new String(field.getPassword());
            if (password.isEmpty()) {
                continue;
            }
            try {
                notebook.open(password);
                return true;
            } catch (VocabNotebook.WrongPasswordException e) {
                AppLog.warn("wrong notebook password"); // never log the pw itself
                Object[] options = {"Try again", "Start a new notebook", "Quit"};
                int choice = JOptionPane.showOptionDialog(null,
                        "That password didn't unlock the notebook.", "Wrong password",
                        JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]);
                if (choice == 1) {
                    return startFresh(notebook);
                } else if (choice != 0) {
                    return false;
                }
            } catch (IOException e) {
                AppLog.error("couldnt read notebook", e);
                JOptionPane.showMessageDialog(null, "Couldn't read the notebook: " + e.getMessage());
                return startFresh(notebook);
            }
        }
    }

    // old one -> notebook.dat.bak, start empty
    private static boolean startFresh(VocabNotebook notebook) {
        try {
            Path file = notebook.getFile();
            Files.move(file, file.resolveSibling(file.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
            AppLog.info("old notebook moved to .bak, starting new one");
        } catch (IOException e) {
            AppLog.error("couldnt move old notebook", e);
            JOptionPane.showMessageDialog(null, "Couldn't move the old notebook: " + e.getMessage());
            return false;
        }
        return unlock(notebook);
    }

    private static String askNewPassword() {
        while (true) {
            JPasswordField first = new JPasswordField(18);
            JPasswordField second = new JPasswordField(18);
            JPanel panel = new JPanel(new GridLayout(0, 1, 2, 2));
            panel.add(new JLabel("Choose a password for your vocab notebook."));
            panel.add(new JLabel("Your saved words are encrypted with it."));
            panel.add(first);
            panel.add(new JLabel("Type it again:"));
            panel.add(second);
            int ok = JOptionPane.showConfirmDialog(null, panel, "Point & Learn - new notebook",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) {
                return null;
            }
            String a = new String(first.getPassword());
            if (a.isEmpty()) {
                JOptionPane.showMessageDialog(null, "The password can't be empty.");
            } else if (!a.equals(new String(second.getPassword()))) {
                JOptionPane.showMessageDialog(null, "The passwords don't match.");
            } else {
                return a;
            }
        }
    }

    // folder w/ vision_tracker in it (cwd or a parent)
    private static File findProjectDir() {
        String override = System.getProperty("pointlearn.home");
        if (override != null) {
            return new File(override);
        }
        File dir = new File("").getAbsoluteFile();
        for (File d = dir; d != null; d = d.getParentFile()) {
            if (new File(d, "vision_tracker/app.py").isFile()) {
                return d;
            }
        }
        return dir;
    }
}
