package org.coloradomesh.meshcore.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MECP's conformance cases for its free-text conventions, from `freetext/tests.json` in
 * github.com/mecp-org/MECP at tag v1.6.0 (CC0, schemaVersion 3), one row per case, in the same order. Each case
 * gives a message, everything a conforming decoder takes from it, as MECP's own checker
 * (`scripts/check-freetext.mjs`) compares it, and its codes (the case's `message.codes`): a
 * convention left out means nothing is taken for it (the file's explicit nulls are dropped here),
 * and a null expectation means the text is not an MECP message. A position is
 * `listOf(latitude, longitude)`. The cases' encoder fields (`message.freetext`, `canonical`) are
 * not used: this library only decodes. Titles are MECP's, word for word; some describe the
 * `canonical` field (the GPS rounding cases), and their decoded values are as sent, unrounded.
 */
class MecpConformanceTest {
    private class Case(val title: String, val input: String, val expected: Map<String, Any>?, val codes: List<String>?)

    private val cases = listOf(
        Case("Timestamp: out-of-range values are skipped and the first valid one is used", "MECP/3/L06 @2460 @1400 @1530", mapOf("timestamp" to "14:00"), listOf("L06")),
        Case("Timestamp: an out-of-range value is not decoded", "MECP/3/L06 @9999", mapOf(), listOf("L06")),
        Case("Timestamp: an hour above 23 is not decoded", "MECP/3/L06 @2400", mapOf(), listOf("L06")),
        Case("Timestamp: a minute above 59 is not decoded", "MECP/3/L06 @1260", mapOf(), listOf("L06")),
        Case("Timestamp: a three-digit value implies a leading zero hour", "MECP/3/L01 @123", mapOf("timestamp" to "01:23"), listOf("L01")),
        Case("Timestamp: trailing punctuation is a boundary", "MECP/2/T05 @1430,", mapOf("timestamp" to "14:30"), listOf("T05")),
        Case("Timestamp: a sigil inside a word is not decoded", "MECP/2/T05 meet@1430", mapOf(), listOf("T05")),
        Case("Timestamp: an equals sign is not a boundary", "MECP/3/L06 eta=@1430", mapOf(), listOf("L06")),
        Case("Reference: trailing punctuation is a boundary", "MECP/2/C08 #base-camp,", mapOf("reference" to "base-camp"), listOf("C08")),
        Case("Reference: parentheses are boundaries", "MECP/2/C08 (#tag)", mapOf("reference" to "tag"), listOf("C08")),
        Case("Reference: the full tag is kept, not truncated", "MECP/2/C08 #basecamp", mapOf("reference" to "basecamp"), listOf("C08")),
        Case("Reference: decodes lowercase with `_` as `-`", "MECP/2/C08 #Base_Camp", mapOf("reference" to "base-camp"), listOf("C08")),
        Case("Reference: a separator run normalises to one -", "MECP/2/C08 #day--2", mapOf("reference" to "day-2"), listOf("C08")),
        Case("Reference: a leading separator is not a reference", "MECP/2/C08 #_hut", mapOf(), listOf("C08")),
        Case("Reference: a trailing separator is not a reference", "MECP/2/C08 #hut_", mapOf(), listOf("C08")),
        Case("Reference: an ideographic space (U+3000) is a boundary", "MECP/2/C08 #hut\u3000ok", mapOf("reference" to "hut"), listOf("C08")),
        Case("Reference: an Arabic comma (U+060C) is a boundary", "MECP/2/C08 #hut\u060Cok", mapOf("reference" to "hut"), listOf("C08")),
        Case("Reference: a right double quotation mark (U+201D) is a boundary", "MECP/2/C08 #hut\u201Dok", mapOf("reference" to "hut"), listOf("C08")),
        Case("Reference: an ideographic comma (U+3001) is a boundary", "MECP/2/C08 #hut\u3001ok", mapOf("reference" to "hut"), listOf("C08")),
        Case("Reference: a fullwidth comma (U+FF0C) is a boundary", "MECP/2/C08 #hut\uFF0Cok", mapOf("reference" to "hut"), listOf("C08")),
        Case("Reference: a slash is not a boundary", "MECP/2/C08 #hut2/basecamp", mapOf(), listOf("C08")),
        Case("Reference: a fragment inside a URL is not decoded", "MECP/3/L06 see https://example.org/#notes", mapOf(), listOf("L06")),
        Case("Pax: letters after the unit prevent a match", "MECP/1/S01 3paxmore", mapOf(), listOf("S01")),
        Case("Pax: zero fails validation and the next value is used", "MECP/1/S01 0pax 2pax", mapOf("pax" to 2), listOf("S01")),
        Case("Pax: leading zeros are ignored", "MECP/1/S01 04pax", mapOf("pax" to 4), listOf("S01")),
        Case("Pax: parentheses are boundaries", "MECP/1/S01 (4pax)", mapOf("pax" to 4), listOf("S01")),
        Case("Pax: the unit is case-insensitive and a trailing period is a boundary", "MECP/1/S01 4Pax.", mapOf("pax" to 4), listOf("S01")),
        Case("Pax: a no-break space (U+00A0) is a boundary", "MECP/1/S01 4pax\u00A0water", mapOf("pax" to 4), listOf("S01")),
        Case("Pax: a vertical tab (U+000B) is not a boundary", "MECP/1/S01 4pax\u000Bwater", mapOf(), listOf("S01")),
        Case("Pax: U+FEFF is not a boundary and must not invent a person count on re-encode", "MECP/1/S01 4\uFEFFpax", mapOf(), listOf("S01")),
        Case("Pax: U+FEFF after the unit is not a boundary (must not invent pax on re-encode)", "MECP/1/S01 4pax\uFEFFwater", mapOf(), listOf("S01")),
        Case("Callsign: trailing U+FEFF is not a boundary", "MECP/3/L20 ~ABC\uFEFF", mapOf(), listOf("L20")),
        Case("Reference: U+FEFF is not a boundary and must not invent a reference on re-encode", "MECP/2/C08 #hut\uFEFFok", mapOf(), listOf("C08")),
        Case("GPS: U+FEFF after the comma is not a space separator", "MECP/0/M04 48.1,\uFEFF2.3", mapOf(), listOf("M04")),
        Case("Pax: the first value wins", "MECP/1/S01 2pax 5pax", mapOf("pax" to 2), listOf("S01")),
        Case("Pax: an asterisk is not a boundary", "MECP/1/S01 3pax*", mapOf(), listOf("S01")),
        Case("Claim order: timestamp minutes are not a person count", "MECP/1/S01 @6:30 pax", mapOf("timestamp" to "06:30"), listOf("S01")),
        Case("Claim order: two-digit hour timestamp minutes are not a person count", "MECP/1/S01 @14:30 pax", mapOf("timestamp" to "14:30"), listOf("S01")),
        Case("Claim order: a count after a colon timestamp still decodes", "MECP/1/S01 @06:30 4 pax", mapOf("timestamp" to "06:30", "pax" to 4), listOf("S01")),
        Case("Claim order: a count before a colon timestamp still decodes", "MECP/2/T05 Rockfall near #base-camp, 3 PAX turned back @6:30.", mapOf("pax" to 3, "timestamp" to "06:30", "reference" to "base-camp"), listOf("T05")),
        Case("Claim order: a position after a person count decodes, and comes first in canonical form", "MECP/0/M01 2pax 48.652,20.1305 trapped", mapOf("gps" to listOf(48.652, 20.1305), "pax" to 2), listOf("M01")),
        Case("Claim order: GPS longitude digits are not a person count", "MECP/0/M01 47.3769,8.5417 pax", mapOf("gps" to listOf(47.3769, 8.5417)), listOf("M01")),
        Case("Claim order: a comma after a claimed timestamp is not a decimal comma", "MECP/1/S01 @1430,4pax", mapOf("timestamp" to "14:30", "pax" to 4), listOf("S01")),
        Case("Claim order: the minutes of a claimed timestamp are not the hour of a clock", "MECP/1/S01 @6:12:12pax", mapOf("timestamp" to "06:12", "pax" to 12), listOf("S01")),
        Case("Claim order: a comma after a claimed timestamp does not hide a duration", "MECP/2/R03 @1430,45min", mapOf("timestamp" to "14:30", "duration" to 45), listOf("R03")),
        Case("Claim order: the minutes of a claimed timestamp do not hide a duration", "MECP/2/R03 @6:12:45min", mapOf("timestamp" to "06:12", "duration" to 45), listOf("R03")),
        Case("Claim order: a comma after a claimed colon timestamp is not a decimal comma", "MECP/1/S01 @14:30,4pax", mapOf("timestamp" to "14:30", "pax" to 4), listOf("S01")),
        Case("Claim order: the digits of a claimed callsign are not the hour of a clock", "MECP/3/L20 ~12:30pax", mapOf("callsign" to "12", "pax" to 30), listOf("L20")),
        Case("Claim order: a comma after a claimed position is not a decimal comma", "MECP/0/M01 47.3769,8.5417,4pax", mapOf("gps" to listOf(47.3769, 8.5417), "pax" to 4), listOf("M01")),
        Case("Pax: a decimal fraction is not a person count", "MECP/1/S01 1.5 pax", mapOf(), listOf("S01")),
        Case("Pax: a comma decimal fraction is not a person count", "MECP/1/S01 2,5 pax", mapOf(), listOf("S01")),
        Case("Pax: glued timestamp minutes are not a person count", "MECP/1/S01 @6:30pax", mapOf(), listOf("S01")),
        Case("Duration: glued hour after colon timestamp minutes is not a duration", "MECP/2/R03 @6:30h", mapOf(), listOf("R03")),
        Case("Duration: glued min after colon timestamp minutes is not a duration", "MECP/2/R03 @14:30min", mapOf(), listOf("R03")),
        Case("Duration: spaced min after colon timestamp is time only", "MECP/2/R03 @14:30 min", mapOf("timestamp" to "14:30"), listOf("R03")),
        Case("Duration: a bare number before colon clock digits is not an ETA", "MECP/2/R03 14:30", mapOf(), listOf("R03")),
        Case("Duration: ETA-prefixed bare number before colon clock digits is not an ETA", "MECP/2/R03 ETA 14:30", mapOf(), listOf("R03")),
        Case("Duration: a bare number without a following colon clock still decodes", "MECP/2/R03 14", mapOf("duration" to 14), listOf("R03")),
        Case("Duration: bare number before colon rejects on the next two minute digits only", "MECP/2/R03 14:300", mapOf(), listOf("R03")),
        Case("Duration: ordinary colon punctuation after a bare number still decodes", "MECP/2/R03 45: on the way", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: clock minutes without @ are not a unit-bearing duration", "MECP/2/R03 14:30h", mapOf(), listOf("R03")),
        Case("Pax: clock minutes without @ are not a person count", "MECP/1/S01 14:30 pax", mapOf(), listOf("S01")),
        Case("Pax: a decimal fraction with a leading zero is not a person count", "MECP/1/S01 1.05pax", mapOf(), listOf("S01")),
        Case("Pax: a second decimal fraction with a leading zero is not a person count", "MECP/1/S01 2.05pax", mapOf(), listOf("S01")),
        Case("Pax: zero-padded clock minutes without @ are not a person count", "MECP/1/S01 14:05 pax", mapOf(), listOf("S01")),
        Case("Pax: a coordinate-like fraction with a leading zero is not a person count", "MECP/1/S01 8.05417 pax", mapOf(), listOf("S01")),
        Case("App designator: ETA-shaped first token with U is a designator, not a duration", "MECP/2/U04 R03 eta 45", mapOf("appDesignator" to "eta"), listOf("U04", "R03")),
        Case("GPS: an out-of-range position is skipped and the next valid one is used", "MECP/3/L06 95.0,200.0 47.3,8.5", mapOf("gps" to listOf(47.3, 8.5)), listOf("L06")),
        Case("GPS: a position is not read from inside an out-of-range one", "MECP/3/L06 95.0,20.0,8.5", mapOf(), listOf("L06")),
        Case("GPS: integers with a decimal comma are not a position", "MECP/3/L02 2,5 km", mapOf(), listOf("L02")),
        Case("GPS: a plus sign and a space after the comma are accepted", "MECP/0/M04 +48.8566, 2.3522", mapOf("gps" to listOf(48.8566, 2.3522)), listOf("M04")),
        Case("GPS: a latitude just above 90 is not decoded", "MECP/0/M04 90.0001,0.0", mapOf(), listOf("M04")),
        Case("GPS: letters before the position prevent a match", "MECP/0/M01 x48.65,20.13", mapOf(), listOf("M01")),
        Case("GPS: more than six fractional digits round half away from zero (\u00A76.1 example)", "MECP/0/M04 48.85661234,2.35221234", mapOf("gps" to listOf(48.85661234, 2.35221234)), listOf("M04")),
        Case("GPS: tie at the seventh digit rounds half away from zero", "MECP/0/M04 48.8566125,2.3522125", mapOf("gps" to listOf(48.8566125, 2.3522125)), listOf("M04")),
        Case("GPS: half away from zero keeps the minus when the rounded value is non-zero", "MECP/0/M04 -0.0000005,1.0", mapOf("gps" to listOf(-5.0E-7, 1.0)), listOf("M04")),
        Case("GPS: a value that rounds to zero drops the minus", "MECP/0/M04 -0.0000004,1.0", mapOf("gps" to listOf(-4.0E-7, 1.0)), listOf("M04")),
        Case("GPS: round from the capture digit string, not the IEEE double", "MECP/0/M04 48.856612499999999999,1.0", mapOf("gps" to listOf(48.8566125, 1.0)), listOf("M04")),
        Case("GPS: canonical form removes trailing zeros but keeps one fractional digit", "MECP/0/M04 48.6520,-10.0000", mapOf("gps" to listOf(48.652, -10.0)), listOf("M04")),
        Case("Callsign: a prefix separated by a slash is kept", "MECP/3/L20 ~DL/OK1ABC", mapOf("callsign" to "DL/OK1ABC"), listOf("L20")),
        Case("Callsign: one longer than 12 characters is skipped and the next valid one is used", "MECP/3/L20 ~ABCDEFGHIJKLM ~OK1ABC", mapOf("callsign" to "OK1ABC"), listOf("L20")),
        Case("Callsign: exactly 12 characters is accepted", "MECP/3/L20 ~ABCDEFGHIJKL", mapOf("callsign" to "ABCDEFGHIJKL"), listOf("L20")),
        Case("Callsign: an APRS/AX.25 SSID is not decoded, and the message is still valid", "MECP/3/L20 ~W1AW-9", mapOf(), listOf("L20")),
        Case("Callsign: an empty leading slash segment is not a callsign", "MECP/3/L20 ~/OK1ABC", mapOf(), listOf("L20")),
        Case("Callsign: an empty trailing slash segment is not a callsign", "MECP/3/L20 ~OK1ABC/", mapOf(), listOf("L20")),
        Case("Callsign: an empty middle slash segment is not a callsign", "MECP/3/L20 ~A//B", mapOf(), listOf("L20")),
        Case("Language: an underscore region tag is normalised to lowercase with a hyphen", "MECP/3/L04 @zh_CN", mapOf("language" to "zh-cn"), listOf("L04")),
        Case("Language: a hyphenated region tag is normalised to lowercase", "MECP/3/L04 @zh-TW", mapOf("language" to "zh-tw"), listOf("L04")),
        Case("Language: a script and region tag with mixed separators is normalised to lowercase with hyphens", "MECP/3/L04 @zh_Hant-TW", mapOf("language" to "zh-hant-tw"), listOf("L04")),
        Case("Language: a tag with several subtags is normalised to lowercase", "MECP/3/L04 @sr-Latn-RS", mapOf("language" to "sr-latn-rs"), listOf("L04")),
        Case("Language: a numeric region subtag (es-419, Latin American Spanish) is kept", "MECP/3/L04 @es-419", mapOf("language" to "es-419"), listOf("L04")),
        Case("Language: a three-letter primary subtag (yue, Cantonese) is decoded", "MECP/3/L04 @yue", mapOf("language" to "yue"), listOf("L04")),
        Case("Language: an uppercase tag is normalised to lowercase", "MECP/3/L04 @DE", mapOf("language" to "de"), listOf("L04")),
        Case("Duration: minutes", "MECP/2/R03 45min", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: days are converted to minutes, with no upper bound", "MECP/2/R03 2d", mapOf("duration" to 2880), listOf("R03")),
        Case("Duration: hours are converted to minutes", "MECP/2/R03 48h", mapOf("duration" to 2880), listOf("R03")),
        Case("Duration: a large minute count is not capped", "MECP/2/R03 2880min", mapOf("duration" to 2880), listOf("R03")),
        Case("Duration: an ETA prefix is accepted", "MECP/2/R03 ETA 45min", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: a bare number as the first freetext token is minutes", "MECP/2/R03 45", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: R03 applies when it is not the first code, alongside a position", "MECP/2/C01 R03 P05 47.3769,12.1048 45min", mapOf("gps" to listOf(47.3769, 12.1048), "duration" to 45), listOf("C01", "R03", "P05")),
        Case("Duration: not decoded without R03", "MECP/3/L06 45min", mapOf(), listOf("L06")),
        Case("Duration: a bare number that is not the first freetext token is not decoded", "MECP/2/C01 R03 1pax 45", mapOf("pax" to 1), listOf("C01", "R03")),
        Case("Duration: a bare number that is the start of spaced pax is not a duration", "MECP/2/R03 4 pax", mapOf("pax" to 4), listOf("R03")),
        Case("Duration: a bare number after ETA that is the start of spaced pax is not a duration", "MECP/2/R03 ETA 4 pax", mapOf("pax" to 4), listOf("R03")),
        Case("Duration: glued pax as the first freetext token is pax only", "MECP/2/R03 4pax", mapOf("pax" to 4), listOf("R03")),
        Case("Duration: spaced pax still allows a later unit-bearing duration", "MECP/2/R03 4 pax 45min", mapOf("pax" to 4, "duration" to 45), listOf("R03")),
        Case("Duration: a bare number and a later glued pax are both decoded", "MECP/2/R03 45 4pax", mapOf("duration" to 45, "pax" to 4), listOf("R03")),
        Case("Duration: seconds are not a unit", "MECP/2/R03 30s", mapOf(), listOf("R03")),
        Case("Duration: a value in seconds is skipped and the next value is used", "MECP/2/R03 30s 45min", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: a position as the first freetext token is not a bare number", "MECP/2/R03 47.3769,12.1048", mapOf("gps" to listOf(47.3769, 12.1048)), listOf("R03")),
        Case("Duration: a bare number followed by a period is minutes", "MECP/2/R03 45.", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: a zero value is skipped and the bare number is used", "MECP/2/R03 45 0h", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: a value with a unit is preferred over a bare number", "MECP/2/R03 45 2h", mapOf("duration" to 120), listOf("R03")),
        Case("Duration: the first value by position wins (days before minutes)", "MECP/2/R03 2d 45min", mapOf("duration" to 2880), listOf("R03")),
        Case("Duration: the first value by position wins (minutes before hours)", "MECP/2/R03 45min 2h", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: hours and minutes separated by a space are combined", "MECP/2/R03 1h 30min", mapOf("duration" to 90), listOf("R03")),
        Case("Duration: a space between the number and the unit is accepted", "MECP/2/R03 2 h", mapOf("duration" to 120), listOf("R03")),
        Case("Duration: a decimal hour is not read from its fractional part", "MECP/2/R03 1.5h", mapOf(), listOf("R03")),
        Case("Duration: a decimal with a comma is not read from its fractional part", "MECP/2/R03 2,5h", mapOf(), listOf("R03")),
        Case("Duration: a decimal below one is not read from its fractional part", "MECP/2/R03 0.5h", mapOf(), listOf("R03")),
        Case("Duration: a decimal day is not read from its fractional part", "MECP/2/R03 1.25d", mapOf(), listOf("R03")),
        Case("Duration: a decimal minute value is not read from its fractional part", "MECP/2/R03 2.5min", mapOf(), listOf("R03")),
        Case("Duration: a skipped decimal value lets the next value be used", "MECP/2/R03 1.5h 45min", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: a period after a letter still separates a value", "MECP/2/R03 hut.2h", mapOf("duration" to 120), listOf("R03")),
        Case("Message: a trailing space is trimmed on decode", "MECP/1/T05 ", mapOf(), listOf("T05")),
        Case("Message: a lowercase first code is not a code, so the message has no codes and is invalid", "MECP/1/t05 x", null, null),
        Case("Message: a repeated code is still valid", "MECP/1/T05 T05 damaged", mapOf(), listOf("T05", "T05")),
        Case("Message: an unknown but well-formed code is still a valid message", "MECP/3/Z99 hello", mapOf(), listOf("Z99")),
        Case("Message: a lowercase code ends the code section, so a lowercase r03 does not enable duration", "MECP/2/L01 r03 45min", mapOf(), listOf("L01")),
        Case("Message: no codes after the severity is invalid", "MECP/0/", null, null),
        Case("Message: a missing code section is invalid", "MECP/0", null, null),
        Case("Message: text before the prefix is invalid", "see MECP/0/M01", null, null),
        Case("Message: severity above 3 is invalid", "MECP/4/M01", null, null),
        Case("Message: one trailing LF is removed before matching", "MECP/1/T05 T05 damaged\u000A", mapOf(), listOf("T05", "T05")),
        Case("Message: one trailing CRLF is removed before matching", "MECP/1/T05 T05 damaged\u000D\u000A", mapOf(), listOf("T05", "T05")),
        Case("Message: one trailing CR is removed before matching", "MECP/1/T05 T05 damaged\u000D", mapOf(), listOf("T05", "T05")),
        Case("Message: an embedded LF is invalid", "MECP/1/T05 foo\u000Abar", null, null),
        Case("Message: an embedded line separator (U+2028) is invalid", "MECP/1/T05 foo\u2028bar", null, null),
        Case("Message: an embedded form feed is invalid", "MECP/1/T05 foo\u000Cbar", null, null),
        Case("Message: decoders accept a message longer than 200 bytes (202 bytes)", "MECP/0/M01 " + "A".repeat(191), mapOf(), listOf("M01")),
        Case("App designator: first freetext token when a U code is present", "MECP/2/U04 rem #site-a", mapOf("appDesignator" to "rem", "reference" to "site-a"), listOf("U04")),
        Case("App designator: still decoded alongside a shared code", "MECP/1/M01 U04 rem needs help", mapOf("appDesignator" to "rem"), listOf("M01", "U04")),
        Case("App designator: hyphenated designator", "MECP/2/U01 mecp-app", mapOf("appDesignator" to "mecp-app"), listOf("U01")),
        Case("App designator: not decoded without a U code", "MECP/3/L01 rem running late", mapOf(), listOf("L01")),
        Case("App designator: U code with no freetext has no designator", "MECP/2/U04", mapOf(), listOf("U04")),
        Case("App designator: a leading reference is not a designator, and a later word is not taken", "MECP/2/U04 #site-a rem", mapOf("reference" to "site-a"), listOf("U04")),
        Case("App designator: uppercase first token is not a designator", "MECP/2/U04 REM payload", mapOf(), listOf("U04")),
        Case("App designator: a bare digit after R03+U is not a designator", "MECP/0/R03 U02 4", mapOf("duration" to 4), listOf("R03", "U02")),
        Case("Message: two spaces after a code still take the next code", "MECP/1/M01 T05  x", mapOf(), listOf("M01", "T05")),
        Case("Message: a tab after a code is a separator", "MECP/1/M01 T05\u0009x", mapOf(), listOf("M01", "T05")),
        Case("Message: a no-break space after a code is a separator", "MECP/1/M01 T05\u00A0x", mapOf(), listOf("M01", "T05")),
        Case("Message: a space and a no-break space before a code-shaped token still take that code", "MECP/1/M01 \u00A0T05 x", mapOf(), listOf("M01", "T05")),
        Case("Message: two spaces after B01 still decode a MAYDAY", "MECP/0/B01  help", mapOf(), listOf("B01")),
        Case("Message: a trailing space after a MAYDAY freetext is trimmed on decode", "MECP/0/B01 help ", mapOf(), listOf("B01")),
        Case("Message: a no-break space after B01 still decodes a MAYDAY", "MECP/0/B01\u00A0help", mapOf(), listOf("B01")),
        Case("Message: two spaces before a later code still take that code", "MECP/0/M01 B01  need help", mapOf(), listOf("M01", "B01")),
        Case("Message: a tab after B01 still decodes a MAYDAY", "MECP/0/B01\u0009help", mapOf(), listOf("B01")),
        Case("Message: a trailing tab after freetext is trimmed on decode", "MECP/1/T05 damaged\u0009", mapOf(), listOf("T05")),
        Case("Message: a trailing space after freetext is trimmed on decode", "MECP/1/T05 damaged ", mapOf(), listOf("T05")),
        Case("Duration: two spaces after R03 still decode a bare number", "MECP/2/R03  45", mapOf("duration" to 45), listOf("R03")),
        Case("Duration: two spaces before R03 still enable the duration", "MECP/2/L01 R03  45", mapOf("duration" to 45), listOf("L01", "R03")),
        Case("Message: U+FEFF is not a code separator", "MECP/0/B01\uFEFFhelp", null, null),
    )

    /** Everything [Mecp.parse] took from [input], in the form the cases use, or null if not MECP. */
    private fun decoded(input: String): Map<String, Any>? {
        val m = Mecp.parse(input) ?: return null
        return buildMap {
            m.time?.let { put("timestamp", "${it.substring(0, 2)}:${it.substring(2)}") }
            m.reference?.let { put("reference", it) }
            m.people?.let { put("pax", it) }
            if (m.hasPosition) put("gps", listOf(m.latitude, m.longitude))
            m.callsign?.let { put("callsign", it) }
            m.language?.let { put("language", it) }
            m.etaMinutes?.let { put("duration", it) }
            m.appDesignator?.let { put("appDesignator", it) }
        }
    }

    @Test
    fun everyCasePasses() {
        val failures = cases.mapNotNull { case ->
            val got = decoded(case.input)
            val codes = Mecp.parse(case.input)?.codes
            when {
                got != case.expected -> "${case.title} (\"${case.input}\"): expected ${case.expected}, got $got"
                codes != case.codes -> "${case.title} (\"${case.input}\"): expected codes ${case.codes}, got $codes"
                else -> null
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun allOfThemAreHere() {
        assertEquals(162, cases.size)
    }
}
