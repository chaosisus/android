package us.chaosis.music

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File

class PlaybackTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var fixture: Fixture
    private lateinit var scenario: ActivityScenario<CatalogueActivity>
    private lateinit var app: CatalogueActivity
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val alpha get() = app.lookup.getValue("Alpha")
    private val beta get() = app.lookup.getValue("Beta")
    private val first get() = alpha.records.first()
    private val third get() = beta.records.first()

    @Before fun start() {
        check(context.packageName.endsWith(".qa"))
        fixture = Fixture()
        context.getSharedPreferences("native-catalogue", 0).edit().clear().commit()
        context.getSharedPreferences("downloads", 0).edit().clear().commit()
        File(context.filesDir, "app.json").writeText(fixture.catalogue.toString())
        scenario = ActivityScenario.launch(CatalogueActivity::class.java)
        scenario.onActivity { app = it }
        await { app.player != null && app.bands.size == 5 }
    }

    @After fun finish() {
        if (::scenario.isInitialized) {
            scenario.onActivity { it.closePlayer() }
            scenario.close()
        }
        if (::fixture.isInitialized) fixture.server.shutdown()
    }

    private fun await(condition: () -> Boolean) = ui.waitUntil(10000) { ui.runOnUiThread(condition) }
    private fun playing(title: String) = await {
        val player = app.player!!
        player.isPlaying && player.currentPosition > 0 &&
            player.mediaMetadata.title.toString() == title && player.currentMediaItem?.mediaId == app.release?.key
    }

    @Test fun savedViewKeepsControlsAndScrollAcrossNavigation() {
        ui.runOnIdle {
            app.stars.clear()
            listOf("Alpha", "Beta", "Delta", "Gamma").forEachIndexed { index, slug ->
                app.lookup.getValue(slug).records.forEach { record ->
                    val key = record.getString("key")
                    app.stars[key] = JSONObject().put("slug", slug).put("key", key).put("at", index.toLong())
                }
            }
        }
        val saved = ui.onNodeWithContentDescription("saved")
        val alphaHeading = ui.onNodeWithText("Alpha")
        val betaHeading = ui.onNodeWithText("Beta")
        saved.performClick()
        ui.onNodeWithContentDescription("show as shelves").assertIsDisplayed()
        assertTrue(alphaHeading.getUnclippedBoundsInRoot().top < betaHeading.getUnclippedBoundsInRoot().top)

        val filter = ui.onNode(hasSetTextAction())
        filter.performTextInput("lp")
        filter.performImeAction()
        ui.onNodeWithText("last added").performClick()
        ui.onNodeWithContentDescription("show as shelves").performClick()
        ui.onNodeWithText("Gamma").assertIsDisplayed()
        val savedList = ui.onNode(hasScrollToKeyAction() and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        savedList.performScrollToKey("band:Alpha")
        val before = alphaHeading.getUnclippedBoundsInRoot().top

        ui.onNodeWithContentDescription("search").performClick()
        saved.performClick()
        ui.onNodeWithText("lp").assertIsDisplayed()
        ui.onNodeWithContentDescription("show as list").assertIsDisplayed()
        assertEquals(before, alphaHeading.getUnclippedBoundsInRoot().top)

        alphaHeading.performClick()
        ui.onNodeWithText("First").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("back").performClick()
        assertEquals(before, alphaHeading.getUnclippedBoundsInRoot().top)
    }

    @Test fun changingSavedOrderShowsTheStartOfTheList() {
        ui.runOnIdle {
            app.stars.clear()
            listOf("Alpha", "Beta", "Delta", "Gamma").forEachIndexed { index, slug ->
                val key = app.lookup.getValue(slug).records.first().getString("key")
                app.stars[key] = JSONObject().put("slug", slug).put("key", key).put("at", index.toLong())
            }
        }
        ui.onNodeWithContentDescription("saved").performClick()
        ui.onNodeWithContentDescription("show as shelves").performClick()
        ui.onNodeWithText("Alpha").assertIsDisplayed()

        ui.onNodeWithText("last added").performClick()
        ui.onNodeWithText("Gamma").assertIsDisplayed()
        ui.onNodeWithText("a-z").performClick()
        ui.onNodeWithText("Alpha").assertIsDisplayed()
    }

    @Test fun fullAlbumPublishesCatalogueTitleToMediaController() {
        val record = JSONObject(first.toString()).put("title", "5 Pieces Songs")
        record.getJSONObject("listen").getJSONObject("embed").put("type", "youtube")
        val release = ui.runOnIdle { app.releaseFor(alpha, record, false)!! }
        val dir = Library.cached(context, release.key)
        dir.mkdirs()
        try {
            fixture.server.url("/silent.wav").toUrl().openStream().use { input ->
                File(dir, "ep.wav").outputStream().use { input.copyTo(it) }
            }
            File(dir, "tracks.json").writeText("""[["Alpha - 5 Pieces Songs (1999) [Full EP]", "ep.wav"]]""")
            ui.runOnIdle { app.playRecord(listOf(alpha to record), 0) }
            playing("5 Pieces Songs")
            ui.runOnIdle {
                assertEquals("Alpha", app.player!!.mediaMetadata.artist)
                assertEquals("5 Pieces Songs", app.player!!.mediaMetadata.albumTitle)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun transientFailureRecoversWithoutAnotherTap() {
        fixture.fail = true
        ui.runOnIdle { app.play(alpha, first, false) }
        await { fixture.server.requestCount > 0 }
        fixture.fail = false
        playing("First")
    }

    @Test fun emptyControllerRestoresPausedTrackAndPosition() {
        val multi = JSONObject(first.toString())
        multi.getJSONObject("listen").put("url", fixture.server.url("/Multi").toString())
        ui.runOnIdle { app.play(alpha, multi, false, 1) }
        playing("Last")
        ui.runOnIdle { app.player!!.pause(); app.player!!.seekTo(4200) }
        val prefs = context.getSharedPreferences("native-catalogue", 0)
        await { prefs.getLong("position", 0) == 4200L && prefs.getInt("index", 0) == 1 }
        ui.runOnIdle { app.player!!.clearMediaItems() }
        scenario.recreate()
        scenario.onActivity { app = it }
        await { app.player?.playbackState == Player.STATE_READY && app.bands.size == 5 }
        ui.runOnIdle {
            assertFalse(app.player!!.playWhenReady)
            assertEquals("Last", app.player!!.mediaMetadata.title)
            assertEquals(4200L, app.player!!.currentPosition)
            app.togglePlayback()
        }
        playing("Last")
    }

    @Test fun replacingPlayingQueueCannotStartTheFollowingBand() {
        ui.runOnIdle { app.play(alpha, first, false) }
        playing("First")
        ui.runOnIdle { app.playRecord(listOf(beta to third, alpha to alpha.records.last()), 0) }
        playing("Third")
        await { app.player!!.currentPosition > 1500 }
        ui.runOnIdle {
            assertEquals("Third", app.player!!.mediaMetadata.title)
            assertEquals("Third", app.release!!.title)
            assertEquals("Second", app.upNext()!!.second.getString("title"))
            assertEquals(4, fixture.server.requestCount) // Two album pages and two audio files.
            assertFalse(Library.saved(app, app.release!!))
            app.closePlayer()
        }
        await { app.player!!.mediaItemCount == 0 }
        ui.runOnIdle { assertNull(app.release); assertNull(app.upNext()) }
    }

    @Test fun cancelledSlowSelectionCannotTakeOverPlayer() {
        val slow = JSONObject(first.toString())
        slow.getJSONObject("listen").put("url", fixture.server.url("/Slow").toString())
        ui.runOnIdle { app.play(alpha, slow, false) }
        await { fixture.server.requestCount > 0 }
        ui.runOnIdle { app.play(beta, third, false) }
        playing("Third")
        await { app.player!!.currentPosition > 1800 }
        ui.runOnIdle { assertEquals("Third", app.player!!.mediaMetadata.title) }
    }

    @Test fun naturalEndAdvancesOnceAndStopsAtEndOfRow() {
        ui.runOnIdle { app.playRecord(listOf(alpha to first, beta to third), 0) }
        playing("First")
        ui.runOnIdle { app.player!!.seekTo(14800) }
        playing("Third")
        ui.runOnIdle {
            assertNull(app.upNext())
            app.player!!.seekTo(14800)
        }
        await { app.player!!.playbackState == Player.STATE_ENDED }
        ui.runOnIdle { assertEquals("Third", app.release!!.title) }
    }

    @Test fun bandOrderFinishesBandThenSkipsUnplayableBands() {
        ui.runOnIdle { app.play(alpha, first, false, bandOrder = listOf(alpha, app.lookup.getValue("Empty"), beta)) }
        playing("First")
        ui.runOnIdle { app.skip(1) }
        playing("Second")
        ui.runOnIdle { app.playNext() }
        playing("Third")
        ui.runOnIdle { assertNull(app.upNext()) }
    }

    @Test fun repeatAndTrackNavigationStayInTheAlbum() {
        val multi = JSONObject(first.toString())
        multi.getJSONObject("listen").put("url", fixture.server.url("/Multi").toString())
        ui.runOnIdle { app.playRecord(listOf(alpha to multi, beta to third), 0) }
        playing("Multi")
        ui.runOnIdle { app.skip(1) }
        playing("Last")
        ui.runOnIdle {
            app.player!!.repeatMode = Player.REPEAT_MODE_ALL
            app.player!!.seekTo(14800)
        }
        playing("Multi")
        ui.runOnIdle { app.player!!.repeatMode = Player.REPEAT_MODE_OFF }
    }

    @Test fun failureWaitsForRetryInsteadOfStartingAnotherAlbum() {
        fixture.fail = true
        ui.runOnIdle { app.playRecord(listOf(alpha to first, beta to third), 0) }
        await { app.notice.isNotEmpty() && !app.resolving }
        ui.runOnIdle {
            assertFalse(app.player!!.isPlaying)
            assertEquals("First", app.release!!.title)
            fixture.fail = false
            app.togglePlayback()
        }
        playing("First")
        ui.runOnIdle { assertEquals(beta, app.upNext()!!.first) }
    }

    @Test fun recordsDiscoverOpensFullPlayerWithTheSelectedRecord() {
        ui.onNodeWithText("records").performClick()
        ui.onNode(hasText("discover") and !hasContentDescription("discover")).performClick()
        ui.onNodeWithContentDescription("minimize player").assertIsDisplayed()
        await { app.player!!.isPlaying }
        ui.runOnIdle { assertEquals(app.release!!.title, app.player!!.mediaMetadata.albumTitle) }
    }

    @Test fun discoveryTabsSwitchFeedsFromGridAndAlbum() {
        val bands = ui.onNodeWithText("bands")
        val records = ui.onNodeWithText("records")
        bands.assertIsSelected()
        records.performClick().assertIsSelected()
        ui.onAllNodesWithText("see all").onFirst().performClick()
        ui.onNodeWithContentDescription("back").assertIsDisplayed()
        bands.performClick().assertIsSelected()
        ui.onNodeWithContentDescription("back").assertDoesNotExist()

        records.performClick()
        ui.onAllNodesWithText("see all").onFirst().performClick()
        ui.onNodeWithText("Third").performClick()
        ui.onNodeWithContentDescription("play album").assertIsDisplayed()
        records.assertIsSelected()
        bands.performClick().assertIsSelected()
        ui.onNodeWithContentDescription("play album").assertDoesNotExist()
        records.performClick().assertIsSelected()
        ui.onNodeWithContentDescription("back").assertDoesNotExist()
    }

    @Test fun seeAllOpensAtTheTopAfterSwitchingFeedsFromABand() {
        ui.runOnIdle {
            app.bands = (1..40).map { i ->
                val listen = JSONObject().put("url", "https://example.invalid/$i").put("embed", JSONObject().put("type", "bandcamp"))
                val record = JSONObject().put("title", "Record $i").put("key", "Record $i").put("type", "lp").put("year", 2002).put("listen", listen)
                Band(JSONObject().put("slug", "band-$i").put("name", "Band $i").put("releases", org.json.JSONArray().put(record)))
            } + alpha
        }
        val bands = ui.onNode(hasText("bands") and isSelectable())
        val records = ui.onNode(hasText("records") and isSelectable())
        fun seeAll() {
            ui.waitUntil(5000) { ui.onAllNodesWithText("see all").fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodesWithText("see all").onFirst().performClick()
        }
        fun openLastBand() {
            ui.onNode(hasScrollToIndexAction()).performScrollToIndex(40)
            ui.onNodeWithText("Alpha").performClick()
            ui.onNodeWithText("First").assertExists()
        }

        seeAll()
        openLastBand()
        ui.onNodeWithContentDescription("back").performClick()
        ui.onNodeWithText("Alpha").assertIsDisplayed()

        openLastBand()
        records.performClick()
        bands.performClick()
        seeAll()
        ui.onNodeWithText("Band 1").assertIsDisplayed()

        openLastBand()
        records.performClick()
        seeAll()
        ui.onNodeWithText("Record 1").assertIsDisplayed()
    }

    @Test fun importQueuesDownloadsAndShowsOfflineCopiesInBothSavedLayouts() {
        val release = app.releaseFor(alpha, first, false)!!
        val rows = org.json.JSONArray("""[{"slug":"Alpha","key":"First","title":"First","at":1}]""")
        ui.runOnIdle { app.importBookmarks(rows) }
        await { Library.isKept(app, release.key) && app.downloads[release.key] == "Saved" }
        val requests = fixture.server.requestCount
        assertTrue(requests >= 2)
        ui.runOnIdle { app.importBookmarks(rows) }
        ui.onNodeWithContentDescription("saved").performClick()
        ui.onNodeWithText("Downloaded").assertExists()
        ui.onNodeWithContentDescription("show as shelves").performClick()
        ui.onNodeWithText("Downloaded").assertExists()
        assertEquals(requests, fixture.server.requestCount)
        ui.runOnIdle { app.star(alpha, first) }
    }

    @Test fun albumShowsCompletedTracksBeforeTheWholeDownloadFinishes() {
        val multi = JSONObject(first.toString())
        multi.getJSONObject("listen").put("url", fixture.server.url("/Multi").toString())
        val release = app.releaseFor(alpha, multi, false)!!
        val gate = java.util.concurrent.CountDownLatch(1)
        fixture.holdLastTrack = gate
        try {
            ui.runOnIdle {
                app.preview = Preview(alpha, multi) {}
                app.star(alpha, multi)
            }
            await { DownloadService.progress[release.key]?.track == 2 }
            ui.onNodeWithText("Track 2 of 2").assertExists()
            ui.onNodeWithText("50% overall").assertExists()
            ui.onNodeWithContentDescription("track complete").performScrollTo().assertIsDisplayed()
            assertFalse(Library.isKept(app, release.key))
        } finally {
            gate.countDown()
        }
        await { app.downloads[release.key] == "Saved" }
        ui.onNodeWithText("Downloaded").assertExists()
        ui.onAllNodesWithContentDescription("downloaded").assertCountEquals(2)
        ui.runOnIdle { app.star(alpha, multi) }
    }

    @Test fun nextWrapsToFirstDownloadedTrack() = skipAfterDownload(1, 1, "Multi")

    @Test fun previousWrapsToLastDownloadedTrack() = skipAfterDownload(0, -1, "Last")

    @Test fun shuffleUsesPlayerOrderAfterDownload() = skipAfterDownload(0, 1, null)

    private fun skipAfterDownload(start: Int, step: Int, expected: String?) {
        val shuffle = expected == null
        val album = if (shuffle) "Shuffle" else "Multi"
        val multi = JSONObject(first.toString())
        multi.getJSONObject("listen").put("url", fixture.server.url("/$album").toString())
        val release = app.releaseFor(alpha, multi, false)!!
        ui.runOnIdle { app.play(alpha, multi, false, start) }
        playing(if (start == 0) album else "Last")
        ui.runOnIdle {
            app.player!!.pause()
            app.player!!.shuffleModeEnabled = shuffle
            app.player!!.repeatMode = Player.REPEAT_MODE_ALL
            app.star(alpha, multi)
        }
        try {
            await { app.downloads[release.key] == "Saved" && !DownloadService.saving(release.key) }
            val title = expected ?: ui.runOnIdle {
                val player = app.player!!
                assertTrue(player.shuffleModeEnabled)
                player.getMediaItemAt(player.nextMediaItemIndex).mediaMetadata.title.toString()
            }
            if (step > 0) ui.onNodeWithContentDescription("next track").assertIsEnabled().performClick()
            else ui.runOnIdle { app.skip(step) }
            await { app.player!!.currentMediaItem?.mediaMetadata?.extras?.getBoolean("offline") == true }
            ui.runOnIdle { assertEquals(title, app.player!!.currentMediaItem!!.mediaMetadata.title.toString()) }
        } finally {
            ui.runOnIdle {
                app.player!!.repeatMode = Player.REPEAT_MODE_OFF
                app.player!!.shuffleModeEnabled = false
                app.star(alpha, multi)
            }
        }
    }

    @Test fun missingBookmarkWaitsForForeground() {
        val release = app.releaseFor(alpha, first, false)!!
        val rows = org.json.JSONArray("""[{"slug":"Alpha","key":"First","title":"First","at":1}]""")
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.importBookmarks(rows) }
            assertNull(fixture.server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        await { Library.isKept(app, release.key) && app.downloads[release.key] == "Saved" }
        ui.runOnIdle { app.star(alpha, first) }
    }

    @Test fun trackSelectionUsesDownloadEvenWhenTheQueueStartedOnline() {
        val multi = JSONObject(first.toString())
        multi.getJSONObject("listen").put("url", fixture.server.url("/Multi").toString())
        val release = app.releaseFor(alpha, multi, false)!!
        ui.runOnIdle { app.play(alpha, multi, false) }
        playing("Multi")
        ui.runOnIdle { app.star(alpha, multi) }
        await { Library.isKept(app, release.key) && !DownloadService.saving(release.key) }
        fixture.fail = true
        val requests = fixture.server.requestCount
        ui.runOnIdle { app.play(alpha, multi, false, 1) }
        playing("Last")
        ui.runOnIdle {
            assertTrue(app.player!!.currentMediaItem!!.mediaMetadata.extras!!.getBoolean("offline"))
            assertEquals(requests, fixture.server.requestCount)
            app.closePlayer()
            app.star(alpha, multi)
        }
    }

    @Test fun bookmarkSurvivesRecreationAndPlaysOffline() {
        val release = app.releaseFor(alpha, first, false)!!
        ui.runOnIdle { app.star(alpha, first) }
        await { Library.isKept(app, release.key) && !DownloadService.saving(release.key) }
        scenario.recreate()
        scenario.onActivity { app = it }
        await { app.bands.size == 5 && app.player != null }
        fixture.fail = true
        val requests = fixture.server.requestCount
        ui.runOnIdle {
            assertTrue(app.stars.containsKey("First"))
            app.play(alpha, first, false)
        }
        playing("First")
        assertEquals(requests, fixture.server.requestCount)
        ui.runOnIdle { app.closePlayer(); app.star(alpha, first) }
        await { Library.isCached(app, release.key) && !Library.isKept(app, release.key) }
    }

    @Test fun searchRestoresScrolledResultsAcrossTabs() {
        ui.runOnIdle {
            app.bands = (1..40).map { i ->
                Band(JSONObject().put("slug", "match-$i").put("name", "Match $i"))
            }
        }
        ui.onNodeWithContentDescription("search").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Match")
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(24)
        ui.onNodeWithText("Match 25").assertIsDisplayed()
        ui.onNodeWithContentDescription("saved").performClick()
        ui.waitForIdle()
        ui.onNodeWithContentDescription("search").performClick()
        ui.onNodeWithText("Match 25").assertIsDisplayed()
        ui.onNodeWithText("Match 1").assertDoesNotExist()
    }

    @Test fun searchAndGridToggleKeepMatchingBand() {
        ui.onNodeWithContentDescription("search").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Third")
        ui.waitUntil(5000) { ui.onAllNodesWithText("Alpha").fetchSemanticsNodes().isEmpty() && ui.onAllNodesWithText("Beta").fetchSemanticsNodes().size == 1 }
        ui.onNodeWithText("Beta").assertIsDisplayed()
        ui.onNodeWithContentDescription("toggle layout").performClick()
        ui.onNodeWithText("Beta").performClick()
        ui.onNodeWithText("Third").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodes(hasText("Third") and hasText("1")).fetchSemanticsNodes().size == 1 }
        ui.runOnIdle { assertNull(app.release) }
        ui.onNode(hasText("Third") and hasText("1")).performScrollTo().performClick()
        playing("Third")
    }

    @Test fun browsingAnotherAlbumKeepsPlaybackUntilPlayAlbum() {
        val multi = JSONObject(first.toString())
        multi.getJSONObject("listen").put("url", fixture.server.url("/Multi").toString())
        multi.put("release_date", "2001-02-03")
        ui.runOnIdle { app.play(beta, third, false) }
        playing("Third")
        ui.runOnIdle { app.preview = Preview(alpha, multi) { app.play(alpha, multi, false, it) } }
        ui.onNodeWithContentDescription("play album").assertIsDisplayed()
        ui.onNodeWithText("Alpha · 2001").assertIsDisplayed()
        ui.onNodeWithContentDescription("back to catalogue").performClick()
        ui.runOnIdle { assertNull(app.preview) }
        playing("Third")
        ui.runOnIdle { app.preview = Preview(alpha, multi) { app.play(alpha, multi, false, it) } }
        ui.onNodeWithContentDescription("play album").performClick()
        playing("Multi")
        ui.runOnIdle { assertEquals(2, app.player!!.mediaItemCount) }
        ui.onNodeWithText("Last").performScrollTo().performClick()
        playing("Last")
    }

    @Test fun closeWhileLoadingLeavesNoPlaybackOrHistoryFromAnotherBand() {
        val slow = JSONObject(first.toString())
        slow.getJSONObject("listen").put("url", fixture.server.url("/Slow").toString())
        ui.runOnIdle { app.playRecord(listOf(alpha to slow, beta to third), 0) }
        await { fixture.server.requestCount > 0 }
        ui.runOnIdle { app.closePlayer() }
        // Wait beyond the delayed server response to catch a late queue replacement.
        Thread.sleep(1500)
        ui.runOnIdle {
            assertNull(app.release)
            assertFalse(app.player!!.isPlaying)
            assertEquals(0, app.player!!.mediaItemCount)
            assertEquals(listOf("Alpha"), app.history.toList())
        }
    }

    @Test fun chaptersUseTimestampsAndSkipWithinOneFile() {
        val row = JSONObject(first.toString())
        row.getJSONObject("listen").put("tracks", org.json.JSONArray("""[{"t":"Intro","s":0},{"t":"Outro","s":7}]"""))
        ui.runOnIdle { app.play(alpha, row, false) }
        playing("First")
        ui.runOnIdle {
            assertEquals(listOf("Intro", "Outro"), app.trackTitles())
            assertEquals(0, app.trackIndex(6999))
            assertEquals(1, app.trackIndex(7000))
            app.skip(1)
        }
        await { app.player!!.currentPosition >= 7000 }
        ui.runOnIdle { assertEquals("First", app.release!!.title) }
    }

    @Test fun sameScenePrioritizesCityThenClosestYearInCountry() {
        assertEquals(listOf("Empty", "Gamma", "Beta", "Delta"), alpha.neighbours.map { it.slug })
    }
}
