package net.leaderos.auth.shared.update;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Looks up the newest release of this fork and remembers it for the update notices.
 *
 * <p>GitLab is asked first, GitHub only when GitLab fails. Both are addressed by their numeric project and
 * repository ids, which never change and cannot be taken over by renaming or re-registering a name. The
 * checker only reports: it never downloads, installs or runs anything, and the release page it links to
 * is built here from the validated version, never taken from the response.</p>
 *
 * <p>Thread-safe. One check runs at a time; a second caller gets {@link Status#BUSY}.</p>
 */
public final class UpdateChecker {

    /** gitlab.com/siberanka/leaderos-auth-plus */
    public static final long GITLAB_PROJECT_ID = 85741243L;
    /** github.com/siberanka/leaderos-auth-plus */
    public static final long GITHUB_REPOSITORY_ID = 1164247837L;

    static final String GITLAB_URL =
            "https://gitlab.com/api/v4/projects/" + GITLAB_PROJECT_ID + "/releases?per_page=20";
    static final String GITHUB_URL =
            "https://api.github.com/repositories/" + GITHUB_REPOSITORY_ID + "/releases?per_page=20";

    public static final String RELEASES_PAGE = "https://gitlab.com/siberanka/leaderos-auth-plus/-/releases/";

    private static final int MAX_DETAIL = 100;

    /** One HTTPS GET returning the body; see {@link HttpsFetcher}. */
    public interface Fetcher {
        String get(String url) throws IOException;
    }

    public enum Status {
        /** The installed version is the newest release (or newer, e.g. a local build). */
        UP_TO_DATE,
        /** A newer release exists: see {@link Result#getLatest()}. */
        UPDATE_AVAILABLE,
        /** Neither source gave a usable answer: see {@link Result#getDetail()}. */
        FAILED,
        /** The installed version is not a release of this fork, so nothing is compared. */
        UNSUPPORTED_VERSION,
        /** Another check is still running. */
        BUSY
    }

    public static final class Result {
        private final Status status;
        private final ReleaseVersion latest;
        private final String source;
        private final String detail;
        private final boolean firstNotice;

        Result(Status status, ReleaseVersion latest, String source, String detail, boolean firstNotice) {
            this.status = status;
            this.latest = latest;
            this.source = source;
            this.detail = detail;
            this.firstNotice = firstNotice;
        }

        public Status getStatus() {
            return status;
        }

        /** The newest release found, or {@code null} when the check failed. */
        public ReleaseVersion getLatest() {
            return latest;
        }

        /** {@code GitLab} or {@code GitHub}, or {@code null} when the check failed. */
        public String getSource() {
            return source;
        }

        /** Short, sanitised reason for {@link Status#FAILED}; {@code null} otherwise. */
        public String getDetail() {
            return detail;
        }

        /**
         * True the first time this outcome is reached: a release seen for the first time, or the first
         * failure after a success. Lets the caller log once instead of at every periodic check.
         */
        public boolean isFirstNotice() {
            return firstNotice;
        }
    }

    private final ReleaseVersion current;
    private final Fetcher fetcher;
    private final AtomicBoolean running = new AtomicBoolean();

    private volatile ReleaseVersion available;
    private ReleaseVersion announced;
    private boolean failing;

    /**
     * @param installedVersion the version string of the running plugin
     * @param fetcher          HTTPS client, normally {@link HttpsFetcher}
     */
    public UpdateChecker(String installedVersion, Fetcher fetcher) {
        this.current = ReleaseVersion.parse(installedVersion);
        this.fetcher = fetcher;
    }

    /** The running version, or {@code null} if it is not a release of this fork. */
    public ReleaseVersion getCurrent() {
        return current;
    }

    /** The newer release found by the last successful check, or {@code null}. */
    public ReleaseVersion getAvailable() {
        return available;
    }

    /** Release page of a version; built locally, so it always points at this project. */
    public static String releasePage(ReleaseVersion version) {
        return RELEASES_PAGE + version;
    }

    /**
     * Asks the release sources. Blocking: call it off the main thread.
     */
    public Result check() {
        if (current == null) {
            return new Result(Status.UNSUPPORTED_VERSION, null, null, null, false);
        }
        if (!running.compareAndSet(false, true)) {
            return new Result(Status.BUSY, null, null, null, false);
        }
        try {
            String gitlabError;
            try {
                return success(ReleaseFeed.newestGitLab(fetcher.get(GITLAB_URL)), "GitLab");
            } catch (IOException | UpdateCheckException | RuntimeException e) {
                gitlabError = describe(e);
            }
            try {
                return success(ReleaseFeed.newestGitHub(fetcher.get(GITHUB_URL)), "GitHub");
            } catch (IOException | UpdateCheckException | RuntimeException e) {
                return failure("GitLab: " + gitlabError + "; GitHub: " + describe(e));
            }
        } finally {
            running.set(false);
        }
    }

    private synchronized Result success(ReleaseVersion newest, String source) {
        failing = false;
        if (!newest.isNewerThan(current)) {
            available = null;
            return new Result(Status.UP_TO_DATE, newest, source, null, false);
        }
        boolean first = !newest.equals(announced);
        announced = newest;
        available = newest;
        return new Result(Status.UPDATE_AVAILABLE, newest, source, null, first);
    }

    private synchronized Result failure(String detail) {
        boolean first = !failing;
        failing = true;
        return new Result(Status.FAILED, null, null, detail, first);
    }

    /**
     * Reason text for the console: exception type and message, limited to plain printable ASCII so a
     * hostile server cannot inject colour codes, line breaks or terminal escapes into the log.
     */
    static String describe(Throwable error) {
        if (error instanceof javax.net.ssl.SSLHandshakeException) {
            return "TLS certificate not trusted (intercepted connection or outdated Java trust store)";
        }
        String message = error.getMessage();
        String text = error instanceof UpdateCheckException || message == null || message.isEmpty()
                ? (message == null || message.isEmpty() ? error.getClass().getSimpleName() : message)
                : error.getClass().getSimpleName() + ": " + message;
        StringBuilder out = new StringBuilder(Math.min(text.length(), MAX_DETAIL));
        for (int i = 0; i < text.length() && out.length() < MAX_DETAIL; i++) {
            char c = text.charAt(i);
            out.append(c >= 0x20 && c < 0x7f && c != '&' && c != '§' ? c : '?');
        }
        return out.toString();
    }
}
