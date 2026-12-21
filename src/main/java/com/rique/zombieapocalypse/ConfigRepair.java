package com.rique.zombieapocalypse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.slf4j.Logger;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.mojang.logging.LogUtils;

/**
 * Keeps one typo from costing every setting.
 *
 * When the config file does not parse, NeoForge 1.21.1 throws the whole file away and writes
 * defaults, and Forge 1.20.1 refuses to start. Before the loader reads the file, this turns off
 * only the lines that break it, so every other setting still loads. The original file is kept
 * next to it with a .broken extension.
 */
public final class ConfigRepair {

    static final String MARKER = "# Turned off by Zombie Apocalypse because it is not valid TOML: ";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_LINES_SHOWN = 3;
    private static final String BREAK_LIST = "zombieBlockBreakingAllowedBlocks";
    private static final String BREAK_PATH = "blockbreaking." + BREAK_LIST;
    private static final Pattern BREAK_SECTION = Pattern.compile(
            "^\\[\\s*(?:blockbreaking|\"blockbreaking\"|'blockbreaking')\\s*\\]\\s*(?:#.*)?$");
    private static final Pattern BREAK_KEY = Pattern.compile(
            "^(?:" + BREAK_LIST + "|\"" + BREAK_LIST + "\"|'" + BREAK_LIST + "')(?:\\s|=|＝|:|$)");
    private static final Pattern NEW_STATEMENT = Pattern.compile("^\\s*(\\[\\s*[A-Za-z_]|[A-Za-z_][A-Za-z0-9_.-]*\\s*=)");

    private static volatile String pendingNotice;

    private ConfigRepair() {
    }

    /** The repaired text and the 1-based numbers of the lines that were turned off. */
    record Repair(String text, List<Integer> disabledLines, List<String> disabledText, boolean restrictedBreaking) {
    }

    /**
     * Removes a UTF-8 byte order mark. Notepad's "UTF-8 with BOM", PowerShell and some editors add
     * one, and the TOML reader then rejects the whole file, so NeoForge 1.21.1 would replace every
     * setting with its default. Returns true when the file was rewritten. Never throws.
     */
    public static boolean stripByteOrderMark(Path path) {
        try {
            if (!Files.isRegularFile(path)) {
                return false;
            }
            byte[] bytes = Files.readAllBytes(path);
            if (bytes.length < 3 || (bytes[0] & 0xFF) != 0xEF || (bytes[1] & 0xFF) != 0xBB || (bytes[2] & 0xFF) != 0xBF) {
                return false;
            }
            write(path, new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8));
            LOGGER.info("[ZombieApocalypse] Removed a byte order mark from {} so the TOML reader can read it.",
                    path.getFileName());
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[ZombieApocalypse] Could not remove the byte order mark from {}: {}", path.getFileName(), e.toString());
            return false;
        }
    }

    /** Fixes the config file in place if it does not parse. Never throws. */
    public static void repairBeforeLoad(Path path) {
        try {
            if (!Files.isRegularFile(path)) {
                return;
            }
            stripByteOrderMark(path);
            String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            Repair repair = repair(text);
            if (repair == null) {
                return;
            }
            Path broken = path.resolveSibling(path.getFileName() + ".broken");
            Files.copy(path, broken, StandardCopyOption.REPLACE_EXISTING);
            write(path, repair.text());

            String message = describe(repair, broken.getFileName().toString());
            LOGGER.warn("[ZombieApocalypse] {}", message);
            pendingNotice = message;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[ZombieApocalypse] Could not check {} for syntax errors: {}", path.getFileName(), e.toString());
        }
    }

    /** The repair message, once, for the first operator who joins. */
    public static String takeNotice() {
        String notice = pendingNotice;
        pendingNotice = null;
        return notice;
    }

    /** Names the lines that keep a file from parsing, such as "line 310 (x = y)", or null if unknown. */
    public static String brokenLines(Path path) {
        try {
            Repair repair = repair(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
            return repair == null ? null : lineList(repair);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String lineList(Repair repair) {
        List<String> shown = new ArrayList<>();
        for (int i = 0; i < repair.disabledLines().size() && i < MAX_LINES_SHOWN; i++) {
            shown.add("line " + repair.disabledLines().get(i) + " (" + repair.disabledText().get(i).strip() + ")");
        }
        int more = repair.disabledLines().size() - shown.size();
        return String.join(", ", shown) + (more > 0 ? " and " + more + " more" : "");
    }

    static String describe(Repair repair, String brokenFileName) {
        if (repair.restrictedBreaking()) {
            return "Invalid config at " + lineList(repair) + ". Zombie block breaking is restricted to minecraft:air"
                    + " until you set " + BREAK_LIST + " to a quoted, comma-separated list of block IDs."
                    + " The original file was saved as " + brokenFileName + ".";
        }
        return "The config file had a syntax error, so " + lineList(repair)
                + (repair.disabledLines().size() == 1 ? " was" : " were")
                + " left out and every other setting loaded normally. Settings on those lines are back at their"
                + " defaults until you set them again. The original file was saved as " + brokenFileName + ".";
    }

    /**
     * Missing block lists are normal on upgrade. An invalid list must never be corrected to
     * an empty string, which would let zombies break every otherwise eligible block.
     */
    static Repair repair(String text) {
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        CommentedConfig parsed = parse(text);
        if (parsed != null && (!parsed.contains(BREAK_PATH) || parsed.get(BREAK_PATH) instanceof String)) {
            return null;
        }
        String newline = text.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = new ArrayList<>(List.of(text.split("\r?\n", -1)));
        List<int[]> statements = statements(lines);

        // Most typos break a line on its own. Duplicate keys and broken headers only show up in
        // context, so anything left is found by adding statements back one at a time.
        List<int[]> disabled = new ArrayList<>();
        if (parsed == null) {
            for (int[] statement : statements) {
                if (!parses(join(lines, statement))) {
                    disabled.add(statement);
                }
            }
            parsed = parse(render(lines, disabled, newline));
        }
        if (parsed == null) {
            disabled.clear();
            StringBuilder accepted = new StringBuilder();
            for (int[] statement : statements) {
                String candidate = accepted + join(lines, statement) + "\n";
                if (parses(candidate)) {
                    accepted.setLength(0);
                    accepted.append(candidate);
                } else {
                    disabled.add(statement);
                }
            }
            parsed = parse(render(lines, disabled, newline));
        }
        if (parsed == null) {
            return null;
        }
        int restrictAfter = -1;
        if (!(parsed.get(BREAK_PATH) instanceof String)) {
            boolean inBreaking = false;
            for (int[] statement : statements) {
                String first = lines.get(statement[0]).strip();
                if (first.startsWith("[")) {
                    inBreaking = BREAK_SECTION.matcher(first).matches();
                } else if (inBreaking && BREAK_KEY.matcher(first).find()) {
                    if (!disabled.contains(statement)) {
                        disabled.add(statement);
                    }
                    if (restrictAfter < 0) {
                        restrictAfter = statement[1];
                    }
                }
            }
        }
        String repaired = render(lines, disabled, newline, restrictAfter);
        if (!repaired.endsWith("\n")) {
            repaired += newline;
        }
        CommentedConfig checked = parse(repaired);
        if (disabled.isEmpty() || checked == null || (restrictAfter >= 0 && !"minecraft:air".equals(checked.get(BREAK_PATH)))) {
            return null;
        }

        List<Integer> numbers = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        for (int[] statement : disabled) {
            numbers.add(statement[0] + 1);
            shown.add(lines.get(statement[0]));
        }
        return new Repair(repaired, List.copyOf(numbers), List.copyOf(shown), restrictAfter >= 0);
    }

    /** Groups lines into statements: [first line, last line]. Comments and blank lines are skipped. */
    static List<int[]> statements(List<String> lines) {
        List<int[]> statements = new ArrayList<>();
        int i = 0;
        while (i < lines.size()) {
            String trimmed = lines.get(i).strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                i++;
                continue;
            }
            int start = i;
            int depth = bracketDepth(lines.get(i), trimmed.startsWith("["));
            // A value such as a list can continue over several lines until its brackets close.
            // A list that never closes stops at the next key or header instead of eating the file.
            while (depth > 0 && i + 1 < lines.size() && !NEW_STATEMENT.matcher(lines.get(i + 1)).find()) {
                i++;
                depth += bracketDepth(lines.get(i), false);
            }
            statements.add(new int[] {start, i});
            i++;
        }
        return statements;
    }

    /** Open minus closed brackets outside strings and comments. Table headers count as closed. */
    private static int bracketDepth(String line, boolean header) {
        if (header && !line.contains("=")) {
            return 0;
        }
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '#') {
                break;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            }
        }
        return depth;
    }

    private static String join(List<String> lines, int[] statement) {
        return String.join("\n", lines.subList(statement[0], statement[1] + 1));
    }

    private static String render(List<String> lines, List<int[]> disabled, String newline) {
        return render(lines, disabled, newline, -1);
    }

    private static String render(List<String> lines, List<int[]> disabled, String newline, int restrictAfter) {
        List<String> out = new ArrayList<>(lines);
        for (int[] statement : disabled) {
            String marker = statement[1] == restrictAfter
                    ? "# Invalid block list. Use a quoted string of block IDs: " : MARKER;
            for (int line = statement[0]; line <= statement[1]; line++) {
                out.set(line, marker + lines.get(line));
            }
        }
        if (restrictAfter >= 0) {
            out.add(restrictAfter + 1, BREAK_LIST + " = \"minecraft:air\"");
        }
        return String.join(newline, out);
    }

    static boolean parses(String text) {
        return parse(text) != null;
    }

    private static CommentedConfig parse(String text) {
        try {
            // NightConfig cannot parse a table header at the very end without a newline after it.
            return new TomlParser().parse(text + "\n");
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void write(Path path, String text) throws IOException {
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.write(temp, text.getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
