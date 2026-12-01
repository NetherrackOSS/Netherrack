package com.netherrack.server.util;

import com.netherrack.server.Netherrack;
import com.netherrack.server.command.CommandSender;
import com.netherrack.server.command.ConsoleCommandSender;

import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

/**
 * A small window for running Netherrack without a real terminal: it shows the server log and has
 * a command field at the bottom. The console/JLine path is still used when this is off, since a
 * real terminal can keep the prompt below log lines and handle history the way operators expect.
 */
public final class ServerGui {

    private static volatile ServerGui instance;

    private static final Color DEFAULT_FOREGROUND = new Color(0xE6E6E6);
    private static final Color DEFAULT_BACKGROUND = new Color(0x1E1E1E);

    private final Netherrack server;
    private final JFrame frame;
    private final JTextPane output;
    private final StyledDocument document;
    private int lineCount;

    private ServerGui(Netherrack server) {
        this.server = server;
        this.frame = new JFrame("Netherrack " + Netherrack.VERSION);
        this.output = new JTextPane();
        this.document = output.getStyledDocument();

        output.setEditable(false);
        output.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        output.setForeground(DEFAULT_FOREGROUND);
        output.setBackground(DEFAULT_BACKGROUND);
        output.setCaretColor(DEFAULT_FOREGROUND);
        DefaultCaret caret = (DefaultCaret) output.getCaret();
        caret.setUpdatePolicy(DefaultCaret.ALWAYS_UPDATE);

        JTextField input = new JTextField();
        input.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        input.setForeground(DEFAULT_FOREGROUND);
        input.setBackground(DEFAULT_BACKGROUND);
        input.setCaretColor(DEFAULT_FOREGROUND);
        input.setBorder(javax.swing.BorderFactory.createCompoundBorder(
                javax.swing.BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(0x3C3F41)),
                javax.swing.BorderFactory.createEmptyBorder(4, 6, 4, 6)));
        input.addActionListener(event -> {
            String line = input.getText();
            input.setText("");
            handleInput(line);
        });

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBackground(DEFAULT_BACKGROUND);
        bottom.add(input, BorderLayout.CENTER);

        JScrollPane scroll = new JScrollPane(output);
        scroll.setBackground(DEFAULT_BACKGROUND);
        scroll.getViewport().setBackground(DEFAULT_BACKGROUND);
        scroll.setBorder(javax.swing.BorderFactory.createEmptyBorder());
        frame.getContentPane().setBackground(DEFAULT_BACKGROUND);
        frame.setLayout(new BorderLayout());
        frame.add(scroll, BorderLayout.CENTER);
        frame.add(bottom, BorderLayout.SOUTH);
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                appendLine("> stop");
                server.shutdown();
            }
        });
        frame.setSize(960, 560);
        frame.setLocationByPlatform(true);
        frame.setVisible(true);
        input.requestFocusInWindow();
    }

    /** Opens the GUI if the environment has a display. Returns true when the window is up. */
    public static synchronized boolean open(Netherrack server) {
        if (instance != null) {
            return true;
        }
        if (GraphicsEnvironment.isHeadless() || !hasDisplay()) {
            Logger.warn("GUI requested, but no display is available; falling back to console mode.");
            return false;
        }
        try {
            SwingUtilities.invokeAndWait(() -> instance = new ServerGui(server));
            return true;
        } catch (Throwable e) {
            Logger.warn("Could not open the GUI, falling back to console mode: " + e.getMessage());
            return false;
        }
    }

    private static boolean hasDisplay() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("linux") || os.contains("bsd") || os.contains("sunos")) {
            String display = System.getenv("DISPLAY");
            String wayland = System.getenv("WAYLAND_DISPLAY");
            return (display != null && !display.isBlank()) || (wayland != null && !wayland.isBlank());
        }
        return true;
    }

    public static boolean isOpen() {
        return instance != null;
    }

    /** Appends a log line to the GUI. */
    public static void print(String line) {
        ServerGui current = instance;
        if (current != null) {
            current.appendLine(line);
        }
    }

    /** Closes the window once the server is done logging shutdown messages. */
    public static void close() {
        ServerGui current;
        synchronized (ServerGui.class) {
            current = instance;
            instance = null;
        }
        if (current == null) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            current.frame.dispose();
        });
    }

    private void handleInput(String line) {
        if (line == null) {
            return;
        }
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        appendLine("> " + trimmed);
        Thread command = new Thread(() -> {
            try {
                server.getCommandManager().dispatch(server, ConsoleCommandSender.INSTANCE, trimmed);
            } catch (RuntimeException e) {
                Logger.error("Error while running a GUI command: " + e.getMessage());
            }
        }, "GUI command");
        command.setDaemon(true);
        command.start();
    }

    private void appendLine(String line) {
        Runnable append = () -> {
            appendAnsi(line);
            appendText("\n", defaultAttributes());
            lineCount++;
            trim();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            append.run();
        } else {
            SwingUtilities.invokeLater(append);
        }
    }

    private void appendAnsi(String text) {
        SimpleAttributeSet attrs = defaultAttributes();
        Color foreground = null;
        boolean bold = false;
        boolean italic = false;
        boolean underline = false;
        int length = text.length();
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (c == '\u001B' && i + 1 < length && text.charAt(i + 1) == '[') {
                int end = i + 2;
                while (end < length && text.charAt(end) != 'm') {
                    char e = text.charAt(end);
                    if (!(Character.isDigit(e) || e == ';')) {
                        end = i;
                        break;
                    }
                    end++;
                }
                if (end > i && end < length && text.charAt(end) == 'm') {
                    String seq = text.substring(i + 2, end);
                    applySgr(seq, attrs);
                    foreground = (Color) attrs.getAttribute(StyleConstants.Foreground);
                    bold = StyleConstants.isBold(attrs);
                    italic = StyleConstants.isItalic(attrs);
                    underline = StyleConstants.isUnderline(attrs);
                    i = end;
                    continue;
                }
            }
            if (c == ColorCodes.PREFIX && i + 1 < length) {
                char code = Character.toLowerCase(text.charAt(++i));
                Color mc = minecraftColor(code);
                if (mc != null) {
                    foreground = mc;
                    bold = code >= '9' && code <= 'f';
                    italic = false;
                    underline = false;
                    attrs = style(foreground, bold, italic, underline);
                } else if (code == 'l') {
                    bold = true;
                    attrs = style(foreground, bold, italic, underline);
                } else if (code == 'o') {
                    italic = true;
                    attrs = style(foreground, bold, italic, underline);
                } else if (code == 'r') {
                    foreground = null;
                    bold = false;
                    italic = false;
                    underline = false;
                    attrs = defaultAttributes();
                }
                continue;
            }
            if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') {
                continue;
            }
            appendText(String.valueOf(c), attrs);
        }
    }

    private void applySgr(String seq, SimpleAttributeSet attrs) {
        if (seq.isEmpty()) {
            reset(attrs);
            return;
        }
        String[] parts = seq.split(";", -1);
        for (int i = 0; i < parts.length; i++) {
            int code;
            try {
                code = parts[i].isEmpty() ? 0 : Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                continue;
            }
            if (code == 0) {
                reset(attrs);
            } else if (code == 1) {
                StyleConstants.setBold(attrs, true);
            } else if (code == 3) {
                StyleConstants.setItalic(attrs, true);
            } else if (code == 4) {
                StyleConstants.setUnderline(attrs, true);
            } else if (code == 22) {
                StyleConstants.setBold(attrs, false);
            } else if (code == 23) {
                StyleConstants.setItalic(attrs, false);
            } else if (code == 24) {
                StyleConstants.setUnderline(attrs, false);
            } else if (code >= 30 && code <= 37) {
                StyleConstants.setForeground(attrs, ansiColor(code - 30, false));
            } else if (code >= 90 && code <= 97) {
                StyleConstants.setForeground(attrs, ansiColor(code - 90, true));
            } else if (code == 39) {
                StyleConstants.setForeground(attrs, DEFAULT_FOREGROUND);
            } else if (code == 38 && i + 2 < parts.length && "2".equals(parts[i + 1])) {
                Integer r = parseInt(parts[i + 2]);
                Integer g = i + 3 < parts.length ? parseInt(parts[i + 3]) : null;
                Integer b = i + 4 < parts.length ? parseInt(parts[i + 4]) : null;
                if (r != null && g != null && b != null) {
                    StyleConstants.setForeground(attrs, new Color(clamp(r), clamp(g), clamp(b)));
                    i += 4;
                }
            }
        }
    }

    private static Integer parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static void reset(SimpleAttributeSet attrs) {
        attrs.removeAttributes(attrs);
        StyleConstants.setForeground(attrs, DEFAULT_FOREGROUND);
        StyleConstants.setBold(attrs, false);
        StyleConstants.setItalic(attrs, false);
        StyleConstants.setUnderline(attrs, false);
    }

    private static SimpleAttributeSet defaultAttributes() {
        SimpleAttributeSet attrs = new SimpleAttributeSet();
        reset(attrs);
        return attrs;
    }

    private static SimpleAttributeSet style(Color foreground, boolean bold, boolean italic, boolean underline) {
        SimpleAttributeSet attrs = defaultAttributes();
        if (foreground != null) {
            StyleConstants.setForeground(attrs, foreground);
        }
        StyleConstants.setBold(attrs, bold);
        StyleConstants.setItalic(attrs, italic);
        StyleConstants.setUnderline(attrs, underline);
        return attrs;
    }

    private static Color ansiColor(int index, boolean bright) {
        Color[] normal = {
                new Color(0x000000), new Color(0xAA0000), new Color(0x00AA00), new Color(0xAA5500),
                new Color(0x0000AA), new Color(0xAA00AA), new Color(0x00AAAA), new Color(0xAAAAAA)
        };
        Color[] brightColors = {
                new Color(0x555555), new Color(0xFF5555), new Color(0x55FF55), new Color(0xFFFF55),
                new Color(0x5555FF), new Color(0xFF55FF), new Color(0x55FFFF), new Color(0xFFFFFF)
        };
        return (bright ? brightColors : normal)[index];
    }

    private static Color minecraftColor(char code) {
        return switch (code) {
            case '0' -> new Color(0x000000);
            case '1' -> new Color(0x0000AA);
            case '2' -> new Color(0x00AA00);
            case '3' -> new Color(0x00AAAA);
            case '4' -> new Color(0xAA0000);
            case '5' -> new Color(0xAA00AA);
            case '6' -> new Color(0xFFAA00);
            case '7' -> new Color(0xAAAAAA);
            case '8' -> new Color(0x555555);
            case '9' -> new Color(0x5555FF);
            case 'a' -> new Color(0x55FF55);
            case 'b' -> new Color(0x55FFFF);
            case 'c' -> new Color(0xFF5555);
            case 'd' -> new Color(0xFF55FF);
            case 'e' -> new Color(0xFFFF55);
            case 'f' -> new Color(0xFFFFFF);
            default -> null;
        };
    }

    private void appendText(String text, SimpleAttributeSet attrs) {
        try {
            document.insertString(document.getLength(), text, attrs);
        } catch (BadLocationException ignored) {
            // Keep the GUI alive even if the document rejects an append.
        }
    }

    /** Keeps the window from growing without bound during long sessions. */
    private void trim() {
        int max = 20000;
        int overflow = lineCount - max;
        if (overflow <= 0) {
            return;
        }
        try {
            String text = document.getText(0, document.getLength());
            int end = 0;
            int lines = 0;
            while (end < text.length() && lines < overflow) {
                if (text.charAt(end++) == '\n') {
                    lines++;
                }
            }
            document.remove(0, end);
            lineCount -= lines;
        } catch (BadLocationException ignored) {
            // If line offsets move unexpectedly, keep the text rather than breaking logging.
        }
    }
}
