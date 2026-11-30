package dev.nasawa.configlauncher.fetch

import org.junit.Assert.assertEquals
import org.junit.Test

/** #403: Pragma's scheduler copy (final, revised 2026-11-29 15:57), word for word. */
class FetchWarningsCopyTest {
    @Test fun theHourlyCapSentenceIsPragmasAndTheWindowIsRolling() {
        assertEquals(
            """elements[2].data.sources[1]: "https://ha.example.com" was asked for data 60 times in the last hour, so fetching from it pauses until the oldest of those is an hour old. Use a longer every on the sources that fetch from this site.""",
            FetchWarnings.budgetReached("elements[2].data.sources[1]", "https://ha.example.com:443"),
        )
        // A port other than the default is part of the shown origin; no URL path, query or secret is.
        assertEquals(
            """elements[0].data.sources[0]: "http://ha.lan:8123" was asked for data 60 times in the last hour, so fetching from it pauses until the oldest of those is an hour old. Use a longer every on the sources that fetch from this site.""",
            FetchWarnings.budgetReached("elements[0].data.sources[0]", "http://ha.lan:8123"),
        )
    }
}
