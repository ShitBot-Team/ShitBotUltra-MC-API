package shitbotteam.ultra.minecraft.api;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/** Shared Bridge v1 limits and version metadata; no platform or JSON-library types are exposed. */
public final class Protocol {
    public static final int VERSION = 1;
    public static final int MIN_SUPPORTED_VERSION = 1;
    public static final int MAX_SUPPORTED_VERSION = 1;
    public static final int[] SUPPORTED_VERSIONS = new int[]{1};
    public static final String API_VERSION = loadApiVersion();
    public static final String SBU_TAG = "sbu-bridge-v1";
    public static final String CLIENT_HEADER_VALUE = "sbu-mc-api";
    public static final long MAX_SEQUENCE = 9007199254740991L;
    public static final int MAX_MESSAGE_BYTES = 3 * 1024 * 1024;
    public static final int MAX_JSON_BYTES = 2 * 1024 * 1024;
    public static final Set<String> FEATURES = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(
            "compat.v1",
            "telemetry.push",
            "password.bridge",
            "permission.check",
            "placeholder.resolve")));
    private static final String DEFAULT_API_VERSION = "0.2.0-SNAPSHOT";
    private static final Pattern SBU_TAG_PATTERN = Pattern.compile("\\Asbu([-/][a-zA-Z0-9_.-]{1,32})?\\z");
    private Protocol() { }

    private static String loadApiVersion() {
        try (InputStream in = Protocol.class.getResourceAsStream("mc-api.properties")) {
            if (in == null) return DEFAULT_API_VERSION;
            Properties props = new Properties();
            props.load(in);
            String value = props.getProperty("version", "").trim();
            if (value.isEmpty() || value.startsWith("${") || value.length() > 64) {
                return DEFAULT_API_VERSION;
            }
            return id(value, "MC API version");
        } catch (IOException | IllegalArgumentException ignored) {
            return DEFAULT_API_VERSION;
        }
    }

    public static boolean isSupportedProtocolVersion(int version) {
        return version >= MIN_SUPPORTED_VERSION && version <= MAX_SUPPORTED_VERSION;
    }

    public static String safeHttpsUrl(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 512) return "";
        for (int i = 0; i < raw.length(); i++) {
            if (Character.isISOControl(raw.charAt(i))) return "";
        }
        try {
            URI uri = URI.create(raw.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isEmpty()
                    || uri.getRawUserInfo() != null) {
                return "";
            }
            return uri.toASCIIString();
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    public static boolean isValidSbuTag(String value) {
        return value != null && value.length() >= 3 && value.length() <= 40 && SBU_TAG_PATTERN.matcher(value).matches();
    }

    public static String text(String value, String name, int maxBytes) {
        if (value == null || value.length() > maxBytes) throw new IllegalArgumentException(name + " exceeds its limit");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) throw new IllegalArgumentException(name + " is not valid Unicode");
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException(name + " is not valid Unicode");
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > maxBytes) throw new IllegalArgumentException(name + " exceeds its byte limit");
        return value;
    }

    public static String id(String value, String name) {
        text(value, name, 256);
        if (value.isEmpty() || space(value.codePointAt(0)) || space(value.codePointBefore(value.length()))) throw new IllegalArgumentException(name + " is empty or padded");
        for (int i = 0; i < value.length();) {
            int c = value.codePointAt(i);
            if (Character.isISOControl(c)) throw new IllegalArgumentException(name + " contains a control character");
            i += Character.charCount(c);
        }
        return value;
    }

    public static String localId(String value, String name) {
        id(value, name);
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")) throw new IllegalArgumentException(name + " is invalid");
        return value;
    }

    static String password(String value, String name) {
        text(value, name, 256);
        if (value.isEmpty()) throw new IllegalArgumentException(name + " is empty");
        for (int i = 0; i < value.length();) {
            int c = value.codePointAt(i);
            if (space(c) || Character.isISOControl(c)) {
                throw new IllegalArgumentException(name + " contains whitespace or a control character");
            }
            i += Character.charCount(c);
        }
        return value;
    }

    static String actorId(String value) {
        text(value, "actor ID", 1024);
        if (value.trim().isEmpty() || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0 || value.indexOf(0) >= 0) {
            throw new IllegalArgumentException("Invalid actor ID");
        }
        return value;
    }

    static String permissionNode(String value, String name) {
        id(value, name);
        for (int i = 0; i < value.length();) {
            int c = value.codePointAt(i);
            if (space(c)) throw new IllegalArgumentException(name + " contains whitespace");
            i += Character.charCount(c);
        }
        return value;
    }

    static String plainText(String value, String name, int maxBytes, boolean allowEmpty) {
        text(value, name, maxBytes);
        if (value.indexOf(0) >= 0) throw new IllegalArgumentException(name + " contains a NUL byte");
        if (!allowEmpty && value.trim().isEmpty()) throw new IllegalArgumentException(name + " is empty");
        return value;
    }

    static String singleLineOptional(String value, String name, int maxBytes) {
        if (value == null || value.isEmpty()) return "";
        text(value, name, maxBytes);
        if (value.trim().isEmpty()) throw new IllegalArgumentException(name + " is blank");
        for (int i = 0; i < value.length();) {
            int c = value.codePointAt(i);
            if (Character.isISOControl(c)) throw new IllegalArgumentException(name + " contains a control character");
            i += Character.charCount(c);
        }
        return value;
    }

    private static boolean space(int codePoint) { return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint); }
}
