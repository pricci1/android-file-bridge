package dev.uribridge;

import java.util.Locale;

/** Normalizes provider MIME types for Android's document picker. */
final class MimeTypes {
    static String normalize(String type) {
        if (type == null) return "application/octet-stream";
        String cleaned = type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return cleaned.matches("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")
                ? cleaned : "application/octet-stream";
    }

    private MimeTypes() {}
}
