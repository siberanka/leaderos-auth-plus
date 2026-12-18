package net.leaderos.auth.shared.update;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A release of this fork: {@code MAJOR.MINOR.PATCH-siberanka}.
 *
 * <p>Parsing is deliberately strict because the text comes from the network: only ASCII digits, no
 * leading zeros, at most four digits per part and the exact fork suffix. Anything else (colour codes,
 * line breaks, ANSI escapes, other forks' tags, pre-releases) is rejected. {@link #toString()} is
 * rebuilt from the parsed numbers, so a parsed version is always safe to show in chat or a log.</p>
 */
public final class ReleaseVersion implements Comparable<ReleaseVersion> {

    public static final String SUFFIX = "-siberanka";

    private static final int MAX_LENGTH = 32;
    private static final Pattern PATTERN = Pattern.compile(
            "(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})" + Pattern.quote(SUFFIX));

    private final int major;
    private final int minor;
    private final int patch;

    private ReleaseVersion(int major, int minor, int patch) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
    }

    /**
     * @return the version, or {@code null} if the text is not exactly a release of this fork
     */
    public static ReleaseVersion parse(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_LENGTH) {
            return null;
        }
        Matcher matcher = PATTERN.matcher(text);
        if (!matcher.matches()) {
            return null;
        }
        return new ReleaseVersion(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                Integer.parseInt(matcher.group(3)));
    }

    public boolean isNewerThan(ReleaseVersion other) {
        return compareTo(other) > 0;
    }

    @Override
    public int compareTo(ReleaseVersion other) {
        if (major != other.major) {
            return Integer.compare(major, other.major);
        }
        if (minor != other.minor) {
            return Integer.compare(minor, other.minor);
        }
        return Integer.compare(patch, other.patch);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ReleaseVersion)) {
            return false;
        }
        ReleaseVersion other = (ReleaseVersion) o;
        return major == other.major && minor == other.minor && patch == other.patch;
    }

    @Override
    public int hashCode() {
        return (major * 31 + minor) * 31 + patch;
    }

    @Override
    public String toString() {
        return major + "." + minor + "." + patch + SUFFIX;
    }
}
