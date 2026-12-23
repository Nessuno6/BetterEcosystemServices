package com.deangelis.bes.plugin.intelligence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionSyncPlannerTest {

    @Test
    fun syncPlanRequestsMissingAndNewerItemsAndPushesLocalNewer() {
        val local = CollectionSyncPlanner.Manifest(
            collections = mapOf(
                "col_1" to CollectionSyncPlanner.CollectionStub("col_1", 100L),
                "col_local" to CollectionSyncPlanner.CollectionStub("col_local", 300L),
            ),
            items = mapOf(
                "item_same" to CollectionSyncPlanner.ItemStub("item_same", 200L, true, 50_000L, "sha_a"),
                "item_local_newer" to CollectionSyncPlanner.ItemStub("item_local_newer", 500L, true, 60_000L, "sha_b"),
                "item_missing_media" to CollectionSyncPlanner.ItemStub("item_missing_media", 200L, false, 0L, ""),
            ),
            tombstones = emptyMap(),
        )
        val remote = CollectionSyncPlanner.Manifest(
            collections = mapOf(
                "col_1" to CollectionSyncPlanner.CollectionStub("col_1", 250L),
            ),
            items = mapOf(
                "item_same" to CollectionSyncPlanner.ItemStub("item_same", 200L, true, 50_000L, "sha_a"),
                "item_local_newer" to CollectionSyncPlanner.ItemStub("item_local_newer", 300L, true, 60_000L, "sha_old"),
                "item_missing_media" to CollectionSyncPlanner.ItemStub("item_missing_media", 200L, true, 40_000L, "sha_c"),
                "item_remote_only" to CollectionSyncPlanner.ItemStub("item_remote_only", 400L, true, 80_000L, "sha_d"),
            ),
            tombstones = emptyMap(),
        )

        val plan = CollectionSyncPlanner.computePlan(local, remote)

        assertEquals(listOf("col_1"), plan.collectionsToRequest)
        assertEquals(listOf("col_local"), plan.collectionsToPush)
        assertEquals(listOf("item_remote_only"), plan.itemsToRequest)
        assertEquals(listOf("item_missing_media"), plan.mediaToRequest)
        assertEquals(listOf("item_local_newer"), plan.itemsToPush)
        assertTrue(plan.mediaToPush.isEmpty())
    }

    @Test
    fun tombstoneSupersedesOlderItemAndDoesNotResurrect() {
        val local = CollectionSyncPlanner.Manifest(
            collections = emptyMap(),
            items = mapOf(
                "item_del" to CollectionSyncPlanner.ItemStub("item_del", 100L, false, 0L, ""),
            ),
            tombstones = mapOf(
                ("item" to "item_gone_local") to CollectionSyncPlanner.TombstoneStub("item", "item_gone_local", 500L),
            ),
        )
        val remote = CollectionSyncPlanner.Manifest(
            collections = emptyMap(),
            items = mapOf(
                "item_gone_local" to CollectionSyncPlanner.ItemStub("item_gone_local", 400L, false, 0L, ""),
            ),
            tombstones = mapOf(
                ("item" to "item_del") to CollectionSyncPlanner.TombstoneStub("item", "item_del", 300L),
            ),
        )

        val plan = CollectionSyncPlanner.computePlan(local, remote)

        assertEquals(1, plan.tombstonesToApplyLocally.size)
        assertEquals("item_del", plan.tombstonesToApplyLocally.first().entityId)
        assertEquals(1, plan.tombstonesToPush.size)
        assertEquals("item_gone_local", plan.tombstonesToPush.first().entityId)
        assertTrue(plan.itemsToRequest.isEmpty())
        assertTrue(plan.itemsToPush.isEmpty())
    }
}
