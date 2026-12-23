package io.github.originalrecipe1.unfurlit.ui.history

import androidx.paging.ItemSnapshotList
import androidx.paging.LoadState
import io.github.originalrecipe1.unfurlit.domain.model.HistoryEntry
import io.github.originalrecipe1.unfurlit.domain.model.HistoryMediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryItemMetadataTest {
    @Test
    fun retainedCallbacksTolerateEmptyAndShorterSnapshots() {
        val initialItems = listOf(HistoryListItem.Day(1_000)) + (1L..100L).map { visit(it) }
        val replacements = listOf(emptyList(), listOf(HistoryListItem.Day(2_000), visit(201)))

        for (replacement in replacements) {
            var snapshot = ItemSnapshotList<HistoryListItem>(0, 0, initialItems)
            val key = { index: Int -> snapshot.historyItemKey(index) }
            val contentType = { index: Int -> snapshot.historyItemContentType(index) }

            assertEquals("day-1000", key(0))
            assertEquals("day", contentType(0))
            for (index in listOf(1, 36, 70, 100)) {
                assertEquals("visit-$index", key(index))
                assertEquals("entry", contentType(index))
            }

            snapshot = ItemSnapshotList(0, 0, replacement)

            // Invoke the original callbacks with every now-stale layout index.
            for (index in replacement.size until initialItems.size) {
                assertEquals("pending-$index", key(index))
                assertEquals("pending", contentType(index))
                assertFalse(initialItems.any { it.key == key(index) })
            }
            if (replacement.isNotEmpty()) {
                assertEquals("day-2000", key(0))
                assertEquals("day", contentType(0))
                assertEquals("visit-201", key(1))
                assertEquals("entry", contentType(1))
            }
        }
    }

    @Test
    fun unloadedSlotsUsePendingKeysAndOneContentType() {
        val snapshot = ItemSnapshotList<HistoryListItem>(1, 2, listOf(HistoryListItem.Day(1_000), visit(1)))
        for (index in listOf(0, 3, 4)) {
            assertEquals("pending-$index", snapshot.historyItemKey(index))
            assertEquals("pending", snapshot.historyItemContentType(index))
        }
        assertEquals("day-1000", snapshot.historyItemKey(1))
        assertEquals("day", snapshot.historyItemContentType(1))
        assertEquals("visit-1", snapshot.historyItemKey(2))
        assertEquals("entry", snapshot.historyItemContentType(2))
    }

    @Test
    fun rowsLaidOutBeforePagesMovedAreNotCurrent() {
        val before = ItemSnapshotList<HistoryListItem>(0, 0, (200L downTo 101L).map { visit(it) })
        // Paging dropped the 50 newest rows and appended 50 older ones: same size, shifted.
        val after = ItemSnapshotList<HistoryListItem>(0, 0, (150L downTo 51L).map { visit(it) })

        assertTrue(before.isCurrentRow(99, "visit-101"))
        // The row is still laid out at index 99, where the snapshot now ends with visit 51.
        assertFalse(after.isCurrentRow(99, "visit-101"))
        assertTrue(after.isCurrentRow(49, "visit-101"))
        assertFalse(after.isCurrentRow(100, "visit-101"))
        assertFalse(after.isCurrentRow(-1, "visit-101"))
    }

    @Test
    fun statusRowsAboveTheItemsAreCounted() {
        val idle = LoadState.NotLoading(endOfPaginationReached = false)
        val error = LoadState.Error(IllegalStateException())
        assertEquals(0, historyLeadingItemCount(idle, idle))
        assertEquals(1, historyLeadingItemCount(error, idle))
        assertEquals(1, historyLeadingItemCount(idle, LoadState.Loading))
        assertEquals(2, historyLeadingItemCount(error, error))
    }

    private fun visit(id: Long) = HistoryListItem.Visit(
        HistoryEntry(id, "https://example.com/$id", null, "Visit $id", null,
            HistoryMediaKind.Video, 1, null, 1_000),
        day = 1_000,
    )
}
