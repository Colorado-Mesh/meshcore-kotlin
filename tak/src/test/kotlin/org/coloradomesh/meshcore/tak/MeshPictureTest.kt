package org.coloradomesh.meshcore.tak

import org.coloradomesh.meshcore.protocol.Channel
import org.coloradomesh.meshcore.protocol.ChannelMessage
import org.coloradomesh.meshcore.protocol.Contact
import org.coloradomesh.meshcore.protocol.DirectMessage
import org.coloradomesh.meshcore.protocol.Mecp
import org.coloradomesh.meshcore.protocol.Position
import org.coloradomesh.meshcore.protocol.SelfInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * How MeshPicture shows the mesh in a TAK app. These pin down the uids, callsigns and types that
 * ATAK (through the bridge) and WearTAK (through the plugin) both rely on, so a node, channel or
 * MECP message looks the same in either.
 */
class MeshPictureTest {
    private val now = 1_763_300_000L
    private val atak = ClientIdentity(uid = "ANDROID-abc", callsign = "BUD")

    private fun self(name: String = "Bud T") = SelfInfo(
        name = name,
        publicKeyHex = "f".repeat(64),
        latitude = 0.0,
        longitude = 0.0,
        frequencyMhz = 910.525,
        bandwidthKhz = 62.5,
        spreadingFactor = 7,
        codingRate = 5,
        txPowerDbm = 22,
    )

    private fun contact(
        keyChar: Char,
        type: Int = Contact.TYPE_COMPANION,
        name: String = "Ridge",
        latitude: Double = 39.74,
        longitude: Double = -104.99,
        lastAdvert: Long = now - 60,
    ) = Contact(
        publicKeyHex = keyChar.toString().repeat(64),
        type = type,
        name = name,
        lastAdvert = lastAdvert,
        latitude = latitude,
        longitude = longitude,
    )

    private fun picture(): MeshPicture = MeshPicture("Test App").also { it.setSelf(self()) }

    @Test
    fun showsNothingBeforeTheRadioIsRead() {
        val picture = MeshPicture("Test App")
        picture.setChannels(listOf(Channel(0, "Public", Channel.Kind.PUBLIC)))
        picture.putContact(contact('a'))
        assertTrue(picture.markers(now).isEmpty())
        assertFalse(picture.hasRadio)
    }

    @Test
    fun eachChannelIsAReachableContactAtZeroZero() {
        val picture = picture()
        picture.setChannels(
            listOf(
                Channel(0, "Public", Channel.Kind.PUBLIC),
                Channel(1, "#denver", Channel.Kind.HASHTAG),
                Channel(2, "Team", Channel.Kind.PRIVATE),
            ),
        )
        val byUid = picture.markers(now).associateBy { it.uid }
        assertEquals("#Public", byUid.getValue("MESHCORE-CH-0").callsign)
        assertEquals("#denver", byUid.getValue("MESHCORE-CH-1").callsign)
        assertEquals("#🔒 Team", byUid.getValue("MESHCORE-CH-2").callsign)
        val publicChannel = byUid.getValue("MESHCORE-CH-0")
        assertEquals(0.0, publicChannel.latitude, 0.0)
        assertEquals(0.0, publicChannel.longitude, 0.0)
        assertEquals("*:-1:stcp", publicChannel.endpoint)
        assertEquals("MeshCore channel 0, linked through Test App", publicChannel.remarks)
        assertEquals(3, picture.channelCount)
    }

    @Test
    fun channelsThatShareANameGetTheirSlotNumber() {
        val picture = picture()
        picture.setChannels(listOf(Channel(2, "Ops"), Channel(3, "Ops")))
        val callsigns = picture.markers(now).map { it.callsign }.toSet()
        assertEquals(setOf("#🔒 Ops (2)", "#🔒 Ops (3)"), callsigns)
    }

    @Test
    fun aMadeUpChannelNameThatMatchesAnotherChannelLosesNoChannel() {
        val picture = picture()
        // Slots 0 and 1 share a name; slot 2 is already called what slot 0 would be called.
        picture.setChannels(listOf(Channel(0, "Ops"), Channel(1, "Ops"), Channel(2, "Ops (0)")))
        val channels = picture.markers(now).filter { it.uid.startsWith("MESHCORE-CH-") }
        assertEquals(setOf("MESHCORE-CH-0", "MESHCORE-CH-1", "MESHCORE-CH-2"), channels.map { it.uid }.toSet())
        assertEquals(3, channels.map { it.callsign }.toSet().size)
        assertNotNull(picture.chatLine(ChannelMessage(0, "Ridge: still here", now), atak))
    }

    @Test
    fun aChatEventFindsItsChannelByContactUidOrCallsign() {
        val picture = picture()
        picture.setChannels(listOf(Channel(0, "Public", Channel.Kind.PUBLIC), Channel(1, "#denver", Channel.Kind.HASHTAG)))
        assertEquals(1, picture.channelFor("anything", "MESHCORE-CH-1")?.index)
        assertEquals(0, picture.channelFor("#Public", null)?.index)
        assertNull(picture.channelFor("#nowhere", "MESHCORE-CH-9"))
    }

    @Test
    fun nodesWithAPositionAreMarkersByType() {
        val picture = picture()
        picture.relayIconPath = "set/group/repeater.png"
        picture.putContact(contact('a', name = "Ridge"))
        picture.putContact(contact('b', type = Contact.TYPE_REPEATER, name = "Squaw Mtn"))
        picture.putContact(contact('c', type = Contact.TYPE_SENSOR, name = "Weather"))
        picture.putContact(contact('d', name = "Hidden", latitude = 0.0, longitude = 0.0))
        val byUid = picture.markers(now).associateBy { it.uid }

        val companion = byUid.getValue("MESHCORE-" + "a".repeat(16))
        assertEquals("a-f-G-U-C", companion.cotType)
        assertEquals("Ridge", companion.callsign)
        assertEquals(MeshPicture.DEFAULT_COMPANION_TEAM, companion.team)
        assertEquals("*:-1:stcp", companion.endpoint)

        val repeater = byUid.getValue("MESHCORE-" + "b".repeat(16))
        assertEquals("a-f-G-I", repeater.cotType)
        assertEquals("set/group/repeater.png", repeater.iconsetPath)
        assertNull(repeater.endpoint)

        assertEquals("a-f-G-E-S", byUid.getValue("MESHCORE-" + "c".repeat(16)).cotType)
        // No position, and no conversation yet: not on the map.
        assertFalse(byUid.containsKey("MESHCORE-" + "d".repeat(16)))
        assertEquals(3, picture.positionedCount)
    }

    @Test
    fun filtersLeaveOffHiddenTypesAndOldAdverts() {
        val picture = picture()
        picture.putContact(contact('a'))
        picture.putContact(contact('b', type = Contact.TYPE_REPEATER))
        picture.putContact(contact('c', lastAdvert = now - 7_200))
        picture.shownTypes = setOf(Contact.TYPE_COMPANION)
        picture.maxAgeSeconds = 3_600
        val uids = picture.markers(now).map { it.uid }.toSet()
        assertEquals(setOf("MESHCORE-" + "a".repeat(16)), uids)
    }

    @Test
    fun aCompanionWithNoPositionStaysReachableOnceTheyHaveTalked() {
        val picture = picture()
        val quiet = contact('e', name = "Quiet", latitude = 0.0, longitude = 0.0)
        picture.putContact(quiet)
        assertTrue(picture.noteTalkedTo(quiet, now))
        assertFalse(picture.noteTalkedTo(quiet, now))
        val marker = picture.markers(now).single { it.uid == picture.markerUid(quiet) }
        assertEquals(0.0, marker.latitude, 0.0)
        assertEquals("*:-1:stcp", marker.endpoint)
        assertEquals(quiet, picture.companionFor(picture.markerUid(quiet)))
    }

    @Test
    fun aChannelMessageIsALineFromTheChannelsContact() {
        val picture = picture()
        picture.setChannels(listOf(Channel(1, "#denver", Channel.Kind.HASHTAG)))
        val line = picture.chatLine(ChannelMessage(1, "Ridge: hello", now - 5), atak)!!
        assertEquals("MESHCORE-CH-1", line.senderUid)
        assertEquals("#denver", line.senderCallsign)
        assertEquals(atak.callsign, line.room)
        assertEquals(atak.uid, line.roomId)
        assertEquals("Ridge: hello", line.text)
        assertEquals(Instant.ofEpochSecond(now - 5), line.sentAt)
        assertNull(picture.chatLine(ChannelMessage(7, "lost", now), atak))
    }

    @Test
    fun aDirectMessageIsALineFromItsSender() {
        val picture = picture()
        val ridge = contact('a', name = "Ridge")
        picture.putContact(ridge)
        val known = picture.directLine(DirectMessage("a".repeat(12), "hi", now), atak)
        assertEquals(picture.markerUid(ridge), known.senderUid)
        assertEquals("Ridge", known.senderCallsign)
        val unknown = picture.directLine(DirectMessage("0123456789ab", "who?", now), atak)
        assertEquals("MESHCORE-0123456789ab", unknown.senderUid)
        assertEquals("01234567", unknown.senderCallsign)
    }

    @Test
    fun differentTextsGetDifferentMessageIdsEvenWithTheSameHashCode() {
        val picture = picture()
        picture.setChannels(listOf(Channel(1, "#denver", Channel.Kind.HASHTAG)))
        // "Aa" and "BB" have the same String.hashCode().
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val a = picture.directLine(DirectMessage("a".repeat(12), "Aa", now), atak)
        val b = picture.directLine(DirectMessage("a".repeat(12), "BB", now), atak)
        assertFalse(a.messageId == b.messageId)
        val ca = picture.chatLine(ChannelMessage(1, "Aa", now), atak)!!
        val cb = picture.chatLine(ChannelMessage(1, "BB", now), atak)!!
        assertFalse(ca.messageId == cb.messageId)
        // A retry of the same message keeps its id.
        assertEquals(a.messageId, picture.directLine(DirectMessage("a".repeat(12), "Aa", now), atak).messageId)
    }

    @Test
    fun noticesAtTheSameMomentGetDifferentMessageIds() {
        val picture = picture()
        picture.setChannels(listOf(Channel(1, "#denver", Channel.Kind.HASHTAG)))
        val ridge = contact('a')
        val at = Instant.ofEpochSecond(now)
        val first = picture.directNotice(ridge, atak, "Not delivered", at)
        val second = picture.directNotice(ridge, atak, "Radio disconnected", at)
        assertFalse(first.messageId == second.messageId)
        val third = picture.notice(1, atak, "Too long", at)!!
        val fourth = picture.notice(1, atak, "Not sent", at)!!
        assertFalse(third.messageId == fourth.messageId)
    }

    @Test
    fun channelTextLeavesRoomForTheRadiosName() {
        val picture = MeshPicture("Test App")
        picture.setSelf(self(name = "Bud"))
        // 160 bytes, less the name, ": " and one spare byte, but never more than 133.
        assertEquals(133, picture.maxTextBytes())
        picture.setSelf(self(name = "x".repeat(150)))
        assertEquals(20, picture.maxTextBytes())
    }

    @Test
    fun anMecpMessageWithAPositionIsASpotMarker() {
        val picture = picture()
        val message = Mecp.parse("MECP/0/M01 M07 2pax P05 48.6520,20.1305")
        assertNotNull(message)
        val place = picture.putMecp(MeshPicture.MecpSender("Ridge"), "on #emergency", message!!, now, now)
        assertNotNull(place)
        val marker = picture.markers(now).single { it.uid == place!!.uid }
        assertEquals(CotEvents.SPOT_TYPE, marker.cotType)
        assertTrue(marker.callsign.endsWith(" Ridge"))
        assertEquals(48.652, marker.latitude, 1e-9)
        assertEquals(0xFFFF0000.toInt(), marker.colorArgb)
        val remarks = marker.remarks!!
        assertTrue(remarks.contains("From Ridge on #emergency"))
        assertTrue(remarks.contains("through Test App"))
    }

    @Test
    fun anMecpMessageWithoutAPositionHasNoMarker() {
        val picture = picture()
        val message = Mecp.parse("MECP/3/D03")
        assertNotNull(message)
        assertNull(picture.putMecp(MeshPicture.MecpSender("Ridge"), "on #emergency", message!!, now, now))
    }

    @Test
    fun expiredMecpMarkersDoNotCrowdOutANewOne() {
        val picture = picture()
        // Fill the 50-marker limit with MAYDAYs, which last a day.
        for (i in 1..50) {
            val mayday = Mecp.parse("MECP/0/M01 48.6520,20.1305")
            assertNotNull(mayday)
            assertNotNull(picture.putMecp(MeshPicture.MecpSender("Sender $i"), "on #emergency", mayday!!, now, now))
        }
        // A day and an hour later, without the map being refreshed in between, a ROUTINE message arrives.
        val later = now + 25 * 3_600
        val routine = Mecp.parse("MECP/3/M01 48.6520,20.1305")
        assertNotNull(routine)
        val place = picture.putMecp(MeshPicture.MecpSender("Ridge"), "on #emergency", routine!!, later, later)
        assertNotNull(place)
        assertEquals(listOf(place!!.uid), picture.markers(later).map { it.uid })
    }

    @Test
    fun clearForgetsTheRadio() {
        val picture = picture()
        picture.setChannels(listOf(Channel(0, "Public", Channel.Kind.PUBLIC)))
        picture.putContact(contact('a'))
        picture.clear()
        assertFalse(picture.hasRadio)
        assertEquals(0, picture.contactCount)
        assertTrue(picture.markers(now).isEmpty())
    }

    @Test
    fun aTrackedCompanionWithNoAdvertPositionShowsAtItsNewerFix() {
        val picture = picture()
        val runner = contact('d', name = "Runner", latitude = 0.0, longitude = 0.0)
        picture.putContact(runner)
        assertFalse(picture.isShown(runner, now))
        picture.tracked = setOf(runner.publicKeyHex)
        picture.putFix(runner.publicKeyHex, Position(39.9, -105.1, null), now - 10)
        assertTrue(picture.isShown(runner, now))
        val marker = picture.markers(now).single { it.uid == picture.markerUid(runner) }
        assertEquals(39.9, marker.latitude, 1e-9)
    }

    @Test
    fun aMarkerTheLimitDropsAtOnceIsNotReported() {
        val picture = picture()
        val mayday = Mecp.parse("MECP/0/M01 48.6520,20.1305")!!
        for (i in 1..50) assertNotNull(picture.putMecp(MeshPicture.MecpSender("Sender $i"), "on #emergency", mayday, now, now))
        val routine = Mecp.parse("MECP/3/M01 48.6520,20.1305")!!
        assertNull(picture.putMecp(MeshPicture.MecpSender("Ridge"), "on #emergency", routine, now, now))
        assertEquals(50, picture.markers(now).size)
    }

    // --- MECP senders (issue #13) and late beacons (issue #14) ---------------------------------

    private val beacon = Mecp.parse("MECP/0/B01 48.6520,20.1305")!!
    private val iAmOk = Mecp.parse("MECP/0/B03")!!
    private val ridgeA = MeshPicture.MecpSender("Ridge", "a".repeat(64))
    private val ridgeB = MeshPicture.MecpSender("Ridge", "b".repeat(64))
    private val ridgeOnChannel = MeshPicture.MecpSender("Ridge")

    private fun twoRidges(picture: MeshPicture) {
        picture.putContact(contact('a', name = "Ridge"))
        picture.putContact(contact('b', name = "Ridge"))
    }

    private fun shownBeacon(picture: MeshPicture, at: Long) = picture.markers(at).single { it.uid.startsWith("MECP-B-") }

    @Test
    fun twoContactsWithOneNameKeepTheirOwnBeacons() {
        val picture = picture()
        twoRidges(picture)
        val one = picture.putMecp(ridgeA, "in a direct message", beacon, now, now)!!
        val two = picture.putMecp(ridgeB, "in a direct message", beacon, now, now)!!
        assertNotEquals(one.uid, two.uid)
        assertEquals("a".repeat(64), one.senderKey)
        assertEquals(listOf(two.uid), picture.endBeacon(ridgeB, "in a direct message", iAmOk, now + 60, now + 60).map { it.uid })
        val markers = picture.markers(now + 60).associateBy { it.uid }
        assertTrue(markers.getValue(one.uid).remarks!!.contains(Mecp.describe(beacon)))
        assertTrue(markers.getValue(two.uid).remarks!!.contains(Mecp.describe(iAmOk)))
    }

    @Test
    fun aD04TakesOnlyItsOwnSendersMarker() {
        val picture = picture()
        twoRidges(picture)
        val one = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/0/M01 48.6520,20.1305")!!, now, now)!!
        picture.putMecp(ridgeB, "in a direct message", Mecp.parse("MECP/1/M01 48.6520,20.1305")!!, now, now)
        assertEquals(one.uid, picture.forgetLatestMecp(ridgeA, inError, now + 60, now + 60)!!.uid)
        assertNull(picture.forgetLatestMecp(ridgeA, inError, now + 120, now + 120))
    }

    private val inError = Mecp.parse("MECP/0/D04")!!

    @Test
    fun aD04SpacedDifferentlyIsStillACopy() {
        // MECP 1.6.0 reads both spellings; a copy with the same sender and time must not take a
        // second marker off the map.
        val picture = picture()
        twoRidges(picture)
        val first = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/2/C08 48.6520,20.1305")!!, now, now)!!
        val mayday = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/0/M01 48.6520,20.1305")!!, now + 10, now + 10)!!
        assertEquals(mayday.uid, picture.forgetLatestMecp(ridgeA, Mecp.parse("MECP/0/D04 oops")!!, now + 60, now + 60)!!.uid)
        assertNull(picture.forgetLatestMecp(ridgeA, Mecp.parse("MECP/0/D04  oops\u00A0")!!, now + 61, now + 60))
        assertTrue(picture.markers(now + 61).any { it.uid == first.uid })
    }

    @Test
    fun anOlderSendHeardLateDoesNotExposeTheNewerOneToAD04() {
        // The same MAYDAY sent twice; the older send is heard last, with different spacing.
        val picture = picture()
        twoRidges(picture)
        val newer = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/0/M01 48.6520,20.1305")!!, now + 20, now + 20)!!
        val older = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/0/M01\u00A048.6520,20.1305")!!, now + 30, now)!!
        assertEquals(newer, older)
        // A D04 sent between the two retracts the older send, not the newer one still shown.
        assertNull(picture.forgetLatestMecp(ridgeA, inError, now + 40, now + 10))
        assertTrue(picture.markers(now + 40).any { it.uid == newer.uid })
    }

    @Test
    fun aCopyHeardAfterAD04ChoseItsMarkerDoesNotStopTheRetraction() {
        // First heard with the sender's clock far ahead, the copy once it no longer is.
        val sent = now + 1_000
        val picture = picture()
        twoRidges(picture)
        picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/1/M01 48.6520,20.1305")!!, now, sent)!!
        val chosen = picture.latestMecpReached(ridgeA, sent + 10, sent + 10)!!
        picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/1/M01  48.6520,20.1305")!!, sent + 5, sent)
        assertEquals(chosen, picture.forgetMecp(chosen))
    }

    @Test
    fun aMessageSpacedDifferentlyLandsOnTheSameMarker() {
        val picture = picture()
        twoRidges(picture)
        val one = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/1/M01 48.6520,20.1305")!!, now, now)!!
        val two = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/1/M01\t48.6520,20.1305 ")!!, now + 5, now + 5)!!
        assertEquals(one.uid, two.uid)
        assertEquals(1, picture.markers(now + 5).count { it.uid.startsWith("MECP-") })
    }

    @Test
    fun aBeaconCopySpacedDifferentlyIsLate() {
        val picture = picture()
        twoRidges(picture)
        picture.putMecp(ridgeA, "in a direct message", beacon, now, now)
        assertTrue(picture.isLateBeacon(ridgeA, Mecp.parse("MECP/0/B01  48.6520,20.1305")!!, now, now + 5))
    }

    @Test
    fun aLateD04DoesNotTakeDownANewerMayday() {
        val picture = picture()
        twoRidges(picture)
        val mayday = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/0/M01 48.6520,20.1305")!!, now + 60, now + 60)!!
        // Sent before the MAYDAY, heard after it: it retracts something older, not the MAYDAY.
        assertNull(picture.forgetLatestMecp(ridgeA, inError, now + 120, now))
        assertTrue(picture.markers(now + 120).any { it.uid == mayday.uid })
    }

    @Test
    fun aD04RetractsTheLatestMessageSentBeforeItNotTheLastHeard() {
        val picture = picture()
        twoRidges(picture)
        val first = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/2/C08 48.6520,20.1305")!!, now, now)!!
        // A MAYDAY sent later, then a D04 sent between the two and delayed.
        val mayday = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/0/M01 48.6520,20.1305")!!, now + 60, now + 60)!!
        assertEquals(first.uid, picture.forgetLatestMecp(ridgeA, inError, now + 120, now + 30)!!.uid)
        assertEquals(listOf(mayday.uid), picture.markers(now + 120).filter { it.uid.startsWith("MECP-") }.map { it.uid })
    }

    @Test
    fun aD04RetractsTheLaterSentOfMarkersHeardOutOfOrder() {
        val picture = picture()
        twoRidges(picture)
        // Sent at +20, heard first; sent at +10, heard after it; the D04 is sent at +30.
        val later = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/1/M01 48.6520,20.1305")!!, now + 25, now + 20)!!
        val earlier = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/2/C08 48.6520,20.1305")!!, now + 26, now + 10)!!
        assertEquals(later.uid, picture.forgetLatestMecp(ridgeA, inError, now + 40, now + 30)!!.uid)
        assertTrue(picture.markers(now + 40).any { it.uid == earlier.uid })
    }

    @Test
    fun forgetMecpLeavesAMarkerThatChangedSinceItWasChosen() {
        val picture = picture()
        twoRidges(picture)
        picture.putMecp(ridgeA, "in a direct message", beacon, now, now)!!
        val chosen = picture.latestMecpReached(ridgeA, now + 30, now + 30)!!
        // A newer beacon replaces it, under the same uid, before the app removes the one it chose.
        val newer = picture.putMecp(ridgeA, "in a direct message", beacon, now + 60, now + 60)!!
        assertEquals(chosen.uid, newer.uid)
        assertNull(picture.forgetMecp(chosen))
        assertTrue(picture.markers(now + 60).any { it.uid == newer.uid })
        assertEquals(newer, picture.forgetMecp(newer))
    }

    @Test
    fun aRepeatedD04RetractsOnlyOnce() {
        val picture = picture()
        twoRidges(picture)
        val first = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/2/C08 48.6520,20.1305")!!, now, now)!!
        val second = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/1/M01 48.6520,20.1305")!!, now + 10, now + 10)!!
        assertEquals(second.uid, picture.forgetLatestMecp(ridgeA, inError, now + 60, now + 60)!!.uid)
        // The same D04 heard again changes nothing; a second D04, sent later, retracts the first message.
        assertNull(picture.forgetLatestMecp(ridgeA, inError, now + 70, now + 60))
        assertEquals(first.uid, picture.forgetLatestMecp(ridgeA, inError, now + 90, now + 90)!!.uid)
    }

    @Test
    fun aD04ThatCannotBeOrderedAgainstAMaydayLeavesItUp() {
        val picture = picture()
        twoRidges(picture)
        // The MAYDAY's time was an hour ahead of this clock when heard; the D04's is right, and
        // more than ten minutes later than the MAYDAY's: a clock put right, or a fast clock and a delay.
        val mayday = picture.putMecp(ridgeA, "in a direct message", Mecp.parse("MECP/0/M01 48.6520,20.1305")!!, now, now + 3_600)!!
        assertNull(picture.latestMecpReached(ridgeA, now + 4_300, now + 4_300))
        assertNull(picture.forgetLatestMecp(ridgeA, inError, now + 4_300, now + 4_300))
        assertTrue(picture.markers(now + 4_300).any { it.uid == mayday.uid })
    }

    @Test
    fun aChannelBeaconIsEndedByTheOnlyContactWithThatName() {
        val picture = picture()
        // The beacon may come before the contact is known: it's decided when the cancel comes.
        val posted = picture.putMecp(ridgeOnChannel, "on #emergency", beacon, now, now)!!
        assertEquals("N:Ridge", posted.senderId)
        picture.putContact(contact('a', name = "Ridge"))
        assertEquals(listOf(posted.uid), picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 60, now + 60).map { it.uid })
    }

    @Test
    fun aChannelBeaconUnderASharedNameIsNotCancelledByEitherContact() {
        val picture = picture()
        picture.putContact(contact('a', name = "Ridge"))
        val posted = picture.putMecp(ridgeOnChannel, "on #emergency", beacon, now, now)!!
        // A second Ridge arrives, whatever the order: neither can cancel it now.
        picture.putContact(contact('b', name = "Ridge"))
        assertTrue(picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 60, now + 60).isEmpty())
        assertNull(picture.forgetLatestMecp(ridgeA, inError, now + 60, now + 60))
        assertEquals(posted.uid, picture.noteOnMecp(ridgeOnChannel, "not acted on", beaconFirst = true)!!.uid)
    }

    @Test
    fun aDirectBeaconAndAChannelBeaconNeverShareAMarker() {
        val picture = picture()
        twoRidges(picture)
        val posted = picture.putMecp(ridgeOnChannel, "on #emergency", beacon, now, now)!!
        val direct = picture.putMecp(ridgeA, "in a direct message", beacon, now + 10, now + 10)!!
        assertNotEquals(posted.uid, direct.uid)
        assertEquals(2, picture.markers(now + 10).count { it.uid.startsWith("MECP-B-") })
    }

    @Test
    fun aLateBeaconDoesNotBringBackACancelledOne() {
        val picture = picture()
        picture.putContact(contact('a', name = "Ridge"))
        picture.putMecp(ridgeA, "in a direct message", beacon, now, sentAt = now)
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 120, sentAt = now + 100)
        assertTrue(picture.isLateBeacon(ridgeA, beacon, sentAt = now + 50, nowSeconds = now + 180))
        assertNull(picture.putMecp(ridgeA, "in a direct message", beacon, now + 180, sentAt = now + 50))
        assertTrue(shownBeacon(picture, now + 180).remarks!!.contains(Mecp.describe(iAmOk)))
        assertNotNull(picture.putMecp(ridgeA, "in a direct message", beacon, now + 240, sentAt = now + 200))
        assertTrue(shownBeacon(picture, now + 240).remarks!!.contains(Mecp.describe(beacon)))
    }

    @Test
    fun aDirectCancelHoldsBackALateChannelCopyFromTheOnlyRidge() {
        val picture = picture()
        picture.putContact(contact('a', name = "Ridge"))
        picture.putMecp(ridgeOnChannel, "on #emergency", beacon, now, sentAt = now)
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 120, sentAt = now + 100)
        assertNull(picture.putMecp(ridgeOnChannel, "on #emergency", beacon, now + 180, sentAt = now + 50))
    }

    @Test
    fun anOlderBeaconRepeatDoesNotReplaceANewerOne() {
        val picture = picture()
        picture.putMecp(ridgeA, "in a direct message", beacon, now, sentAt = now + 300)
        assertNull(picture.putMecp(ridgeA, "in a direct message", beacon, now + 10, sentAt = now + 200))
        // So a cancel sent between them doesn't end it.
        assertTrue(picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 20, sentAt = now + 250).isEmpty())
    }

    @Test
    fun anOldCancelHeardAgainDoesNotEndANewerBeacon() {
        val picture = picture()
        picture.putMecp(ridgeA, "in a direct message", beacon, now, sentAt = now)
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 100, sentAt = now + 100)
        assertNotNull(picture.putMecp(ridgeA, "in a direct message", beacon, now + 200, sentAt = now + 200))
        assertTrue(picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 300, sentAt = now + 100).isEmpty())
        assertTrue(shownBeacon(picture, now + 300).remarks!!.contains(Mecp.describe(beacon)))
        assertTrue(picture.isLateBeacon(ridgeA, beacon, sentAt = now + 90, nowSeconds = now + 300))
    }

    @Test
    fun aCancelIsRememberedThroughClear() {
        val picture = picture()
        assertTrue(picture.endBeacon(ridgeA, "in a direct message", iAmOk, now, sentAt = now).isEmpty())
        picture.clear()
        assertTrue(picture.isLateBeacon(ridgeA, beacon, sentAt = now - 10, nowSeconds = now))
        assertFalse(picture.isLateBeacon(ridgeA, Mecp.parse("MECP/0/M01 48.6520,20.1305")!!, sentAt = now - 10, nowSeconds = now))
    }

    @Test
    fun aClockFarAheadCannotSilenceRightTimeBeacons() {
        val picture = picture()
        val yearAhead = now + 365L * 24 * 3600
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now, sentAt = yearAhead)
        assertFalse(picture.isLateBeacon(ridgeA, beacon, sentAt = now + 5, nowSeconds = now + 10))
        assertNotNull(picture.putMecp(ridgeA, "in a direct message", beacon, now + 10, sentAt = now + 5))
    }

    @Test
    fun aClockFarAheadStillKeepsItsOwnOrder() {
        val picture = picture()
        val t = now + 10_000
        // A cancel and an older beacon, both from a clock far ahead, in either order.
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now, sentAt = t)
        assertTrue(picture.isLateBeacon(ridgeA, beacon, sentAt = t - 10, nowSeconds = now + 10))
        val other = MeshPicture.MecpSender("Peak", "c".repeat(64))
        val shown = picture.putMecp(other, "in a direct message", beacon, now, sentAt = t)!!
        assertTrue(picture.endBeacon(other, "in a direct message", iAmOk, now + 10, sentAt = t - 10).isEmpty())
        assertTrue(picture.markers(now + 10).single { it.uid == shown.uid }.remarks!!.contains(Mecp.describe(beacon)))
    }

    @Test
    fun aCancelThatCannotBeOrderedLeavesAFarAheadBeaconUp() {
        val picture = picture()
        // A beacon from a clock a year ahead, then a right-time "I am OK": they can't be ordered
        // (a clock put right, or an always-fast clock and a long delay), so the emergency stays.
        val posted = picture.putMecp(ridgeA, "in a direct message", beacon, now, sentAt = now + 365L * 24 * 3600)!!
        assertTrue(picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 900, sentAt = now + 900).isEmpty())
        assertFalse(picture.mecpCancelReaches(posted, sentAt = now + 900, nowSeconds = now + 900))
        assertTrue(picture.markers(now + 900).single { it.uid == posted.uid }.remarks!!.contains(Mecp.describe(beacon)))
    }

    @Test
    fun aDelayedOlderCancelFromAFastClockLeavesTheNewerBeacon() {
        val picture = picture()
        // A clock always 1000 s ahead: the beacon is heard at once, an older cancel 500 s late.
        val posted = picture.putMecp(ridgeA, "in a direct message", beacon, now, sentAt = now + 1000)!!
        assertTrue(picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 500, sentAt = now).isEmpty())
        assertFalse(picture.mecpCancelReaches(posted, sentAt = now, nowSeconds = now + 500))
    }

    @Test
    fun cancelsAreCapped() {
        val picture = picture()
        for (i in 0 until 250) picture.endBeacon(MeshPicture.MecpSender("S$i", "%064x".format(i)), "dm", iAmOk, now, now)
        // The oldest are forgotten: sender 0's cancel no longer holds anything back.
        assertFalse(picture.isLateBeacon(MeshPicture.MecpSender("S0", "%064x".format(0)), beacon, now - 10, now))
        assertTrue(picture.isLateBeacon(MeshPicture.MecpSender("S249", "%064x".format(249)), beacon, now - 10, now))
    }

    @Test
    fun aDelayedBeaconCannotSlipUnderACancelAtTheTenMinuteEdge() {
        val picture = picture()
        // A clock 610 s ahead: the cancel is far ahead when heard, the older beacon just isn't.
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now, sentAt = now + 610)
        assertTrue(picture.isLateBeacon(ridgeA, beacon, sentAt = now + 609, nowSeconds = now + 10))
        // Heard together, either side of the edge.
        val other = MeshPicture.MecpSender("Peak", "c".repeat(64))
        picture.endBeacon(other, "in a direct message", iAmOk, now, sentAt = now + 601)
        assertTrue(picture.isLateBeacon(other, beacon, sentAt = now + 600, nowSeconds = now))
    }

    @Test
    fun anOldCancelAtTheEdgeDoesNotEndANewerBeacon() {
        val picture = picture()
        // The beacon is far ahead when heard; an older cancel, heard later, is just believable.
        val shown = picture.putMecp(ridgeA, "in a direct message", beacon, now, sentAt = now + 610)!!
        assertTrue(picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 10, sentAt = now + 605).isEmpty())
        assertTrue(picture.markers(now + 10).single { it.uid == shown.uid }.remarks!!.contains(Mecp.describe(beacon)))
    }

    @Test
    fun aReplayedCancelDoesNotEndABeaconSentAfterAClockFix() {
        val picture = picture()
        val yearAhead = now + 365L * 24 * 3600
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now, sentAt = yearAhead)
        val shown = picture.putMecp(ridgeA, "in a direct message", beacon, now + 10, sentAt = now + 5)!!
        // The year-ahead cancel is heard again.
        assertTrue(picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 20, sentAt = yearAhead).isEmpty())
        assertTrue(picture.markers(now + 20).single { it.uid == shown.uid }.remarks!!.contains(Mecp.describe(beacon)))
    }

    @Test
    fun aReplayedFarAheadBeaconStaysCancelled() {
        val picture = picture()
        val yearAhead = now + 365L * 24 * 3600
        picture.putMecp(ridgeA, "in a direct message", beacon, now, sentAt = yearAhead)
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 900, sentAt = now + 900)
        assertTrue(picture.isLateBeacon(ridgeA, beacon, sentAt = yearAhead, nowSeconds = now + 950))
        assertNull(picture.putMecp(ridgeA, "in a direct message", beacon, now + 950, sentAt = yearAhead))
        // A genuinely newer beacon still shows.
        assertNotNull(picture.putMecp(ridgeA, "in a direct message", beacon, now + 1000, sentAt = now + 1000))
    }

    @Test
    fun aFarAheadCancelDoesNotHideANearerOne() {
        val picture = picture()
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now, sentAt = now + 10_000)
        picture.endBeacon(ridgeA, "in a direct message", iAmOk, now + 10, sentAt = now + 620)
        assertTrue(picture.isLateBeacon(ridgeA, beacon, sentAt = now + 619, nowSeconds = now + 20))
    }

    @Test
    fun aForgedChannelBeaconCannotHoldBackTheRealOne() {
        val picture = picture()
        // Someone posts as "Ridge" on a channel, timed five minutes ahead.
        picture.putMecp(ridgeOnChannel, "on #emergency", beacon, now, sentAt = now + 300)
        // The real Ridge's beacon, with the right time, still shows.
        val real = Mecp.parse("MECP/0/B01 48.7000,20.2000")!!
        assertFalse(picture.isLateBeacon(ridgeOnChannel, real, sentAt = now + 5, nowSeconds = now + 5))
        val shown = picture.putMecp(ridgeOnChannel, "on #emergency", real, now + 5, sentAt = now + 5)!!
        assertEquals(48.7, shown.latitude, 0.0001)
    }

    @Test
    fun aCancelReachesOnlyMessagesSentBeforeIt() {
        val picture = picture()
        val mayday = picture.putMecp(ridgeA, "in a direct message", beacon, now, sentAt = now + 20)!!
        assertEquals(now + 20, mayday.sentAt)
        // An "I am OK" sent at +10, heard after the MAYDAY sent at +20, doesn't reach it.
        assertFalse(picture.mecpCancelReaches(mayday, sentAt = now + 10, nowSeconds = now + 30))
        assertTrue(picture.mecpCancelReaches(mayday, sentAt = now + 25, nowSeconds = now + 30))
        // A place an app built without times is always reached.
        assertTrue(picture.mecpCancelReaches(MeshPicture.MecpPlace("x", "Ridge", 0.0, 0.0), sentAt = 0, nowSeconds = now))
    }
}
