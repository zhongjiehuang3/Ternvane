package uk.employment.radar.model;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class Text {
    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\s]+");
    private static final Map<String, String> SUFFIXES =
            Map.ofEntries(
                    Map.entry(" LIMITED", "LIMITED"), Map.entry(" LTD", "LIMITED"),
                    Map.entry(" LIMITED LIABILITY PARTNERSHIP", "LLP"), Map.entry(" LLP", "LLP"),
                    Map.entry(" PUBLIC LIMITED COMPANY", "PLC"), Map.entry(" PLC", "PLC"),
                    Map.entry(" CIC", "CIC"), Map.entry(" COMMUNITY INTEREST COMPANY", "CIC"),
                    Map.entry(" LP", "LP"), Map.entry(" SE", "SE"));
    private static final String[] ENDINGS =
            SUFFIXES.keySet().stream()
                    .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                    .toArray(String[]::new);

    private Text() {}

    public static String tidy(String value) {
        return value == null
                ? ""
                : SPACE.matcher(value.strip().replace("\uFEFF", "")).replaceAll(" ").strip();
    }

    public static String key(String value) {
        return tidy(value).toLowerCase(Locale.ROOT);
    }

    public static String norm(String value) {
        boolean ascii = value.chars().allMatch(c -> c < 128);
        String source = ascii ? value : Normalizer.normalize(value, Normalizer.Form.NFKD);
        StringBuilder out = new StringBuilder(source.length());
        boolean separated = true;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                out.append(Character.toUpperCase(c));
                separated = false;
            } else if (Character.getType(c) != Character.NON_SPACING_MARK && !separated) {
                out.append(' ');
                separated = true;
            }
        }
        if (separated && !out.isEmpty()) out.setLength(out.length() - 1);
        return out.toString();
    }

    public record Legal(String full, String core, String suffix) {}

    public static Legal legal(String name) {
        String full = norm(name);
        for (String ending : ENDINGS) {
            if (full.endsWith(ending)) {
                return new Legal(
                        full,
                        full.substring(0, full.length() - ending.length()),
                        SUFFIXES.get(ending));
            }
        }
        return new Legal(full, full, "");
    }

    public static String prefix(String core) {
        if (core.length() < 7) {
            return "";
        }
        return core.substring(0, 5);
    }

    public static double similarity(String left, String right) {
        if (left.equals(right)) return 1;
        int longer = Math.max(left.length(), right.length());
        if (longer == 0 || Math.abs(left.length() - right.length()) > longer * .16) return 0;
        int[] prev = new int[right.length() + 1];
        int[] curr = new int[right.length() + 1];
        for (int j = 0; j < prev.length; j++) prev[j] = j;
        for (int i = 1; i <= left.length(); i++) {
            curr[0] = i;
            for (int j = 1; j < prev.length; j++) {
                int change = left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(prev[j] + 1, Math.min(curr[j - 1] + 1, prev[j - 1] + change));
            }
            int[] next = prev;
            prev = curr;
            curr = next;
        }
        return 1.0 - (double) prev[right.length()] / longer;
    }
}
