package io.github.jkanie.schedkeel.cli;

/**
 * Text that the CLI prints to a terminal. A run's output is the body that the target sent back, so it can hold any
 * character. ESC starts a terminal escape sequence that can clear the screen, recolour it or move the cursor, a
 * carriage return lets later text overwrite the line, and a bidi formatting character such as U+202E shows the rest
 * of the line right to left. Each of them shows as {@code \\uHHHH}.
 */
final class TerminalText {

    private TerminalText() {}

    /**
     * {@code text} with each control character (general category Cc) other than a line feed or a tab, and each of the
     * 12 directional formatting characters of Unicode Standard Annex #9, written as {@code \\uHHHH}.
     */
    static String shown(String text) {
        if (text == null || text.chars().noneMatch(TerminalText::hidden)) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length() + 16);
        text.chars().forEach(c -> {
            if (hidden(c)) {
                out.append(String.format("\\u%04X", c));
            } else {
                out.append((char) c);
            }
        });
        return out.toString();
    }

    private static boolean hidden(int c) {
        if (c == '\n' || c == '\t') {
            return false;
        }
        return Character.getType(c) == Character.CONTROL
                || c == 0x061C
                || c == 0x200E
                || c == 0x200F
                || (c >= 0x202A && c <= 0x202E)
                || (c >= 0x2066 && c <= 0x2069);
    }
}
