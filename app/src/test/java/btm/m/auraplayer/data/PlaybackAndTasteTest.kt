package btm.m.auraplayer.data

import btm.m.auraplayer.tags.*
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.ui.songColumn
import org.junit.Assert.*
import org.junit.Test

class PlaybackAndTasteTest {
    @Test fun cloudRowsKeepPersonalShortcutsFirst() {
        fun order(vararg keys: String, purchases: Int = 0) = keys.sortedBy {
            btm.m.auraplayer.ui.cloudCardPriority(it,purchases,false)
        }
        assertEquals(listOf("liked","history","downloads","lyrics","sources"),order("sources","history","lyrics","downloads","liked"))
        assertEquals(listOf("likes","recent","daily:kuwo","kw-guess","discovery"),order("kw-guess","daily:kuwo","likes","recent","discovery"))
        assertEquals(listOf("qq_liked","qq_recent","qq_purchased","qq_charts"),order("qq_charts","qq_purchased","qq_recent","qq_liked",purchases=1))
        assertEquals(listOf("saved","recent","soda-today","soda-scenes"),order("soda-scenes","soda-today","recent","saved"))
        assertEquals(listOf("liked","recent","music_cloud_drive","rank","report"),order("rank","report","liked","recent","music_cloud_drive"))
    }

    private val seed = Song(9,"Title","Artist","Record",duration=180000,uri="aura://catalog/bodian/17",provider=BD,cloud=true)
    private val best = seed.copy(provider=KW,uri="aura://catalog/kuwo/211")
    private val second = seed.copy(provider=KG,uri="aura://catalog/kugou/311",duration=180500)

    @Test fun transferReusesVerifiedRecordingWithoutLookup() = kotlinx.coroutines.runBlocking {
        assertEquals(listOf(best,second),FusionSearch.transferRows(seed,listOf(second,best,best),setOf(KW,KG),setOf(KW)) { error("duplicate search") })
    }

    @Test fun disabledTargetsCannotUseMenuOrTriggerSearch() = kotlinx.coroutines.runBlocking {
        assertTrue(FusionSearch.transferRows(seed,listOf(best),emptySet(),setOf(KW)) { error("disabled") }.isEmpty())
        assertEquals(listOf(second),FusionSearch.transferRows(seed,listOf(best),setOf(KG),setOf(KG)) { listOf(best,second) })
    }

    @Test fun partialMenuSearchesAgainForExactTierAndKeepsFallback() = kotlinx.coroutines.runBlocking {
        assertEquals(listOf(best,second),FusionSearch.transferRows(seed,listOf(second),setOf(KW,KG),setOf(KW)) { listOf(best) })
        assertEquals(listOf(best),FusionSearch.transferRows(seed,emptyList(),setOf(KW),setOf(KW)) { listOf(best) })
    }

    @Test fun menuRejectsSameTitleOtherVersion() = kotlinx.coroutines.runBlocking {
        assertEquals(listOf(second),FusionSearch.transferRows(seed,listOf(best.copy(title="Title (Live)"),best.copy(artist="Another")),setOf(KW,KG),setOf(KW)) { listOf(second) })
    }

    @Test(expected = java.util.concurrent.CancellationException::class)
    fun cancelledLookupDoesNotPromoteStaleMenu() {
        kotlinx.coroutines.runBlocking {
            FusionSearch.transferRows(seed,listOf(second),setOf(KW,KG),setOf(KW)) { throw java.util.concurrent.CancellationException() }
        }
    }

    @Test fun favoriteScopeAndRemovalAreRespected() {
        val cache = FavoriteSamples()
        val cloud = local.copy(cloud = true, provider = KG)
        cache.bind(mapOf(KG to "1", "netease" to "2"))
        cache.put(KG,"1",listOf(cloud, cloud, local),10000L)
        cache.put("netease","2",listOf(cloud.copy(provider="")),10000L)
        assertFalse(cache.due(KG,20000L))
        assertEquals(2,cache.all(null).size)
        assertEquals(listOf(cloud),cache.all(emptySet()))
        cache.bind(mapOf(KG to "3"))
        cache.put(KG,"1",listOf(cloud),30000L)
        assertTrue(cache.all(null).isEmpty())
        cache.put(KG,"3",listOf(cloud),40000L)
        cache.put(KG,"3",emptyList(),50000L)
        assertTrue(cache.all(null).isEmpty())
    }

    @Test fun favoritesWorkWithoutListensAndDoNotStackMirrors() {
        val input = (1..15).map { local.copy(uri="song:$it",artist="Band$it") } + local
        val liked = ListeningTaste(emptyList(),now,listOf(local))
        val mirrors = nativeSources.map { local.copy(cloud=true,provider=it) }
        assertEquals(liked.rank(input),ListeningTaste(emptyList(),now, mirrors + local).rank(input))
        assertTrue(liked.rank(input).indexOf(local) < input.lastIndex)
        assertEquals(input,ListeningTaste(emptyList(),now).rank(input))
        val other = local.copy(title="New",uri="new")
        assertEquals(other,liked.rank(listOf(input.first(),other)).first())
    }

    private val local = Song(9,"Title","Artist","",duration=180000,uri="content://media/9")
    private val hit = OnlineTagCandidate(OnlineMetadataSource.QQ_MUSIC,"a","Title","Artist","Album",durationMs=180030)
    @Test fun previewOnlyShowsChangesThatWillBeApplied() {
        val tags = AudioTagDocument(mapOf(AudioTagField.ALBUM to "Album", AudioTagField.ARTIST to "Other",
            AudioTagField.YEAR to "2025", AudioTagField.TRACK to "invalid"), null)
        val updated = PlaybackTags.overlay(local, tags)
        assertEquals("专辑：Album\n年份：2025", PlaybackTags.preview(local, updated))
        assertEquals("", PlaybackTags.preview(updated, PlaybackTags.overlay(updated, tags)))
    }
    @Test fun batchOnlyIncludesUniqueScannedLocalAudio() {
        val song = local.copy(uri="content://media/external_primary/audio/media/18", fileName="a.MP3")
        val second = song.copy(uri="content://media/external_primary/audio/media/19", fileName="b.flac")
        assertEquals(listOf(song, second), PlaybackTags.batch(listOf(song, song, second,
            song.copy(uri="file:///not-scanned.mp3"), second.copy(uri="content://media/external/audio/media/20", cloud=true),
            song.copy(uri="content://media/external/audio/media/22", provider="workshop:example"))))
        assertTrue(PlaybackTags.batch(listOf(song.copy(duration=0),second.copy(fileName="b.txt"))).isEmpty())
    }

    @Test fun sixTagProvidersRespectEnabledSetAndIdentity() {
        val sources = PlaybackTags.sources(nativeSources + listOf("other", KW))
        assertEquals(6, sources.distinct().size)
        assertEquals(listOf(OnlineMetadataSource.QQ_MUSIC, OnlineMetadataSource.KUWO),
            PlaybackTags.sources(listOf(PROVIDER_QQ, KW)))
        assertTrue(PlaybackTags.sources(emptyList()).isEmpty())
    }

    @Test fun catalogTagsRejectCrossCatalogVotesAndAmbiguousPerformers() {
        val sources = PlaybackTags.sources(listOf(QS, BD, KW))
        val row = local.copy(cloud = true, album = "Album", track = 1007, year = 2020)
        val rows = sources.map { s ->
            val song = row.copy(provider = s.id, uri = "aura://catalog/" + s.id + "/123")
            assertNull(OnlineTagMetadataClient.catalogCandidate(s, song.copy(provider = KG)))
            assertNull(OnlineTagMetadataClient.catalogCandidate(s, song.copy(duration = 0)))
            requireNotNull(OnlineTagMetadataClient.catalogCandidate(s, song))
        }
        assertEquals(3, rows.map { it.id }.distinct().size)
        assertEquals("7", rows.first().trackNumber)
        val target = local.copy(artist = "")
        assertNull(PlaybackTags.best(target, listOf(rows.first(), rows.first())))
        assertEquals(rows.first(), PlaybackTags.best(target, rows))
        assertNull(PlaybackTags.best(target, rows + hit.copy(artist = "Another")))
    }

    @Test fun scannerDirectoryIsNotAlbumEvidence() {
        val scanned = local.copy(album="Music", relativePath="Music/", uri="content://media/external_primary/audio/media/18")
        val tags = AudioTagDocument(mapOf(AudioTagField.ALBUM to "Album"), null)
        val query = requireNotNull(PlaybackTags.target(scanned))
        assertEquals("",query.album)
        assertEquals(hit,PlaybackTags.best(query,listOf(hit)))
        assertEquals("Album",PlaybackTags.overlay(scanned,tags).album)
        val real = scanned.copy(relativePath="Music/Artist/")
        assertEquals("Music",PlaybackTags.overlay(real,tags).album)
        assertNull(PlaybackTags.best(requireNotNull(PlaybackTags.target(real)),listOf(hit)))
    }
    @Test fun matchAcrossPlatformsByTimingNotArrival() {
        val other=hit.copy(source=OnlineMetadataSource.KUGOU,album="Other",durationMs=181100)
        val live=hit.copy(id="live",album="Live",durationMs=180000)
        assertEquals(hit,PlaybackTags.best(local,listOf(other,live,hit)))
        assertEquals(hit,PlaybackTags.best(local,listOf(hit,live,other)))
        assertNull(PlaybackTags.best(local,listOf(live)))
        assertNull(PlaybackTags.best(local,listOf(hit.copy(durationMs=182501))))
    }
    @Test fun translatedTitleRequiresSameArtistAndTightDuration() {
        val song = local.copy(title="我好想你")
        val row = hit.copy(title="我好想你 (I Miss You So)", album="秋：故事")
        assertEquals(row,PlaybackTags.best(song,listOf(row)))
        assertNull(PlaybackTags.best(song,listOf(row.copy(durationMs=181100))))
        for (version in listOf("Live","Radio Edit","DJ Remix","Acoustic","Piano","Version","Original Mix")) {
            assertNull(PlaybackTags.best(song,listOf(row.copy(title="我好想你 ($version)"))))
        }
    }

    @Test fun independentAlbumSupportBreaksTiesNotDuplicateRows() {
        val other=hit.copy(id="other", album="Compilation")
        val vote=hit.copy(source=OnlineMetadataSource.KUGOU, durationMs=180100)
        assertNull(PlaybackTags.best(local,listOf(other, hit, hit.copy(id="clone"))))
        assertEquals(hit,PlaybackTags.best(local,listOf(other, hit, vote)))
        assertNull(PlaybackTags.best(local,listOf(other, hit, vote, other.copy(source=OnlineMetadataSource.KUWO))))
    }

    @Test fun editionCannotWinByDurationAlone() {
        val original = hit.copy(album="秋：故事", durationMs=180450)
        for (edition in listOf("秋：故事（苏打绿版）","秋：故事 (Remastered 2025)", "秋：故事 重录版")) {
            val other = hit.copy(id="other", album=edition, durationMs=180000)
            assertEquals(original,PlaybackTags.best(local,listOf(other,original)))
            assertNull(PlaybackTags.best(local,listOf(other)))
            assertEquals(other,PlaybackTags.best(local.copy(album=edition),listOf(other,original)))
        }
    }
    @Test fun reissuedRecordingsDoNotInventDatesOrTrackNumbers() {
        val rows = listOf(hit.copy(year="2008",trackNumber="3",composer="A"),
            hit.copy(source=OnlineMetadataSource.NETEASE,album="OST",composer="A"),
            hit.copy(source=OnlineMetadataSource.KUWO,album="Compilation"),
            hit.copy(source=OnlineMetadataSource.KUGOU,album="Album",year="2008"))
        val row = requireNotNull(PlaybackTags.best(local,rows))
        assertEquals("",row.album);assertEquals("",row.year);assertEquals("",row.trackNumber)
        assertTrue(row.detailsLoaded);assertEquals("A",row.composer)
        assertEquals("OST",PlaybackTags.best(local.copy(album="OST"),rows)?.album)
    }
    @Test fun downloadsKeepASecondRecordingIdAndRequireTheRequestedQuality() {
        val original=local.copy(cloud=true,provider=BD,album="Record",artist="A & B",uri="aura://catalog/bodian/17")
        fun song(id:Int,delta:Long)=original.copy(provider=KW,uri="aura://catalog/kuwo/$id",duration=original.duration+delta)
        val first=song(10,150)
        val second=song(11,350).copy(artist="B、A")
        val rows=listOf(song(13,0).copy(artist="A"),second,song(12,2200),first,first.copy(duration=181000))
        assertEquals(listOf(first,second),FusionSearch.downloadRows(original,rows,nativeSources))
        val info=mapOf("wy" to FusionScript.Levels(listOf("128k"),listOf("128k")),
            "tx" to FusionScript.Levels(listOf("flac"),listOf("flac")),
            "kg" to FusionScript.Levels(listOf("128k"),null))
        assertEquals(setOf("netease","qq"),FusionScript.downloadTargets(info,BD,nativeSources,null))
        assertEquals(setOf("qq"),FusionScript.downloadTargets(info,BD,nativeSources,"flac"))
        assertEquals(setOf("netease"),FusionScript.downloadTargets(info,BD,nativeSources-"qq",null))
        assertTrue(FusionScript.downloadTargets(info,BD,nativeSources-BD,null).isEmpty())
    }
    @Test fun bodianLiveSuffixNeedsCorroboratingConcertAlbum() {
        val origin=local.copy(cloud=true,provider=BD,title="我好想你",artist="苏打绿",
            album="MOOV Live 2013 苏打绿",duration=325000L,uri="aura://catalog/bodian/17")
        val same=origin.copy(provider=KW,title="我好想你 (Live)",uri="aura://catalog/kuwo/212")
        val bad=listOf(same.copy(title="我好想你 (Remix)"),same.copy(duration=326001),
            same.copy(artist="翻唱者"),same.copy(album="MOOV Live 2025 苏打绿"),same.copy(title="我好想你 (Live Mix)"))
        assertEquals(listOf(same),FusionSearch.downloadRows(origin,bad+same,nativeSources))
        assertNotNull(Recording.playbackScore(same,origin))
        for (record in listOf("Studio","Alive","")) {
            assertNull(Recording.bodianScore(origin.copy(album=record),same.copy(album=record)))
        }
        assertNull(Recording.bodianScore(origin.copy(provider=KG),same))
    }
    @Test fun everyCrossRouteNeedsActiveSources() {
        for (i in 0..15) assertEquals(i==15,FusionSearch.routingAllowed(i and 1!=0,i and 2!=0,i and 4!=0,i and 8!=0))
    }
    @Test fun downloadRankingDoesNotConfuseSameTitleOrOtherVersions() {
        val original = local.copy(cloud=true,provider=BD,album="Record",uri="aura://catalog/bodian/17")
        val kw = original.copy(provider=KW,uri="aura://catalog/kuwo/212",duration=180400)
        val kg = original.copy(provider=KG,uri="aura://catalog/kugou/307",duration=180100)
        val rows = listOf(kw,kg,original,kg.copy(artist="Other"),kw.copy(album="Remix"),kw.copy(duration=200000))
        assertEquals(listOf(kg,kw),FusionSearch.downloadRows(original,rows,nativeSources))
        assertEquals(listOf(kw),FusionSearch.downloadRows(original,rows,listOf(BD,KW)))
        assertTrue(FusionSearch.downloadRows(original,rows,listOf(KW)).isEmpty())
        assertTrue(FusionSearch.downloadRows(original.copy(album=""),rows,nativeSources).isEmpty())
        assertEquals("17",btm.m.auraplayer.lyrics.bodianLyricId(original))
        assertNull(btm.m.auraplayer.lyrics.bodianLyricId(original.copy(provider=QS)))
        assertNull(btm.m.auraplayer.lyrics.bodianLyricId(kw))
    }
    @Test fun tagSelectionNeverSilentlyExpands() {
        assertEquals(listOf(KW,BD),PlaybackTags.selected(listOf(KW,BD,KW),null))
        assertEquals(listOf(KW),PlaybackTags.selected(listOf(KW,BD),setOf(KW,QS)))
        assertTrue(PlaybackTags.selected(listOf(KW),setOf(QS)).isEmpty())
    }
    @Test fun manualReviewIsSeparateFromAutomaticMatching() {
        val slower = hit.copy(durationMs=185000)
        val edition = hit.copy(id="other",album="Album (Remastered)")
        val choices = listOf(edition,slower,slower.copy(id="clone"),slower.copy(artist="Other"),
            slower.copy(title="Title (Live)"),slower.copy(durationMs=195000))
        assertNull(PlaybackTags.best(local,choices))
        assertEquals(listOf(slower,edition),PlaybackTags.reviewChoices(local,choices))
        assertTrue(PlaybackTags.reviewChoices(local.copy(album="Other"),choices).isEmpty())
    }
    @Test fun noForcedChoiceForEquallyLikelyAlbums() {
        val other=hit.copy(source=OnlineMetadataSource.KUGOU,album="Other")
        assertNull(PlaybackTags.best(local,listOf(other,hit)))
        assertEquals(other, PlaybackTags.best(local.copy(album="Other"),listOf(hit,other)))
        assertNull(PlaybackTags.best(local,listOf(hit.copy(artist="Other"))))
    }
    @Test fun filenameAndUnknownArtists() {
        val unknown = local.copy(artist="<unknown>",title="Artist - Title",fileName="Artist - Title.mp3")
        val target = requireNotNull(PlaybackTags.target(unknown))
        assertEquals("Title", target.title);assertEquals("Artist",target.artist)
        assertEquals(hit,PlaybackTags.best(target,listOf(hit)))
        val noArtist=local.copy(artist="")
        assertNull(PlaybackTags.best(noArtist,listOf(hit,hit.copy(id="b"))))
        assertEquals(hit,PlaybackTags.best(noArtist,listOf(hit,hit.copy(source=OnlineMetadataSource.NETEASE))))
    }
    @Test fun skipNonLocalOrNoDuration() {
        assertNull(PlaybackTags.target(local.copy(cloud=true)))
        assertNull(PlaybackTags.target(local.copy(provider="workshop:x")))
        assertNull(PlaybackTags.target(local.copy(uri="https://example.org/song")))
        assertNull(PlaybackTags.target(local.copy(duration=0)))
        assertNull(PlaybackTags.target(local.copy(title="/private/path/music")))
    }
    @Test fun overlayAndDraftNeverOverwriteTags() {
        val extra=AudioTagDocument(mapOf(AudioTagField.ALBUM to "Album",AudioTagField.YEAR to "2024", AudioTagField.ARTIST to "Other",AudioTagField.TRACK to "x"),null)
        val song=PlaybackTags.overlay(local.copy(year=2018),extra)
        assertEquals(2018,song.year);assertEquals(0,song.track);assertEquals("Artist",song.artist)
        assertEquals("Album",song.album);assertEquals(local.key,song.key)
        val draft=AudioTagDocument(mapOf(AudioTagField.ALBUM to "My edit"),TagCover(byteArrayOf(1),"image/png"))
        val merged=PlaybackTags.draft(draft,extra)
        assertEquals("My edit",merged[AudioTagField.ALBUM]);assertEquals("2024",merged[AudioTagField.YEAR]);assertSame(draft.cover,merged.cover)
    }
    private val now = 200L*86400000
    private fun record(artist:String,day:Int=2,title:String="seed",sec:Int=179)=ListeningProfileRecord("i",ListeningSource.LOCAL,"local:9",9L,title,artist,"",0,0,"","","",180,sec,now-day*86400000L)
    private val profile = ListeningTaste(listOf(record("Artist")),now)
    private fun rows(id:String)=(1..12).map { i->local.copy(id=i.toLong(),title="$id Song$i",artist=if(i==4) "Artist" else "Artist$i",cloud=true,provider=id,uri="aura://$id/$i") }
    @Test fun fourSinglesFeedsUseIdenticalToggleAndColumnOrder() {
        for(id in listOf("netease",PROVIDER_QQ,KG,QS)) {
            val input=rows(id)
            val disabled=HomeSingles.ordered(input,null)
            assertEquals(input,disabled)
            val enabled=HomeSingles.ordered(input,profile)
            assertEquals(input[3],enabled.first())
            assertEquals(input.toSet(),enabled.toSet())
            assertEquals(enabled,(0..2).flatMap { col -> songColumn(col,enabled.size).map { enabled[it] } })
        }
    }
    @Test fun mixedFeedFinalRankingAndDisabledLocalSignals() {
        val pools=listOf("netease",PROVIDER_QQ,KG,QS).map(::rows)
        assertEquals(HomeSingles.mixed(pools,null,emptyList(),emptyList()),HomeSingles.mixed(pools,null,pools[0].take(3),pools[1].takeLast(3)))
        val result=HomeSingles.mixed(pools,profile,emptyList(),emptyList())
        assertEquals("Artist",result.first().artist)
        assertEquals(25,result.size);assertEquals(25,result.map { it.key }.distinct().size)
        assertEquals(4,result.map { it.provider }.distinct().size)
    }
    @Test fun collaborationAndRepeatedPartialListens() {
        val input=rows("netease").take(5)
        val collab=ListeningTaste(listOf(record("Band feat. Artist")),now)
        assertEquals(input[3],collab.rank(input).first())
        val short=ListeningTaste(listOf(record("Artist",2,input[3].title,32),record("Artist",3,input[3].title,31)),now)
        assertNotEquals(input[3],short.rank(listOf(input[3],input.first())).first())
    }
    @Test fun differentBrandedEffectsAreNeverInterchangeable() {
        assertTrue(ManualQuality.downgraded(StreamQuality.SPATIAL,"vivid",false))
        assertTrue(ManualQuality.downgraded(StreamQuality.HIRES,"dolby",false))
        assertFalse(ManualQuality.downgraded(StreamQuality.MASTER,"jymaster",false))
    }
    @Test fun everyQualityHasPlainAlternativesButNoFakeEffects() {
        for (q in StreamQuality.entries) for (mf in listOf(false,true)) {
            val options=SourceQuality.choices(q,mf,emptyList(),null)
            assertEquals(4,options.distinct().size)
            if(q>StreamQuality.HIRES) assertEquals(if (mf) "super" else "flac",options.first())
        }
    }
}
