package pointandlearn;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

// log file so errors can be sent back + looked at later
// logs/pointandlearn.log in project folder, gets moved to .old once its over 1mb
// also prints to console. never log passwords
public final class AppLog {

    private static final long MAX_BYTES = 1_000_000;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private static PrintWriter out;
    private static Path file;

    private AppLog() {
    }

    public static synchronized void init(Path dir) {
        close();
        try {
            Files.createDirectories(dir);
            file = dir.resolve("pointandlearn.log");
            if (Files.exists(file) && Files.size(file) > MAX_BYTES) {
                Files.move(file, dir.resolve("pointandlearn.log.old"), StandardCopyOption.REPLACE_EXISTING);
            }
            out = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND), true);
        } catch (IOException e) {
            // no log file then, console still works
            System.err.println("cant open log file in " + dir + ": " + e.getMessage());
            out = null;
            file = null;
        }
    }

    // null if log file couldnt be opened
    public static synchronized Path getFile() {
        return file;
    }

    public static void info(String msg) {
        write("INFO ", msg, null);
    }

    public static void warn(String msg) {
        write("WARN ", msg, null);
    }

    public static void error(String msg) {
        write("ERROR", msg, null);
    }

    public static void error(String msg, Throwable t) {
        write("ERROR", msg, t);
    }

    private static synchronized void write(String level, String msg, Throwable t) {
        String line = LocalDateTime.now().format(TIME) + " " + level
                + " [" + Thread.currentThread().getName() + "] " + msg;
        System.err.println(line);
        if (t != null) {
            t.printStackTrace(System.err);
        }
        if (out != null) {
            out.println(line);
            if (t != null) {
                t.printStackTrace(out); // full stack trace in the file
            }
            out.flush();
        }
    }

    public static synchronized void close() {
        if (out != null) {
            out.close();
            out = null;
        }
    }
}
