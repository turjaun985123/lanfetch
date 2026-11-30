package com.lanfetch.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentPlannerTest {

    @Test fun planCoversFileExactly() {
        val total = 10_000_001L
        val segs = SegmentPlanner.plan(total, 8)
        assertEquals(total, segs.sumOf { it.length })
        assertEquals(0L, segs.first().start)
        assertEquals(total - 1, segs.last().end)
        for (i in 1 until segs.size) {
            assertEquals(segs[i - 1].end + 1, segs[i].start)
        }
    }

    @Test fun smallFileGetsOneSegment() {
        val segs = SegmentPlanner.plan(1000, 8)
        assertEquals(1, segs.size)
        assertEquals(1000L, segs[0].length)
    }

    @Test fun emptyForUnknownSize() {
        assertTrue(SegmentPlanner.plan(-1, 8).isEmpty())
        assertTrue(SegmentPlanner.plan(0, 8).isEmpty())
    }

    @Test fun encodeDecodeRoundTrip() {
        val segs = SegmentPlanner.plan(5_000_000, 4).mapIndexed { index, segment ->
            if (index == 1) segment.withDownloaded(12345) else segment
        }
        val decoded = SegmentPlanner.decode(SegmentPlanner.encode(segs))
        assertEquals(segs.size, decoded.size)
        assertEquals(12345L, decoded[1].downloaded)
        assertEquals(segs[2].start, decoded[2].start)
        assertEquals(segs[3].end, decoded[3].end)
    }

    @Test fun resumeDigestSurvivesPersistenceAndLegacyProgressIsUntrusted() {
        val digest = "a".repeat(64)
        val segment = Segment(0, 0, 99, downloaded = 40, sha256 = digest)
        assertEquals(segment, SegmentPlanner.decode(SegmentPlanner.encode(listOf(segment))).single())
        assertEquals(digest, segment.withDownloaded(40).sha256)
        assertEquals(null, segment.withDownloaded(41).sha256)

        val legacy = SegmentPlanner.decode("0-99-40").single()
        assertEquals(40L, legacy.downloaded)
        assertEquals(null, legacy.sha256)
    }

    @Test fun unknownLengthSegmentDoesNotOverflowAndSurvivesPersistence() {
        val open = Segment(0, 0, Segment.OPEN_END)
        assertTrue(open.openEnded)
        assertEquals(Long.MAX_VALUE, open.length)
        assertEquals(123L, open.withDownloaded(123).downloaded)
        assertEquals(listOf(open.withDownloaded(123)), SegmentPlanner.decode(SegmentPlanner.encode(listOf(open.withDownloaded(123)))))
    }

    @Test fun malformedPlanIsRejectedInsteadOfRenumberingSegments() {
        assertTrue(SegmentPlanner.decode("0-99-10;bad;200-299-0").isEmpty())
    }

    @Test fun respectsRequestedSegmentCap() {
        val segs = SegmentPlanner.plan(100_000_000, 4)
        assertEquals(4, segs.size)
    }
}
