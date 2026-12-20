package pl.coderion.pgrestorecheck.check;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Evaluates expectations such as {@code "> 0"}, {@code ">= 10"}, {@code "= 0"}, {@code "!= 5"} or a
 * bare value ({@code "ok"} means equals). Numbers are compared numerically, everything else as
 * text.
 */
public final class ExpectEvaluator {

    private static final Pattern EXPR =
            Pattern.compile("^\\s*(>=|<=|!=|<>|==|=|>|<)?\\s*(.*?)\\s*$");

    private ExpectEvaluator() {}

    public static boolean matches(String expect, String actual) {
        Matcher m = EXPR.matcher(expect == null ? "" : expect);
        if (!m.matches() || m.group(2).isEmpty()) {
            throw new IllegalArgumentException("Invalid expectation: '" + expect + "'");
        }
        String op = m.group(1) == null ? "=" : m.group(1);
        String expected = m.group(2);
        String value = actual == null ? "null" : actual.trim();

        BigDecimal e = number(expected);
        BigDecimal a = number(value);
        if (e != null && a != null) {
            int cmp = a.compareTo(e);
            return switch (op) {
                case ">" -> cmp > 0;
                case ">=" -> cmp >= 0;
                case "<" -> cmp < 0;
                case "<=" -> cmp <= 0;
                case "!=", "<>" -> cmp != 0;
                default -> cmp == 0;
            };
        }
        if (op.equals("=") || op.equals("==")) {
            return textEquals(expected, value);
        }
        if (op.equals("!=") || op.equals("<>")) {
            return !textEquals(expected, value);
        }
        throw new IllegalArgumentException(
                "Operator '"
                        + op
                        + "' needs numeric values, got expectation '"
                        + expect
                        + "' and result '"
                        + actual
                        + "'");
    }

    private static boolean textEquals(String expected, String actual) {
        // Postgres renders booleans as t/f through some drivers
        String a =
                switch (actual) {
                    case "t" -> "true";
                    case "f" -> "false";
                    default -> actual;
                };
        return expected.equalsIgnoreCase("true") || expected.equalsIgnoreCase("false")
                ? expected.equalsIgnoreCase(a)
                : expected.equals(actual);
    }

    private static BigDecimal number(String s) {
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
