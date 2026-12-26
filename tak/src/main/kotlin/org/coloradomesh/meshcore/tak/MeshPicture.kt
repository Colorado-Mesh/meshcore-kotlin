package org.coloradomesh.meshcore.tak

import org.coloradomesh.meshcore.protocol.Channel
import org.coloradomesh.meshcore.protocol.ChannelMessage
import org.coloradomesh.meshcore.protocol.CompanionFrames
import org.coloradomesh.meshcore.protocol.Contact
import org.coloradomesh.meshcore.protocol.DirectMessage
import org.coloradomesh.meshcore.protocol.Mecp
import org.coloradomesh.meshcore.protocol.Position
import org.coloradomesh.meshcore.protocol.SelfInfo
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * What the bridge knows about the mesh through the connected radio, and how each piece is shown
 * in ATAK: nodes with a position become markers, and each channel becomes a contact.
 *
 * A channel is a contact, not a group chat room, because of how ATAK addresses replies. It sends
 * a reply to a contact it can reach, and the event names that contact, so a contact per channel
 * tells the bridge exactly which channel a message is for. The mesh sender's name stays in the
 * text, as MeshCore sends it.
 *
 * Companion nodes are reachable contacts too, so the ATAK user can message one directly. Only
 * companions: a repeater or room server reads plain text from its admin as a command.
 * A companion with no position on the map still gets a contact, at 0, 0 like the channels,
 * once a direct message has passed between it and the ATAK user, so the conversation can go on.
 *
 * A tracked companion is placed where it last said it was in answer to a position request, when
 * that is newer than its advert, and it shows whatever the filters say: it was chosen by name.
 *
 * [appName] is the app showing the mesh, named in marker remarks ("linked through MeshCore TAK
 * Bridge"). The rest is the same for every app, so a node, channel or MECP marker has the same
 * uid, callsign and team wherever it is shown.
 *
 * Moved from MeshCore TAK Bridge (`app/.../MeshPicture.kt`) in November 2026, for the WearTAK
 * plugin; the only change in the move is [appName].
 */
class MeshPicture(private val appName: String) {
    @Volatile
    private var self: SelfInfo? = null

    /** A channel and the unique name it is shown by. */
    private data class Room(val channel: Channel, val name: String)

    /** Channels by slot index, in the radio's order. */
    @Volatile
    private var rooms: Map<Int, Room> = emptyMap()

    /** Makes each bridge notice's message id unique, so ATAK never drops one as a duplicate. */
    private val noticeSequence = AtomicLong()
    private val contacts = ConcurrentHashMap<String, Contact>()

    /** Where tracked nodes said they were, and when this phone heard it, by public key. */
    private val fixes = ConcurrentHashMap<String, Fix>()

    private data class Fix(val position: Position, val atSeconds: Long)

    /** MECP messages with a position, shown as spot markers until they expire, oldest first. Locked on itself. */
    private val mecpMarks = LinkedHashMap<String, MecpMark>()

    private data class MecpMark(
        val uid: String,
        val sender: String,
        /** Who sent it, as [mecpSenderId] tells senders apart. Never changes. */
        val senderId: String,
        /** When the sender sent the message now shown, by their clock. */
        val sentAt: Long,
        /** Whether [sentAt] was further ahead of this clock than [MAX_CLOCK_SKEW_SECONDS] when heard. */
        val ahead: Boolean,
        /** Where it was heard, such as "on #emergency". */
        val where: String,
        val message: Mecp.Message,
        val latitude: Double,
        val longitude: Double,
        val heardAt: Long,
        /** Later messages about this one that were not acted on, such as an unverified cancel. */
        val notes: List<String> = emptyList(),
    )

    /**
     * A B03 ("cancel beacon, I am OK") as the sender timed it, and whether that time was more
     * than [MAX_CLOCK_SKEW_SECONDS] ahead of this clock when heard. A B01 sent no later than one
     * ([sentBefore]) is a late copy and must not bring the beacon back.
     */
    private data class Cancel(val sentAt: Long, val ahead: Boolean)

    /**
     * Each sender identity's latest cancels ([mecpSenderIds]), up to [MAX_CANCELS_EACH], every
     * one checked: keeping only the greatest time would let a cancel from a clock set far ahead
     * hide a nearer one that holds back a late beacon. Kept through [clear], senders oldest first,
     * up to [MAX_CANCELS]. Locked on [mecpMarks].
     */
    private val beaconCancels = LinkedHashMap<String, List<Cancel>>()

    /**
     * B01 and B03 messages already acted on, by sender identity, sender's time and text
     * ([Mecp.Message.line], so a copy spaced differently is the same message): a copy
     * heard again is the same message, whatever the clocks, and is not acted on twice. Without
     * this, a replayed cancel could end a beacon sent after it, or a replayed beacon come back
     * after its cancel, once a clock set wrong had been put right. Oldest first, up to
     * [MAX_SEEN]. Locked on [mecpMarks].
     */
    private val seenBeaconMessages = LinkedHashSet<String>()

    /**
     * D04 messages already heard, kept the same way as [seenBeaconMessages] but apart from it, so
     * D04 traffic never pushes a beacon or cancel out of that history: a repeated D04 would
     * otherwise retract a second message.
     */
    private val seenRetractions = LinkedHashSet<String>()

    private fun seenKey(id: String, sentAt: Long, message: Mecp.Message) = "$id|$sentAt|${message.line}"

    private fun markSeen(key: String, seen: LinkedHashSet<String> = seenBeaconMessages) {
        seen.remove(key)
        seen.add(key)
        while (seen.size > MAX_SEEN) seen.remove(seen.first())
    }

    /**
     * Who sent an MECP message: the [name] written with it, and the sender's public key when the
     * mesh shows it (a direct message from a known contact; a channel never does).
     */
    data class MecpSender(val name: String, val publicKeyHex: String? = null)

    /**
     * An MECP marker's uid and place, for raising or cancelling an alert about it. [senderId] tells
     * senders apart ([mecpSenderId]); [senderKey] is the sender's public key, when known. [sentAt]
     * is when the message shown was sent, by the sender's clock, and [ahead] whether that was far
     * ahead of this clock when heard ([isMecpTimeAhead]): with them, [mecpCancelReaches] tells
     * whether a later cancel is newer than the message an alert was raised for.
     */
    data class MecpPlace(
        val uid: String,
        val sender: String,
        val latitude: Double,
        val longitude: Double,
        val senderId: String = "N:$sender",
        val senderKey: String? = null,
        val sentAt: Long = Long.MIN_VALUE,
        val ahead: Boolean = false,
    )

    /** Public keys of the companions being tracked. */
    @Volatile
    var tracked: Set<String> = emptySet()

    /** Public keys of companions a direct message has passed with since the radio was chosen. */
    private val talkedTo: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Icon for repeaters and room servers, as `<icon set uid>/<group>/<file>`, or null for the
     * plain installation symbol. ATAK draws the symbol anyway when it lacks the icon set.
     */
    @Volatile
    var relayIconPath: String? = null

    /** Icon for room servers, in the same form as [relayIconPath]. */
    @Volatile
    var roomIconPath: String? = null

    /** ATAK team colour companions are drawn in; one of [TEAM_COLOURS]. */
    @Volatile
    var companionTeam: String = DEFAULT_COMPANION_TEAM

    /** Node types to put on the map, as `Contact.TYPE_` values. Kinds this app does not know always show. */
    @Volatile
    var shownTypes: Set<Int> = ALL_TYPES

    /** Leave off nodes whose last advert is older than this many seconds; null shows them all. */
    @Volatile
    var maxAgeSeconds: Long? = null

    /**
     * Whether a node goes on the map under the current filters. [nowSeconds] is Unix time. The
     * node is judged where the map would draw it, so a newer fix counts even if its advert has no
     * position.
     */
    fun isShown(node: Contact, nowSeconds: Long): Boolean {
        val contact = placed(node)
        if (!contact.hasPosition) return false
        if (contact.publicKeyHex in tracked && fixes.containsKey(contact.publicKeyHex)) return true
        if (contact.type in ALL_TYPES && contact.type !in shownTypes) return false
        val limit = maxAgeSeconds ?: return true
        // A sender's clock can be wrong; an advert dated in the future counts as fresh.
        return nowSeconds - contact.lastAdvert <= limit
    }

    fun markerUid(contact: Contact) = "MESHCORE-${contact.publicKeyHex.take(16)}"

    val hasRadio: Boolean
        get() = self != null

    val channelCount: Int
        get() = rooms.size

    fun setSelf(info: SelfInfo) {
        self = info
    }

    /** The radio's own name, once it has been read. */
    val selfName: String?
        get() = self?.name

    fun putContact(contact: Contact) {
        contacts[contact.publicKeyHex] = contact
    }

    /** A tracked node reported [position], heard at [atSeconds] by this phone's clock. */
    fun putFix(publicKeyHex: String, position: Position, atSeconds: Long) {
        fixes[publicKeyHex] = Fix(position, atSeconds)
    }

    /**
     * The identity an MECP message is kept under: "K:<key>" when the mesh shows the sender's key
     * (a direct message), "N:<name>" when it shows only a name (a channel). It never changes once
     * a marker has it, so two contacts with one name never share a marker (issue #13).
     */
    fun mecpSenderId(sender: MecpSender): String =
        sender.publicKeyHex?.let { "K:$it" } ?: "N:${sender.name}"

    /**
     * Every identity [sender]'s messages are about: their own ([mecpSenderId]) and, when exactly
     * one contact has their name, that contact's other one. So a beacon posted on a channel by the
     * only "Ridge" can be ended by Ridge's "I am OK" by direct message, while under a name two
     * contacts share, neither touches what was posted under the name. Decided when asked, from the
     * contacts known then; markers keep their own identity.
     */
    fun mecpSenderIds(sender: MecpSender): Set<String> {
        val own = mecpSenderId(sender)
        val sole = contacts.values.filter { displayName(it) == sender.name }.singleOrNull()
        return when {
            sole == null -> setOf(own)
            sender.publicKeyHex == null -> setOf(own, "K:${sole.publicKeyHex}")
            sole.publicKeyHex == sender.publicKeyHex -> setOf(own, "N:${sender.name}")
            else -> setOf(own)
        }
    }

    private fun keyOf(senderId: String): String? = senderId.takeIf { it.startsWith("K:") }?.removePrefix("K:")

    private fun place(mark: MecpMark) =
        MecpPlace(mark.uid, mark.sender, mark.latitude, mark.longitude, mark.senderId, keyOf(mark.senderId), mark.sentAt, mark.ahead)

    private fun isAhead(sentAt: Long, nowSeconds: Long) = sentAt > nowSeconds + MAX_CLOCK_SKEW_SECONDS

    /**
     * Whether a sender's time [sentAt] is far ahead of this clock at [nowSeconds], as MECP times
     * are judged: for an app building its own [MecpPlace] (an alert with no marker, say).
     */
    fun isMecpTimeAhead(sentAt: Long, nowSeconds: Long): Boolean = isAhead(sentAt, nowSeconds)

    /**
     * Whether a cancel (B03 or D04) sent at [sentAt], heard at [nowSeconds], reaches the message
     * [place] shows: false when that message was sent after the cancel, as far as the times can be
     * compared ([cancelReaches]), so an older cancel heard late doesn't clear a newer MAYDAY's
     * alert, and when the times can't be compared the alert stays. Apps check it before
     * cancelling an alert; which senders a cancel reaches is [mecpSenderIds].
     */
    fun mecpCancelReaches(place: MecpPlace, sentAt: Long, nowSeconds: Long): Boolean =
        place.sentAt == Long.MIN_VALUE || cancelReaches(sentAt, isAhead(sentAt, nowSeconds), place.sentAt, place.ahead)

    /**
     * Whether a cancel sent at [cancelAt] ([cancelAhead]) reaches a message sent at [messageAt]
     * ([messageAhead]): only when it was sent at or after it and the two can be compared
     * ([sentBefore]). Times on different footings far apart can't be ordered: a clock put right
     * between them, or a clock that's always ahead and a long delay, look the same. Then the
     * emergency stays up rather than be cleared by what may be an older cancel; it lasts until
     * it expires, or a cancel that can be compared ends it.
     */
    private fun cancelReaches(cancelAt: Long, cancelAhead: Boolean, messageAt: Long, messageAhead: Boolean): Boolean =
        cancelAt >= messageAt && (cancelAhead == messageAhead || cancelAt - messageAt <= MAX_CLOCK_SKEW_SECONDS)

    /**
     * Whether a message sent at [earlier] (far ahead when heard: [earlierAhead]) was sent before
     * one at [later] ([laterAhead]), by the sender's clock, as far as the two can be compared.
     *
     * Times on the same footing (both believable, or both far ahead when heard) are compared as
     * they are. Times on different footings are compared only when they're within
     * [MAX_CLOCK_SKEW_SECONDS] of each other: then they're from one clock sitting near the edge
     * of believable, and one message just crossed it (it was heard later, or the other was heard
     * earlier). Further apart, they're from a clock that was set wrong and then put right, and
     * the order of its two settings says nothing about which message came first.
     */
    private fun sentBefore(earlier: Long, earlierAhead: Boolean, later: Long, laterAhead: Boolean, orSame: Boolean): Boolean {
        val before = if (orSame) earlier <= later else earlier < later
        return before && (earlierAhead == laterAhead || later - earlier <= MAX_CLOCK_SKEW_SECONDS)
    }

    /**
     * Whether [message] is a B01 ("distress beacon active") that must not be shown: [sender] sent
     * it, by their clock ([sentAt], seconds), no later than their latest B03, or before the beacon
     * already shown for them (issue #14), as far as the times can be compared ([sentBefore]); or
     * it is a copy of a B01 already shown.
     *
     * "Before the beacon already shown" counts only for a sender known by key. On a channel anyone
     * can write any name with any time, so a forged beacon timed a little ahead must not hold back
     * the real sender's beacons; channel beacons simply replace each other.
     */
    fun isLateBeacon(sender: MecpSender, message: Mecp.Message, sentAt: Long, nowSeconds: Long): Boolean = synchronized(mecpMarks) {
        if (BEACON_ON !in message.codes) return false
        val id = mecpSenderId(sender)
        if (seenKey(id, sentAt, message) in seenBeaconMessages) return true
        val ahead = isAhead(sentAt, nowSeconds)
        val cancels = beaconCancels[id].orEmpty()
        if (cancels.any { sentBefore(sentAt, ahead, it.sentAt, it.ahead, orSame = true) }) return true
        if (sender.publicKeyHex == null) return false
        val shown = mecpMarks[beaconUid(id)]
        shown != null && BEACON_ON in shown.message.codes && sentBefore(sentAt, ahead, shown.sentAt, shown.ahead, orSame = false)
    }

    /**
     * A received MECP message, from [sender], heard [where] ("on #emergency"). Returns where its
     * marker is, or null when it has no position to show, the marker limit left it off, or it is a
     * late beacon ([isLateBeacon]; callers that must tell those apart ask that first).
     *
     * An active beacon (B01) has one marker per sender, which moves as the beacon repeats. Any
     * other message, a beacon acknowledgement (B02) included, since that comes from whoever
     * answers the beacon, gets its own marker; a copy heard again lands on the same one, and only
     * a later send of it (as far as the times can be compared) replaces it.
     * [sentAt] is when the sender sent it, by their clock, in seconds.
     */
    fun putMecp(sender: MecpSender, where: String, message: Mecp.Message, nowSeconds: Long, sentAt: Long): MecpPlace? = synchronized(mecpMarks) {
        if (isLateBeacon(sender, message, sentAt, nowSeconds)) return null
        val id = mecpSenderId(sender)
        val uid = if (BEACON_ON in message.codes) beaconUid(id) else "MECP-${digest("$id|${message.line}")}"
        val lat = message.latitude ?: return null
        val lon = message.longitude ?: return null
        val ahead = isAhead(sentAt, nowSeconds)
        // Expired markers go first, so the limit below never drops a live message to keep a stale one.
        dropExpiredMecp(nowSeconds)
        if (BEACON_ON !in message.codes) {
            // One marker per report ([Mecp.Message.line]): a copy, or an older send of the same
            // report heard late, leaves the marker as it is. Replacing it would give it the older
            // send time, which a D04 sent between the two would then reach, taking down the newer
            // send; and it would change a marker an app has chosen to retract ([forgetMecp]).
            val shown = mecpMarks[uid]
            if (shown != null && sentBefore(sentAt, ahead, shown.sentAt, shown.ahead, orSame = true)) return place(shown)
        }
        mecpMarks.remove(uid)
        val mark = MecpMark(
            uid = uid, sender = sender.name, senderId = id, sentAt = sentAt, ahead = ahead,
            where = where, message = message, latitude = lat, longitude = lon, heardAt = nowSeconds,
        )
        mecpMarks[uid] = mark
        if (BEACON_ON in message.codes) markSeen(seenKey(id, sentAt, message))
        while (mecpMarks.size > MAX_MECP_MARKS) evictOne()
        // The limit can drop the new marker itself, when every other one is more serious.
        if (uid in mecpMarks) place(mark) else null
    }

    /**
     * Spam must not push a real emergency off the map, so the least serious marker goes first:
     * drills, then ROUTINE, and so on up to MAYDAY, the oldest first among equals.
     */
    private fun evictOne() {
        val victim = mecpMarks.values.maxByOrNull { if (it.message.isDrill) DRILL_RANK else it.message.severity } ?: return
        mecpMarks.remove(victim.uid)
    }

    /**
     * "Cancel beacon, I am OK" (B03) from [sender], whose identity is known, sent at [sentAt] by
     * their clock: the beacons [sender] answers for ([mecpSenderIds]) now show the cancel, in
     * their place, and a B01 sent before it no longer counts. A beacon sent after the cancel, on
     * the same footing, stays. Returns the markers changed.
     */
    fun endBeacon(sender: MecpSender, where: String, message: Mecp.Message, nowSeconds: Long, sentAt: Long): List<MecpPlace> = synchronized(mecpMarks) {
        val ahead = isAhead(sentAt, nowSeconds)
        val ended = ArrayList<MecpPlace>()
        for (id in mecpSenderIds(sender)) {
            // A copy of a cancel already acted on changes nothing.
            val seen = seenKey(id, sentAt, message)
            if (seen in seenBeaconMessages) continue
            markSeen(seen)
            recordCancel(id, sentAt, ahead)
            val beacon = mecpMarks[beaconUid(id)] ?: continue
            // An old cancel heard again mustn't end a beacon sent after it, nor one it can't be
            // ordered against.
            if (!cancelReaches(sentAt, ahead, beacon.sentAt, beacon.ahead)) continue
            val changed = beacon.copy(where = where, message = message, heardAt = nowSeconds, sentAt = sentAt, ahead = ahead)
            mecpMarks.remove(beacon.uid)
            mecpMarks[beacon.uid] = changed
            ended.add(place(changed))
        }
        ended
    }

    private fun recordCancel(id: String, sentAt: Long, ahead: Boolean) {
        val was = beaconCancels.remove(id).orEmpty()
        beaconCancels[id] = (was + Cancel(sentAt, ahead)).takeLast(MAX_CANCELS_EACH)
        while (beaconCancels.size > MAX_CANCELS) beaconCancels.remove(beaconCancels.keys.first())
    }

    /**
     * "Ignore previous, sent in error" (D04) from [sender], whose identity is known, sent at
     * [sentAt] by their clock and heard at [nowSeconds]: drops the marker of the message it
     * retracts ([latestMecpReached]) and returns it. Returns null, changing nothing, when no
     * marker of theirs is reached, or when this D04 is a copy of one already heard
     * ([isFirstHearing]), so a repeat doesn't take a second message off the map.
     *
     * An app that keeps MAYDAY alerts with no marker (no position) picks between those and
     * [latestMecpReached] itself, calling [isFirstHearing] and then [forgetMecp] with the marker
     * it chose.
     */
    fun forgetLatestMecp(sender: MecpSender, message: Mecp.Message, nowSeconds: Long, sentAt: Long): MecpPlace? =
        synchronized(mecpMarks) {
            if (!isFirstHearing(sender, message, sentAt)) return null
            latestMecpReached(sender, sentAt, nowSeconds)?.let(::forgetMecp)
        }

    /**
     * The marker a D04 from [sender], sent at [sentAt], retracts: of the markers of those they
     * answer for ([mecpSenderIds]) that the D04 reaches ([mecpCancelReaches]: sent at or before
     * it, as far as the times can be compared), the one sent last by the sender's clock, the
     * later heard on a tie. A message sent after the D04 is never the one it retracts, so a D04
     * heard late doesn't clear a newer emergency; when the times can't be compared, the marker
     * stays. Changes nothing.
     */
    fun latestMecpReached(sender: MecpSender, sentAt: Long, nowSeconds: Long): MecpPlace? = synchronized(mecpMarks) {
        val ids = mecpSenderIds(sender)
        val ahead = isAhead(sentAt, nowSeconds)
        // maxBy keeps the first of equals, so search from the last heard.
        mecpMarks.values.reversed()
            .filter { it.senderId in ids && cancelReaches(sentAt, ahead, it.sentAt, it.ahead) }
            .maxByOrNull { it.sentAt }
            ?.let(::place)
    }

    /**
     * Takes the marker [chosen] off the map, as [latestMecpReached] gave it, and returns it. Does
     * nothing and returns null when that marker is gone or has changed since: a beacon is one
     * marker per sender, so a newer B01 may have replaced it under the same uid, and that newer
     * message must stay.
     */
    fun forgetMecp(chosen: MecpPlace): MecpPlace? = synchronized(mecpMarks) {
        val current = mecpMarks[chosen.uid] ?: return null
        if (place(current) != chosen) return null
        mecpMarks.remove(chosen.uid)
        chosen
    }

    /**
     * True the first time the D04 [message] from [sender], sent at [sentAt], is heard, and false
     * for a copy of it heard again (the last [MAX_SEEN] are remembered). Marks it heard. B01 and
     * B03 are checked by [putMecp] and [endBeacon], in a history of their own.
     */
    fun isFirstHearing(sender: MecpSender, message: Mecp.Message, sentAt: Long): Boolean = synchronized(mecpMarks) {
        val key = seenKey(mecpSenderId(sender), sentAt, message)
        if (key in seenRetractions) return false
        markSeen(key, seenRetractions)
        true
    }

    /**
     * Adds [note] to [sender]'s beacon marker, or else their latest marker, without changing it:
     * for a cancel that cannot be trusted. Returns the marker noted, or null when there is none.
     */
    fun noteOnMecp(sender: MecpSender, note: String, beaconFirst: Boolean): MecpPlace? = synchronized(mecpMarks) {
        val ids = mecpSenderIds(sender)
        val mark = (if (beaconFirst) ids.firstNotNullOfOrNull { mecpMarks[beaconUid(it)] } else null)
            ?: mecpMarks.values.lastOrNull { it.senderId in ids } ?: return null
        val noted = mark.copy(notes = (mark.notes + note).takeLast(MAX_NOTES))
        mecpMarks[mark.uid] = noted
        place(noted)
    }

    private fun beaconUid(senderId: String) = "MECP-B-${digest(senderId)}"

    /** The companion whose name is [name], so an alert can name the node it is about. */
    fun companionNamed(name: String): Contact? =
        contacts.values.firstOrNull { it.type == Contact.TYPE_COMPANION && displayName(it) == name }

    /** Drops MECP markers past their lifetime. Call holding the lock on [mecpMarks]. */
    private fun dropExpiredMecp(nowSeconds: Long) {
        mecpMarks.values.removeAll { nowSeconds - it.heardAt >= lifetime(it.message).seconds }
    }

    private fun mecpMarkers(nowSeconds: Long): List<MarkerSpec> = synchronized(mecpMarks) {
        dropExpiredMecp(nowSeconds)
        mecpMarks.values.map { mark ->
            val m = mark.message
            val left = lifetime(m).minusSeconds(nowSeconds - mark.heardAt)
            MarkerSpec(
                uid = mark.uid,
                cotType = CotEvents.SPOT_TYPE,
                callsign = "${Mecp.headline(m)} ${mark.sender}",
                latitude = mark.latitude,
                longitude = mark.longitude,
                colorArgb = if (m.isDrill) DRILL_COLOUR else SEVERITY_COLOURS[m.severity],
                remarks = "${Mecp.describe(m)}\n${m.raw}\nFrom ${mark.sender} ${mark.where}, heard " +
                    "${TIME.format(Instant.ofEpochSecond(mark.heardAt))} UTC, through $appName" +
                    mark.notes.joinToString("") { "\n$it" },
                staleAfter = if (left < Duration.ofMinutes(1)) Duration.ofMinutes(1) else left,
            )
        }
    }

    /** How long an MECP marker stays: a day for MAYDAY and URGENT, half a day for SAFETY, two hours for ROUTINE. */
    private fun lifetime(message: Mecp.Message): Duration = MECP_LIFETIMES[message.severity]

    private fun noticeId(now: Instant) = "note-${now.toEpochMilli()}-${noticeSequence.incrementAndGet()}"

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** Companions, for choosing which to track: public key and name, by name. */
    fun companions(): List<Pair<String, String>> =
        contacts.values.filter { it.type == Contact.TYPE_COMPANION }
            .map { it.publicKeyHex to displayName(it) }
            .sortedBy { it.second.lowercase() }

    /**
     * The contact as the map shows it: at its reported position when that is newer than its
     * advert. Adverts are dated by the sender's clock and fixes by this phone's, which is close
     * enough to tell which came later.
     */
    private fun placed(contact: Contact): Contact {
        val fix = fixes[contact.publicKeyHex]?.takeIf { it.atSeconds >= contact.lastAdvert } ?: return contact
        return contact.copy(latitude = fix.position.latitude, longitude = fix.position.longitude, lastAdvert = fix.atSeconds)
    }

    /**
     * Channels that share a name get their slot number added so each has its own name. Channels
     * are kept by slot, so a made-up name that matches another channel's (`Ops (0)`) loses nothing;
     * it gets the slot number again until every name is unique.
     */
    fun setChannels(channels: List<Channel>) {
        val repeated = channels.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
        val taken = channels.filter { it.name !in repeated }.map { it.name }.toMutableSet()
        val byIndex = LinkedHashMap<Int, Room>()
        for (channel in channels) {
            var name = channel.name
            if (name in repeated) {
                name = "$name (${channel.index})"
                while (name in taken) name = "$name (${channel.index})"
                taken.add(name)
            }
            byIndex[channel.index] = Room(channel, name)
        }
        rooms = byIndex
    }

    fun clear() {
        self = null
        rooms = emptyMap()
        contacts.clear()
        talkedTo.clear()
        fixes.clear()
        synchronized(mecpMarks) { mecpMarks.clear() }
    }

    /** The companion a chat event from ATAK is for, going by the contact uid it was addressed to. */
    fun companionFor(uid: String?): Contact? {
        if (uid == null) return null
        return contacts.values.firstOrNull { it.type == Contact.TYPE_COMPANION && markerUid(it) == uid }
    }

    fun contactByKey(publicKeyHex: String): Contact? = contacts[publicKeyHex]

    /** The node a direct message came from; the radio names it by the first 6 bytes of its key. */
    fun contactFor(message: DirectMessage): Contact? = contacts.values.firstOrNull { it.publicKeyHex.startsWith(message.senderPrefixHex) }

    /**
     * Notes that a direct message passed with [contact]. True when ATAK needs its contact sent
     * now: the node is a companion that the map does not already show.
     */
    fun noteTalkedTo(contact: Contact, nowSeconds: Long): Boolean {
        if (contact.type != Contact.TYPE_COMPANION) return false
        val added = talkedTo.add(contact.publicKeyHex)
        return added && !isShown(contact, nowSeconds)
    }

    /** A direct message has no prefix added, so it can use every byte the protocol allows. */
    fun maxDirectTextBytes(): Int = CompanionFrames.MAX_DIRECT_TEXT_BYTES

    /** A received direct message as a line from its sender's contact to the ATAK user. */
    fun directLine(message: DirectMessage, atak: ClientIdentity): ChatSpec {
        val contact = contactFor(message)
        // Deterministic, so a sender's retry of one message is still one message in ATAK.
        val id = "dm-${message.senderPrefixHex}-${message.timestamp}-${digest(message.text)}"
        return ChatSpec(
            room = atak.callsign,
            roomId = atak.uid,
            senderUid = contact?.let { markerUid(it) } ?: "MESHCORE-${message.senderPrefixHex}",
            senderCallsign = contact?.let { displayName(it) } ?: message.senderPrefixHex.take(8),
            text = message.text,
            messageId = id,
            sentAt = Instant.ofEpochSecond(message.timestamp),
        )
    }

    /** A line from the bridge in the conversation with [contact], such as a note that a message was not delivered. */
    fun directNotice(contact: Contact, atak: ClientIdentity, text: String, now: Instant) = ChatSpec(
        room = atak.callsign,
        roomId = atak.uid,
        senderUid = markerUid(contact),
        senderCallsign = displayName(contact),
        text = text,
        messageId = noticeId(now),
        sentAt = now,
    )

    fun displayName(contact: Contact) = contact.name.ifEmpty { contact.publicKeyHex.take(8) }

    /** The channel a chat event from ATAK is for, going by the contact it was addressed to. */
    fun channelFor(room: String, roomId: String?): Channel? =
        rooms.values.firstOrNull { uidFor(it.channel.index) == roomId }?.channel
            ?: rooms.values.firstOrNull { callsign(it.channel, it.name) == room }?.channel

    private fun nameFor(channelIndex: Int): String? = rooms[channelIndex]?.name

    private fun uidFor(channelIndex: Int) = "MESHCORE-CH-$channelIndex"

    /**
     * How a channel is named in ATAK. Every channel starts with `#`, so ATAK's alphabetical
     * contact list keeps them together, ahead of the nodes: `#Public`, a hashtag channel as
     * MeshCore writes it, and a private channel with a lock after the `#`. The lock sorts after
     * letters, so the private channels follow the others within the group.
     */
    internal fun callsign(channel: Channel, name: String) = when (channel.kind) {
        Channel.Kind.HASHTAG -> if (name.startsWith("#")) name else "#$name"
        Channel.Kind.PRIVATE -> "#$LOCK $name"
        Channel.Kind.PUBLIC -> if (name.startsWith("#")) name else "#$name"
    }

    /** The most text ATAK may send on a channel: the radio puts its own name and ": " in front. */
    fun maxTextBytes(): Int {
        val nameBytes = (self?.name ?: "").toByteArray(Charsets.UTF_8).size
        return (CompanionFrames.MAX_CHANNEL_TEXT_BYTES - nameBytes - 3).coerceIn(20, 133)
    }

    /** A contact for every channel, then every node that shares a position. */
    fun markers(nowSeconds: Long = System.currentTimeMillis() / 1000): List<MarkerSpec> {
        if (self == null) return emptyList()
        val list = ArrayList<MarkerSpec>()
        for ((channel, name) in rooms.values) {
            // A contact has to have a point. A channel has no place, so it sits at 0, 0, off any map in use.
            list.add(
                MarkerSpec(
                    uid = uidFor(channel.index),
                    cotType = "a-f-G-U-C",
                    callsign = callsign(channel, name),
                    latitude = 0.0,
                    longitude = 0.0,
                    team = "White",
                    role = "Team Member",
                    remarks = "MeshCore channel ${channel.index}, linked through $appName",
                    endpoint = "*:-1:stcp",
                ),
            )
        }
        for (known in contacts.values) {
            val contact = placed(known)
            val fix = fixes[contact.publicKeyHex]?.takeIf { it.atSeconds == contact.lastAdvert }
            val companion = contact.type == Contact.TYPE_COMPANION
            if (!isShown(contact, nowSeconds)) {
                // Off the map, but in a conversation with the ATAK user: keep it reachable.
                if (companion && contact.publicKeyHex in talkedTo) {
                    list.add(
                        MarkerSpec(
                            uid = markerUid(contact),
                            cotType = "a-f-G-U-C",
                            callsign = displayName(contact),
                            latitude = 0.0,
                            longitude = 0.0,
                            team = companionTeam,
                            role = "Team Member",
                            remarks = "MeshCore companion with no position on the map, for direct messages",
                            endpoint = "*:-1:stcp",
                        ),
                    )
                }
                continue
            }
            list.add(
                MarkerSpec(
                    uid = markerUid(contact),
                    cotType = when (contact.type) {
                        Contact.TYPE_COMPANION -> "a-f-G-U-C"
                        Contact.TYPE_SENSOR -> "a-f-G-E-S"
                        else -> "a-f-G-I"
                    },
                    callsign = displayName(contact),
                    latitude = contact.latitude,
                    longitude = contact.longitude,
                    endpoint = if (companion) "*:-1:stcp" else null,
                    iconsetPath = when (contact.type) {
                        Contact.TYPE_REPEATER -> relayIconPath
                        Contact.TYPE_ROOM_SERVER -> roomIconPath
                        else -> null
                    },
                    team = if (companion) companionTeam else null,
                    role = if (companion) "Team Member" else null,
                    remarks = if (fix != null) {
                        "MeshCore ${kind(contact.type)}, tracked: position reported ${TIME.format(Instant.ofEpochSecond(fix.atSeconds))} UTC"
                    } else {
                        "MeshCore ${kind(contact.type)}, last advert ${TIME.format(Instant.ofEpochSecond(contact.lastAdvert))} UTC"
                    },
                ),
            )
        }
        list.addAll(mecpMarkers(nowSeconds))
        return list
    }

    /** Nodes on the map under the current filters. */
    val positionedCount: Int
        get() {
            val now = System.currentTimeMillis() / 1000
            return contacts.values.count { isShown(it, now) }
        }

    val contactCount: Int
        get() = contacts.size

    private fun kind(type: Int) = when (type) {
        Contact.TYPE_COMPANION -> "companion"
        Contact.TYPE_REPEATER -> "repeater"
        Contact.TYPE_ROOM_SERVER -> "room server"
        Contact.TYPE_SENSOR -> "sensor"
        else -> "node"
    }

    /** A received channel message as a line from its channel's contact, or null when the channel is not known. */
    fun chatLine(message: ChannelMessage, atak: ClientIdentity): ChatSpec? {
        val name = nameFor(message.channelIndex) ?: return null
        val id = "rx-${message.channelIndex}-${message.timestamp}-${digest(message.text)}"
        return line(message.channelIndex, name, atak, message.text, Instant.ofEpochSecond(message.timestamp), id)
    }

    /** A line from the bridge itself, such as a note that a message could not be sent. */
    fun notice(channelIndex: Int, atak: ClientIdentity, text: String, now: Instant): ChatSpec? {
        val name = nameFor(channelIndex) ?: return null
        return line(channelIndex, name, atak, text, now, noticeId(now))
    }

    /** A direct message to the ATAK user from the channel's contact. */
    private fun line(channelIndex: Int, name: String, atak: ClientIdentity, text: String, sentAt: Instant, id: String) = ChatSpec(
        room = atak.callsign,
        roomId = atak.uid,
        senderUid = uidFor(channelIndex),
        senderCallsign = rooms[channelIndex]?.let { callsign(it.channel, it.name) } ?: name,
        text = text,
        messageId = id,
        sentAt = sentAt,
    )

    companion object {
        val ALL_TYPES: Set<Int> =
            setOf(Contact.TYPE_COMPANION, Contact.TYPE_REPEATER, Contact.TYPE_ROOM_SERVER, Contact.TYPE_SENSOR)

        /** The uid of the GeoOps icon set. */
        private const val GEOOPS_SET = "83198b4872a8c34eb9c549da8a4de5a28f07821185b39a2277948f66c24ac17a"

        /** A few GeoOps WildFire icons that suit radio sites, by the name the set gives each. */
        val GEOOPS_ICONS: Map<String, String> = listOf(
            "Repeater",
            "Repeater Mobile Relay",
            "Internet Access",
            "Telephone",
            "Lookout",
            "Incident Command Post",
            "Ranger Station",
        ).associateWith { "$GEOOPS_SET/WildFire/$it.png" }

        /** The team colours ATAK offers. */
        val TEAM_COLOURS = listOf(
            "White", "Yellow", "Orange", "Magenta", "Red", "Maroon", "Purple",
            "Dark Blue", "Blue", "Cyan", "Teal", "Green", "Dark Green", "Brown",
        )
        const val DEFAULT_COMPANION_TEAM = "Cyan"
        private const val LOCK = "🔒"

        /** MECP's "distress beacon active". */
        private const val BEACON_ON = "B01"
        private const val MAX_MECP_MARKS = 50
        private const val MAX_NOTES = 5

        /** How far ahead of this clock a sender's timestamp is believable. */
        private const val MAX_CLOCK_SKEW_SECONDS = 600L

        /** Cancels remembered for each sender. */
        private const val MAX_CANCELS_EACH = 8

        /** Beacons and cancels remembered as already acted on. */
        private const val MAX_SEEN = 500

        /** Senders whose beacon cancels are remembered. */
        private const val MAX_CANCELS = 200

        /** Drills rank below ROUTINE (3) when markers must be dropped. */
        private const val DRILL_RANK = 4
        private val MECP_LIFETIMES = listOf(Duration.ofHours(24), Duration.ofHours(24), Duration.ofHours(12), Duration.ofHours(2))

        /** Spot marker colours by severity, as ATAK's signed ARGB: red, orange, yellow, white; grey for drills. */
        private val SEVERITY_COLOURS = listOf(0xFFFF0000.toInt(), 0xFFFF8C00.toInt(), 0xFFFFD700.toInt(), 0xFFFFFFFF.toInt())
        private val DRILL_COLOUR = 0xFFA0A0A0.toInt()
        private const val MAX_ICON_PATH = 256

        /** True for `<set uid>/<group>/<file>` with nothing that could break out of an XML attribute. */
        fun isIconPath(value: String): Boolean {
            if (value.length > MAX_ICON_PATH || value.any { it in "<>\"'&" || it.isISOControl() }) return false
            val parts = value.split('/')
            return parts.size == 3 && parts.all { it.isNotBlank() }
        }

        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)
    }
}
