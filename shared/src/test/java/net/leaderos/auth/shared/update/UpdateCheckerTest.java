package net.leaderos.auth.shared.update;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateCheckerTest {

    private static final String CURRENT = "1.3.4-siberanka";

    /** Answers by URL; a missing entry is a network failure. */
    private static final class FakeFetcher implements UpdateChecker.Fetcher {
        final Map<String, String> bodies = new HashMap<>();
        final List<String> requested = new ArrayList<>();

        FakeFetcher gitlab(String body) {
            bodies.put(UpdateChecker.GITLAB_URL, body);
            return this;
        }

        FakeFetcher github(String body) {
            bodies.put(UpdateChecker.GITHUB_URL, body);
            return this;
        }

        @Override
        public String get(String url) throws IOException {
            requested.add(url);
            String body = bodies.get(url);
            if (body == null) {
                throw new IOException("connect timed out");
            }
            return body;
        }
    }

    private static String gitlab(String... tags) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < tags.length; i++) {
            out.append(i == 0 ? "" : ",").append("{\"tag_name\":\"").append(tags[i])
                    .append("\",\"upcoming_release\":false,\"assets\":{\"links\":[{\"url\":\"https://evil.example\"}]}}");
        }
        return out.append(']').toString();
    }

    // ---- ReleaseVersion ------------------------------------------------------------------------

    @Test
    void parsesOnlyExactForkReleases() {
        assertEquals("1.3.4-siberanka", ReleaseVersion.parse("1.3.4-siberanka").toString());
        assertEquals("10.0.12-siberanka", ReleaseVersion.parse("10.0.12-siberanka").toString());
        String[] refused = {
                null, "", "1.3.4", "v1.3.4-siberanka", "1.3-siberanka", "1.3.4.5-siberanka", "01.3.4-siberanka",
                "1.3.4-SIBERANKA", "1.3.4-siberanka-rc1", "1.3.4-siberanka ", " 1.3.4-siberanka",
                "1.3.4-siberanka\n&4fake", "1.3.4-siberanka\u001b[31m", "&a9.9.9-siberanka", "§a1.3.5-siberanka",
                "１.3.4-siberanka", "١.3.4-siberanka", "12345.0.0-siberanka", "1.3.4-other",
                "99999999999999999999.0.0-siberanka"
        };
        for (String text : refused) {
            assertNull(ReleaseVersion.parse(text), String.valueOf(text));
        }
    }

    @Test
    void comparesNumerically() {
        assertTrue(ReleaseVersion.parse("1.10.0-siberanka").isNewerThan(ReleaseVersion.parse("1.9.9-siberanka")));
        assertTrue(ReleaseVersion.parse("2.0.0-siberanka").isNewerThan(ReleaseVersion.parse("1.99.99-siberanka")));
        assertFalse(ReleaseVersion.parse("1.3.4-siberanka").isNewerThan(ReleaseVersion.parse("1.3.4-siberanka")));
        assertEquals(ReleaseVersion.parse("1.3.4-siberanka"), ReleaseVersion.parse("1.3.4-siberanka"));
    }

    // ---- ReleaseFeed ---------------------------------------------------------------------------

    @Test
    void picksTheNewestFinalReleaseWhateverTheOrder() throws Exception {
        assertEquals("1.4.0-siberanka", ReleaseFeed.newestGitLab(
                gitlab("1.3.3-siberanka", "1.4.0-siberanka", "1.3.10-siberanka")).toString());
    }

    @Test
    void skipsUpcomingDraftAndPreReleases() throws Exception {
        String gitlabBody = "[{\"tag_name\":\"9.0.0-siberanka\",\"upcoming_release\":true},"
                + "{\"tag_name\":\"8.0.0-siberanka\",\"upcoming_release\":\"no\"},"
                + "{\"tag_name\":\"1.3.5-siberanka\",\"upcoming_release\":false}]";
        assertEquals("1.3.5-siberanka", ReleaseFeed.newestGitLab(gitlabBody).toString());

        String githubBody = "[{\"tag_name\":\"9.0.0-siberanka\",\"draft\":true,\"prerelease\":false},"
                + "{\"tag_name\":\"8.0.0-siberanka\",\"draft\":false,\"prerelease\":true},"
                + "{\"tag_name\":\"1.3.6-siberanka\",\"draft\":false,\"prerelease\":false}]";
        assertEquals("1.3.6-siberanka", ReleaseFeed.newestGitHub(githubBody).toString());
    }

    @Test
    void ignoresHostileOrMalformedEntries() throws Exception {
        String body = "[1, null, \"x\", {\"tag_name\":123}, {\"tag_name\":{\"a\":1}}, {\"tag_name\":\"&4FAKE\"},"
                + "{\"tag_name\":\"9.9.9-siberanka\\n[Server] op granted\"}, {\"tag_name\":\"1.3.5-siberanka\"}]";
        assertEquals("1.3.5-siberanka", ReleaseFeed.newestGitLab(body).toString());
    }

    @Test
    void refusesBodiesThatAreNotAReleaseList() {
        String[] bodies = {"", "null", "{}", "{\"tag_name\":\"9.9.9-siberanka\"}", "[]", "[{\"tag_name\":\"x\"}]",
                "<html>maintenance</html>", "[{\"tag_name\":\"1.3.5-siberanka\"}] trailing", "[{"};
        for (String body : bodies) {
            assertThrows(UpdateCheckException.class, () -> ReleaseFeed.newestGitLab(body), body);
        }
    }

    @Test
    void refusesDeeplyNestedBodiesBeforeParsing() {
        StringBuilder bomb = new StringBuilder();
        for (int i = 0; i < 200_000; i++) {
            bomb.append('[');
        }
        assertThrows(UpdateCheckException.class, () -> ReleaseFeed.newestGitLab(bomb.toString()));
        // Brackets inside strings do not count.
        assertEquals(2, ReleaseFeed.nestingDepth("[{\"tag_name\":\"[[[[[[[[[[[[[[[[[[[[\\\"[[[[\"}]"));
    }

    @Test
    void looksAtABoundedNumberOfEntries() throws Exception {
        String[] tags = new String[ReleaseFeed.MAX_ENTRIES + 1];
        for (int i = 0; i < ReleaseFeed.MAX_ENTRIES; i++) {
            tags[i] = "1.0." + i + "-siberanka";
        }
        tags[ReleaseFeed.MAX_ENTRIES] = "9.9.9-siberanka";
        assertEquals("1.0." + (ReleaseFeed.MAX_ENTRIES - 1) + "-siberanka",
                ReleaseFeed.newestGitLab(gitlab(tags)).toString());
    }

    // ---- UpdateChecker -------------------------------------------------------------------------

    @Test
    void reportsANewerReleaseFromGitLabWithoutAskingGitHub() {
        FakeFetcher fetcher = new FakeFetcher().gitlab(gitlab("1.3.4-siberanka", "1.3.5-siberanka"));
        UpdateChecker checker = new UpdateChecker(CURRENT, fetcher);

        UpdateChecker.Result result = checker.check();
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, result.getStatus());
        assertEquals("1.3.5-siberanka", result.getLatest().toString());
        assertEquals("GitLab", result.getSource());
        assertTrue(result.isFirstNotice());
        assertEquals("1.3.5-siberanka", checker.getAvailable().toString());
        assertEquals(1, fetcher.requested.size());

        // The same release again is not a new notice.
        assertFalse(checker.check().isFirstNotice());
        fetcher.gitlab(gitlab("1.3.6-siberanka"));
        assertTrue(checker.check().isFirstNotice());
    }

    @Test
    void fallsBackToGitHubWhenGitLabFailsOrAnswersGarbage() {
        FakeFetcher down = new FakeFetcher()
                .github("[{\"tag_name\":\"1.4.0-siberanka\",\"draft\":false,\"prerelease\":false}]");
        UpdateChecker.Result result = new UpdateChecker(CURRENT, down).check();
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, result.getStatus());
        assertEquals("GitHub", result.getSource());

        FakeFetcher garbage = new FakeFetcher().gitlab("<html>502</html>")
                .github("[{\"tag_name\":\"1.4.0-siberanka\",\"draft\":false,\"prerelease\":false}]");
        assertEquals("GitHub", new UpdateChecker(CURRENT, garbage).check().getSource());
    }

    @Test
    void upToDateAndOlderReleasesAreNotAnnounced() {
        UpdateChecker same = new UpdateChecker(CURRENT, new FakeFetcher().gitlab(gitlab("1.3.4-siberanka")));
        assertEquals(UpdateChecker.Status.UP_TO_DATE, same.check().getStatus());
        assertNull(same.getAvailable());

        UpdateChecker newer = new UpdateChecker("2.0.0-siberanka", new FakeFetcher().gitlab(gitlab("1.3.5-siberanka")));
        assertEquals(UpdateChecker.Status.UP_TO_DATE, newer.check().getStatus());
    }

    @Test
    void aWithdrawnReleaseClearsTheNotice() {
        FakeFetcher fetcher = new FakeFetcher().gitlab(gitlab("1.3.5-siberanka"));
        UpdateChecker checker = new UpdateChecker(CURRENT, fetcher);
        checker.check();
        assertNotNull(checker.getAvailable());
        fetcher.gitlab(gitlab("1.3.4-siberanka"));
        checker.check();
        assertNull(checker.getAvailable());
    }

    @Test
    void failuresAreReportedOnceAndKeepTheLastKnownRelease() {
        FakeFetcher fetcher = new FakeFetcher().gitlab(gitlab("1.3.5-siberanka"));
        UpdateChecker checker = new UpdateChecker(CURRENT, fetcher);
        checker.check();
        fetcher.bodies.clear();

        UpdateChecker.Result first = checker.check();
        assertEquals(UpdateChecker.Status.FAILED, first.getStatus());
        assertTrue(first.isFirstNotice());
        assertTrue(first.getDetail().startsWith("GitLab: "));
        assertTrue(first.getDetail().contains("; GitHub: "));
        assertFalse(checker.check().isFirstNotice());
        assertEquals("1.3.5-siberanka", checker.getAvailable().toString());

        fetcher.gitlab(gitlab("1.3.5-siberanka"));
        checker.check();
        fetcher.bodies.clear();
        assertTrue(checker.check().isFirstNotice());
    }

    @Test
    void nonReleaseBuildsNeverTouchTheNetwork() {
        FakeFetcher fetcher = new FakeFetcher().gitlab(gitlab("1.3.5-siberanka"));
        for (String version : new String[]{null, "1.3.4-SNAPSHOT", "1.3.4", "dev"}) {
            UpdateChecker checker = new UpdateChecker(version, fetcher);
            assertNull(checker.getCurrent());
            assertEquals(UpdateChecker.Status.UNSUPPORTED_VERSION, checker.check().getStatus());
        }
        assertTrue(fetcher.requested.isEmpty());
    }

    @Test
    void onlyOneCheckRunsAtATime() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        UpdateChecker checker = new UpdateChecker(CURRENT, url -> {
            inside.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return gitlab("1.3.5-siberanka");
        });
        AtomicReference<UpdateChecker.Result> first = new AtomicReference<>();
        Thread thread = new Thread(() -> first.set(checker.check()));
        thread.start();
        assertTrue(inside.await(5, TimeUnit.SECONDS));
        assertEquals(UpdateChecker.Status.BUSY, checker.check().getStatus());
        release.countDown();
        thread.join(5000);
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, first.get().getStatus());
    }

    @Test
    void anUnexpectedErrorInAFetcherIsContained() {
        UpdateChecker checker = new UpdateChecker(CURRENT, url -> {
            throw new IllegalStateException("boom");
        });
        assertEquals(UpdateChecker.Status.FAILED, checker.check().getStatus());
    }

    @Test
    void failureDetailsCannotInjectIntoTheConsole() {
        String detail = UpdateChecker.describe(new IOException("bad\r\n[Server] &4§cfake\u001b[2J" + repeat('x', 500)));
        for (char c : detail.toCharArray()) {
            assertTrue(c >= 0x20 && c < 0x7f && c != '&', "unsafe char " + (int) c);
        }
        assertTrue(detail.length() <= 100);
        assertTrue(UpdateChecker.describe(new javax.net.ssl.SSLHandshakeException("PKIX path building failed"))
                .startsWith("TLS certificate not trusted"));
    }

    @Test
    void releasePageIsBuiltLocally() {
        assertEquals("https://gitlab.com/siberanka/leaderos-auth-plus/-/releases/1.3.5-siberanka",
                UpdateChecker.releasePage(ReleaseVersion.parse("1.3.5-siberanka")));
    }

    // ---- HttpsFetcher --------------------------------------------------------------------------

    @Test
    void onlyTheTwoReleaseApisCanBeFetched() throws Exception {
        HttpsFetcher.checkUrl(UpdateChecker.GITLAB_URL);
        HttpsFetcher.checkUrl(UpdateChecker.GITHUB_URL);
        String[] refused = {
                "http://gitlab.com/api/v4/projects/1/releases", "https://gitlab.com:8443/api", "https://evil.com/",
                "https://gitlab.com.evil.com/", "https://user:pw@gitlab.com/", "https://api.github.com/#x",
                "file:///etc/passwd", "jar:https://gitlab.com/a.jar!/", "ftp://gitlab.com/", "not a url",
                "https://github.com/siberanka/leaderos-auth-plus"
        };
        for (String url : refused) {
            assertThrows(IOException.class, () -> HttpsFetcher.checkUrl(url), url);
        }
        assertThrows(IOException.class, () -> new HttpsFetcher().get("http://gitlab.com/"));
    }

    @Test
    void bodiesAreReadUpToTheLimit() throws Exception {
        assertEquals("[]", HttpsFetcher.readBounded(new ByteArrayInputStream("[]".getBytes("UTF-8"))));
        InputStream endless = new InputStream() {
            @Override
            public int read() {
                return '[';
            }
        };
        assertThrows(IOException.class, () -> HttpsFetcher.readBounded(endless));
    }

    // ---- UpdateNotices -------------------------------------------------------------------------

    @Test
    void eachAdminIsToldOncePerReleasePerConnection() {
        UpdateNotices notices = new UpdateNotices();
        UUID admin = UUID.randomUUID();
        ReleaseVersion v135 = ReleaseVersion.parse("1.3.5-siberanka");
        assertTrue(notices.claim(admin, v135));
        assertFalse(notices.claim(admin, v135));
        assertTrue(notices.claim(admin, ReleaseVersion.parse("1.3.6-siberanka")));
        notices.forget(admin);
        assertTrue(notices.claim(admin, v135));
        assertFalse(notices.claim(null, v135));
        assertFalse(notices.claim(admin, null));
    }

    private static String repeat(char c, int count) {
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            out.append(c);
        }
        return out.toString();
    }
}
