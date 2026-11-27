package dev.uribridge;

import java.util.Locale;

/** Platform-independent MIME policy, shared by the picker and tests. */
final class MimeTypes {
    static String normalize(String type) {
        if (type == null) return "application/octet-stream";
        String cleaned = type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return cleaned.matches("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")
                ? cleaned : "application/octet-stream";
    }

    static boolean accepts(String actual, String requested, String[] alternatives) {
        if (!matches(actual, requested == null ? "*/*" : requested)) return false;
        if (alternatives == null || alternatives.length == 0) return true;
        for (String type : alternatives) if (matches(actual, type)) return true;
        return false;
    }

    private static boolean matches(String actual, String requested) {
        if (requested == null) return false;
        String pattern = requested.toLowerCase(Locale.ROOT);
        String[] parts = pattern.split("/", -1);
        String[] value = normalize(actual).split("/", -1);
        return parts.length == 2
                && (parts[0].equals("*") || parts[0].equals(value[0]))
                && (parts[1].equals("*") || parts[1].equals(value[1]));
    }

    private MimeTypes() {}
}
