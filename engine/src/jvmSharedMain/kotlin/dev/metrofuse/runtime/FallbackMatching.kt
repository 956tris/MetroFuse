/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * Adapted from MetroFuse ProviderFallbackMatcher.kt at
 * e2cca5bf2278f0345568a48adbfbfbd0046680f6 for the versioned MetroFuse host API.
 */
package dev.metrofuse.runtime

import dev.metrofuse.api.MatchCandidate
import dev.metrofuse.api.Track
import dev.metrofuse.api.TrackMatcher
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

object ProviderFallbackMatcher : TrackMatcher {
    private const val MIN_TITLE_COVERAGE = 0.8
    private const val MIN_ARTIST_COVERAGE = 0.8
    private const val MAX_DURATION_DIFFERENCE_MS = 45_000L
    private const val MAX_DURATION_DIFFERENCE_RATIO = 0.25
    private val versionDescriptor =
        Regex(
            """^(?:""" +
                """(?:feat\.?|ft\.?|featuring|with)\b.*|""" +
                """(?:sped\s*up|speed\s*up|slowed(?:\s*(?:and|&|\+)\s*reverb|\s*down)?|nightcore|tiktok(?:\s*version)?)|""" +
                """explicit|clean(?:\s+version|\s+edit)?|dirty|censored|uncensored|""" +
                """official(?:\s+(?:music\s+)?(?:audio|video|lyric\s+video|visualizer))?|""" +
                """lyrics?|lyric\s+video|visuali[sz]er|hq|hd|4k|""" +
                """(?:(?:19|20)\d{2}\s+(?:[\p{L}\d'\-]+\s+){0,3})?remaster(?:ed)?(?:\s+(?:19|20)\d{2})?(?:\s+version|\s+mix)?|""" +
                """(?:(?:19|20)\d{2}\s+)?(?:mono|stereo)(?:\s+mix|\s+version)?|""" +
                """(?:(?:19|20)\d{2}\s+)?(?:super\s+)?deluxe(?:\s+edition|\s+version)?|""" +
                """(?:(?:19|20)\d{2}\s+)?(?:expanded|anniversary|special|collector'?s|standard|platinum|complete)\s+(?:edition|version)|""" +
                """\d+(?:th|st|nd|rd)\s+anniversary(?:\s+(?:edition|remaster|version))?|""" +
                """bonus\s+track(?:\s+version)?|""" +
                """(?:album|single|original|soundtrack|extended)\s+(?:version|edit)|""" +
                """original\s+mix|(?:(?:19|20)\d{2}\s+)?mix|(?:radio|single|video)\s+edit|""" +
                """taylor'?s\s+version|from\s+the\s+vault|""" +
                """(?:from|music\s+from)\s+(?:the\s+)?["“'].+["”'](?:\s+soundtrack)?|""" +
                """(?:from\s+(?:the\s+)?(?:motion\s+picture|original\s+(?:motion\s+picture\s+)?soundtrack|film|netflix|series|tv\s+series)).*|""" +
                """soundtrack(?:\s+version)?|ost|""" +
                """flac|mp3|m4a|lossless|hi-?res|mqa|web(?:-?dl)?|dolby\s+atmos|apple\s+digital\s+master|""" +
                """(?:320|256|192|128)\s*kbps?|24bit(?:[- ]\d+khz)?|16bit|24-\d+(?:khz)?|16-44(?:\.1)?""" +
                """)$""",
            RegexOption.IGNORE_CASE,
        )
    private val versionDescriptorInline =
        Regex(
            """\b(?:sped\s*up|speed\s*up|slowed(?:\s*(?:and|&|\+)\s*reverb)?|nightcore|tiktok(?:\s*version)?|official(?:\s+(?:music\s+)?(?:audio|video))?|lyrics?|visuali[sz]er|remaster(?:ed)?|radio\s+edit|album|single|original|extended|explicit|clean|deluxe|anniversary|edition|mix|edit|version|acoustic|live|remix|instrumental|karaoke|demo)\b""",
            RegexOption.IGNORE_CASE,
        )
    private val bracketedText = Regex("""\(([^)]*)\)|\[([^]]*)]""")
    private val combiningMarks = Regex("\\p{M}+")
    private val nonAlphaNumeric = Regex("""[^\p{L}\p{N}]+""")
    private val wsRegex = Regex("""\s+""")
    private val featuredCredit = Regex("""\b(?:feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val noiseSuffix =
        Regex(
            """(?:\s*[-–—|]\s*|\s+)(?:official(?:\s+(?:music\s+)?(?:audio|video|lyric\s+video|visualizer))|lyric(?:s)?(?:\s+video)?|visuali[sz]er|(?:(?:19|20)\d{2}\s+(?:[\p{L}\d'\-]+\s+){0,3})?remaster(?:ed)?(?:\s+(?:19|20)\d{2})?(?:\s+version|\s+mix)?|(?:(?:19|20)\d{2}\s+)?(?:super\s+)?deluxe(?:\s+edition)?|(?:expanded|anniversary)\s+(?:edition|version)|(?:album|single|original|soundtrack)\s+(?:version|edit)|original\s+mix|(?:19|20)\d{2}\s+mix|radio\s+edit|taylor'?s\s+version|from\s+the\s+vault|from\s+(?:the\s+)?(?:motion\s+picture|original\s+soundtrack|["“'].+["”']).*)\s*$""",
            RegexOption.IGNORE_CASE,
        )
    private val dashSoundtrackSuffix = Regex("""\s+[-–—]\s+(?!.*\s[-–—]\s).+?:\s+.+$""")
    private val leadingMovementRegex = Regex("""(?i)^(?:i|ii|iii|iv|v|vi|vii|viii|ix|x)\.\s+""")
    private val recordingVersion =
        Regex(
            """\b(live|acoustic|unplugged|remix|bootleg|rework|instrumental|off\s+vocal|backing\s+track|karaoke|cover|demo|mashup|acapella|a\s*cappella|8d|tribute)\b""",
            RegexOption.IGNORE_CASE,
        )
    private val speedVersion = Regex("""\b(sped\s*up|speed\s*up|slowed|nightcore)\b""", RegexOption.IGNORE_CASE)
    private val titleSeparator = Regex("""\s+[-–—|]\s+""")
    private val crossScriptSlashSeparator = Regex("""\s+/\s+""")
    private val latinLetters = Regex("""\p{IsLatin}""")
    private val otherLetters = Regex("""[\p{L}&&[^\p{IsLatin}]]""")
    private val recordingSuffix =
        Regex(
            """\s+[-–—|]\s+.*\b(?:live|acoustic|unplugged|remix|bootleg|rework|instrumental|karaoke|cover|demo|mashup|acapella|a\s*cappella|8d|tribute|sped\s*up|speed\s*up|slowed|nightcore)\b.*$""",
            RegexOption.IGNORE_CASE,
        )
    private val trailingBareVersionRegex =
        Regex(
            """\s+(?:remix|bootleg|rework|instrumental(?:\s+version)?|karaoke(?:\s+version)?|acoustic(?:\s+version)?|unplugged|a\s*cappella|acapella|sped\s+up|speed\s+up|slowed(?:\s+(?:and|&|\+)\s+reverb|\s+reverb|\s+down)?|nightcore|8d(?:\s+audio)?|live\s+(?:at|from|in)\s+.+|demo\s+version|(?:piano|guitar|metal|acoustic)\s+cover)$""",
            RegexOption.IGNORE_CASE,
        )
    private val partNumberRegex = Regex("""\b(?:part|volume|act|chapter)\s+(\d+)\b""")
    private val trailingSequelRegex = Regex("""(?:^|\s)([1-9]|1\d|20)$""")

    private val dollarWordRegex = Regex("""(?<=[\p{L}\p{N}])\$(?=[\p{L}\p{N}])|\$(?=[\p{L}])|(?<=[\p{L}])\$""")
    private val bangInWordRegex = Regex("""(?<=[\p{L}])!(?=[\p{L}])""")
    private val atInWordRegex = Regex("""(?<=[\p{L}])@(?=[\p{L}])""")
    private val acronymDotsRegex = Regex("""(?<![\p{L}\p{N}])([a-z](?:\.[a-z])+)\.?(?![\p{L}\p{N}])""")
    private val apostropheInsideRegex = Regex("""(?<=[\p{L}\p{N}])'(?=[\p{L}\p{N}])|(?<=[\p{L}\p{N}])'|'(?=[\p{L}\p{N}])""")
    private val leadingTheRegex = Regex("""^the\s+""")
    private val compoundNumberRegex =
        Regex("""\b(twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:[-\s]+(one|two|three|four|five|six|seven|eight|nine))?\b""")
    private val artistJunkRegex =
        Regex("""(?i)(?:\s+[-–—]\s+topic|\s+topic|(?:\s+|(?<=[\p{L}]))vevo|\s+official(?:\s+channel)?)$""")
    private val artistSplitRegex =
        Regex("""(?i)\s*(?:,|;|/|&|\+|×|\s+x\s+|\s+and\s+|\s+feat\.?\s+|\s+ft\.?\s+|\s+featuring\s+|\s+with\s+)\s*""")
    private val profanityRules: List<Pair<Regex, String>> = listOf(
        Regex("""\bm[o\*@#]th[e\*@#]rf[\*@#\-_]+c?k(er|ers|a|in|ing)?\b""") to "motherfuck$1",
        Regex("""\bf[\*@#]+c?k(in'?|ing|ed|er|ers|s)?\b""") to "fuck$1",
        Regex("""\bf\*{2,3}\b""") to "fuck",
        Regex("""\bs[h\*][\*@#]{1,2}t(ty|s|tin'?|ting)?\b""") to "shit$1",
        Regex("""\bb[\*@#]{1,2}(?:tc)?h(es|ing|ed)?\b""") to "bitch$1",
        Regex("""\bn\*{3,5}(s|z)?\b""") to "nigga$1",
        Regex("""\bn[i\*][\*@#]{2,4}[ae]?a?(s|z)?\b""") to "nigga$1",
        Regex("""\bp[\*@#]+ssy\b""") to "pussy",
        Regex("""\bd[\*@#]+mn\b""") to "damn",
        Regex("""\bwh[\*@#]+re(s)?\b""") to "whore$1",
        Regex("""\bc[\*@#]+nt(s)?\b""") to "cunt$1",
    )

    internal fun searchQueries(metadata: Track): List<String> {
        val creditedArtist = titleArtistCredit(metadata)
        val rawArtist = creditedArtist?.artist ?: metadata.extras["primaryArtist"]?.takeIf(String::isNotBlank) ?: metadata.artist
        val artist = stripArtistJunk(rawArtist)
        val title = creditedArtist?.title ?: metadata.title
        val cleanTitle = normalizeTitle(title)
        val queries =
            listOfNotNull(
                normalizedIsrc(metadata)?.let { "isrc:$it" },
                listOf(metadata.title, metadata.artist).filter(String::isNotBlank).joinToString(" "),
                listOf(cleanTitle, artist).filter(String::isNotBlank).joinToString(" "),
                metadata.album.takeIf(String::isNotBlank)?.let { album ->
                    listOf(cleanTitle, artist, album).filter(String::isNotBlank).joinToString(" ")
                },
            )
        return queries.filter(String::isNotBlank).distinctBy { it.lowercase(Locale.ROOT) }.take(4)
    }

    override fun selectSafeCandidates(
        metadata: Track,
        candidates: List<MatchCandidate>,
        providerOrder: List<String>,
        maximumCandidates: Int,
    ): List<MatchCandidate> {
        val ranked = rankSafeCandidates(metadata, candidates, providerOrder)
        if (maximumCandidates <= 0) return emptyList()
        return ranked
            .distinctBy { it.provider }
            .take(maximumCandidates.coerceAtMost(512))
            .toList()
    }

    internal fun rankSafeCandidates(
        metadata: Track,
        candidates: List<MatchCandidate>,
        providerOrder: List<String>,
    ): Sequence<MatchCandidate> {
        require(candidates.size <= 4096 && providerOrder.size <= 512) { "Matching input exceeds limits" }
        val providerRank = providerOrder.withIndex().associate { it.value to it.index }
        return candidates
            .asSequence()
            .distinctBy { it.provider to it.track.id }
            .mapNotNull { candidate -> confidence(metadata, candidate.track)?.let { candidate to it } }
            .sortedWith(
                compareByDescending<Pair<MatchCandidate, Int>> { it.second }.thenBy {
                    providerRank[it.first.provider]
                        ?: Int.MAX_VALUE
                },
            ).map { it.first }
    }

    private fun confidence(
        metadata: Track,
        candidate: Track,
    ): Int? {
        val wantedIsrc = normalizedIsrc(metadata)
        val candidateIsrc = normalizedIsrc(candidate)
        if (wantedIsrc != null && candidateIsrc != null) {
            if (wantedIsrc != candidateIsrc) return null
            return 1000 + durationScore(metadata, candidate)
        }
        val titleCredit = titleArtistCredit(metadata)
        val wantedTitleRaw = titleCredit?.title ?: metadata.title
        val wantedTitles = titleVariants(wantedTitleRaw)
        val candidateTitles = titleVariants(candidate.title)
        if (wantedTitles.isEmpty() || candidateTitles.isEmpty()) return null

        val wantedPartNumbers = extractPartNumbers(wantedTitles)
        val candidatePartNumbers = extractPartNumbers(candidateTitles)
        if (hasPartNumberConflict(wantedPartNumbers, candidatePartNumbers)) return null

        val versionedSource = speedVersion.containsMatchIn(metadata.title)
        val wantedVersions = versions(metadata.title)
        val candidateVersions = versions(candidate.title)
        if (wantedVersions != candidateVersions) return null
        if (!versionedSource && speedVersion.containsMatchIn(candidate.title)) return null

        val titleMatch = evaluateTitleMatch(wantedTitles, candidateTitles)
        if (titleMatch.quality <= 0) return null

        val wantedFeats = extractFeaturedArtists(wantedTitleRaw)
        val candFeats = extractFeaturedArtists(candidate.title)
        val effectiveWantedArtist = titleCredit?.artist ?: metadata.artist
        val artistMatches =
            evaluateArtistMatch(
                wantedArtistRaw = effectiveWantedArtist,
                wantedExtra = wantedFeats,
                candidateArtistRaw = candidate.artist,
                candidateExtra = candFeats,
            )
        if ((effectiveWantedArtist.isNotBlank() || titleCredit != null) && !artistMatches) return null
        if (!(titleMatch.isStrong || (titleMatch.tokenMatched && artistMatches))) return null

        if (metadata.duration > 0 && candidate.duration > 0 && !versionedSource) {
            val difference = abs(metadata.duration - candidate.duration)
            val ratio = difference.toDouble() / metadata.duration.coerceAtLeast(1L)
            val isRemix = "remix" in wantedVersions && "remix" in candidateVersions
            val maxMs = if (isRemix) 60_000L else MAX_DURATION_DIFFERENCE_MS
            val maxRatio = if (isRemix) 0.35 else MAX_DURATION_DIFFERENCE_RATIO
            if (difference > maxMs || (difference > 12_000 && ratio > maxRatio)) return null
        }

        val radioBonus = if (isRadioEdit(metadata.title) && isRadioEdit(candidate.title)) 15 else 0
        val base =
            when {
                titleMatch.exact && artistMatches -> 400
                titleMatch.exact -> 350
                titleMatch.contained && artistMatches -> 300
                titleMatch.contained -> 250
                else -> 200
            }
        val albumScore = if (metadata.album.isNotBlank() && normalize(metadata.album) == normalize(candidate.album)) 10 else 0
        val speedScore = if (versionedSource && !speedVersion.containsMatchIn(candidate.title)) -80 else 0
        return base + durationScore(metadata, candidate) + albumScore + speedScore + radioBonus
    }

    private data class TitleMatchOutcome(
        val exact: Boolean = false,
        val fuzzy: Boolean = false,
        val contained: Boolean = false,
        val tokenMatched: Boolean = false,
    ) {
        val isStrong: Boolean get() = exact || fuzzy
        val quality: Int get() = when {
            exact -> 3
            fuzzy || contained -> 2
            tokenMatched -> 1
            else -> 0
        }
    }

    private fun evaluateTitleMatch(
        wantedTitles: Set<String>,
        candidateTitles: Set<String>,
    ): TitleMatchOutcome {
        var exact = false
        var fuzzy = false
        var contained = false
        var tokenMatched = false

        for (wanted in wantedTitles) {
            val cw = wanted.replace(" ", "")
            val wantedTokens = wanted.tokensList()
            for (candidate in candidateTitles) {
                val cc = candidate.replace(" ", "")
                if (wanted == candidate || (cw.isNotEmpty() && cw == cc) || wordsEquivalentPair(wantedTokens, candidate.tokensList())) {
                    exact = true
                    break
                }
                if (isFuzzyEquivalent(cw, cc)) {
                    fuzzy = true
                }
                if (wanted.length >= 4 && candidate.length >= 4) {
                    val shorter = minOf(wanted.length, candidate.length)
                    val longer = maxOf(wanted.length, candidate.length)
                    if ((" $wanted ".contains(" $candidate ") || " $candidate ".contains(" $wanted ")) &&
                        shorter * 100 >= longer * 45
                    ) {
                        contained = true
                    }
                }
                val candidateTokens = candidate.tokensList()
                if (wantedTokens.isNotEmpty() && candidateTokens.isNotEmpty()) {
                    val cwMatches = candidateTokens.count { ct -> wantedTokens.any { wt -> tokensMatch(ct, wt) } }
                    val wcMatches = wantedTokens.count { wt -> candidateTokens.any { ct -> tokensMatch(wt, ct) } }
                    if (cwMatches.toDouble() / candidateTokens.size >= MIN_TITLE_COVERAGE &&
                        wcMatches.toDouble() / wantedTokens.size >= MIN_TITLE_COVERAGE
                    ) {
                        tokenMatched = true
                    }
                }
            }
            if (exact) break
        }
        return TitleMatchOutcome(exact = exact, fuzzy = fuzzy, contained = contained, tokenMatched = tokenMatched)
    }

    private fun evaluateArtistMatch(
        wantedArtistRaw: String,
        wantedExtra: List<String>,
        candidateArtistRaw: String,
        candidateExtra: List<String>,
    ): Boolean {
        val wCredited = expandArtistForms(if (wantedArtistRaw.isNotBlank()) listOf(wantedArtistRaw) + splitArtists(wantedArtistRaw) else emptyList())
        val cCredited = expandArtistForms(if (candidateArtistRaw.isNotBlank()) listOf(candidateArtistRaw) + splitArtists(candidateArtistRaw) else emptyList())

        if (wCredited.isEmpty() && wantedExtra.isEmpty()) return true
        // Explicit rule required by host matching contract: blank candidate artist cannot satisfy a credited source artist.
        if (cCredited.isEmpty()) return false

        if (wCredited.isNotEmpty() && matchArtistFormLists(wCredited, cCredited)) return true

        // Allow main-artist cross-credit when one side lists feat. inside the title and credited overlaps with extras
        val wAll = (wCredited + expandArtistForms(wantedExtra)).distinct()
        val cAll = (cCredited + expandArtistForms(candidateExtra)).distinct()
        if (wCredited.isNotEmpty() && cCredited.isNotEmpty()) {
            // Check whether candidate's credited artist matches one of wanted's credited+feat OR vice-versa (e.g. Mark Ronson feat. Bruno Mars vs Mark Ronson)
            val primaryOverlaps = cCredited.any { ca -> wAll.any { wa -> artistFormsMatch(wa, ca) } } &&
                wCredited.any { wa -> cAll.any { ca -> artistFormsMatch(wa, ca) } }
            if (primaryOverlaps) return true

            // Cross-script compatibility (e.g. BTS <-> 방탄소년단, Kenshi Yonezu <-> 米津玄師)
            if (differentScripts(wCredited.joinToString(" "), cCredited.joinToString(" "))) return true
            return false
        }
        return matchArtistFormLists(wAll, cAll)
    }

    private fun expandArtistForms(rawPieces: List<String>): List<String> {
        val out = linkedSetOf<String>()
        for (piece in rawPieces) {
            val cleaned = stripArtistJunk(piece)
            val norm = normalizeArtist(cleaned)
            if (norm.isBlank()) continue
            out += norm
            val noThe = leadingTheRegex.replace(norm, "").trim()
            if (noThe.isNotBlank()) out += noThe
            if (containsCyrillic(norm)) {
                val tr = normalizeArtist(transliterateCyrillic(norm))
                if (tr.isNotBlank()) {
                    out += tr
                    val trNoThe = leadingTheRegex.replace(tr, "").trim()
                    if (trNoThe.isNotBlank()) out += trNoThe
                }
            }
        }
        return out.toList()
    }

    private fun matchArtistFormLists(wanted: List<String>, candidate: List<String>): Boolean =
        wanted.any { wa -> candidate.any { ca -> artistFormsMatch(wa, ca) } }

    private fun artistFormsMatch(wanted: String, candidate: String): Boolean {
        if (wanted == candidate) return true
        val cw = wanted.replace(" ", "")
        val cc = candidate.replace(" ", "")
        if (cw.isNotEmpty() && cw == cc) return true
        val wTokens = wanted.tokensList()
        val cTokens = candidate.tokensList()
        if (wordsEquivalentPair(wTokens, cTokens)) return true
        if (isFuzzyEquivalent(cw, cc)) return true
        if (wTokens.isEmpty() || cTokens.isEmpty()) return false
        val wSet = wTokens.toSet()
        val cSet = cTokens.toSet()
        val cov = cSet.count { ct -> wSet.any { wt -> tokensMatch(ct, wt) } }.toDouble() / cSet.size
        val rev = wSet.count { wt -> cSet.any { ct -> tokensMatch(wt, ct) } }.toDouble() / wSet.size
        return cov >= MIN_ARTIST_COVERAGE || rev >= MIN_ARTIST_COVERAGE
    }

    private data class ArtistCredit(
        val artist: String,
        val title: String,
    )

    private fun titleArtistCredit(track: Track): ArtistCredit? {
        // A dash inside a version or featured-artist label is not an artist/title separator.
        val unbracketed = bracketedText.replace(track.title) { " ".repeat(it.value.length) }
        val separator = titleSeparator.find(unbracketed) ?: return null
        if (!speedVersion.containsMatchIn(track.title) && !noiseSuffix.containsMatchIn(track.title) &&
            bracketedText.findAll(track.title).none {
                val inner = it.groupValues.drop(1).firstOrNull(String::isNotBlank).orEmpty()
                versionDescriptor.matches(inner.trim()) || versionDescriptorInline.containsMatchIn(inner)
            }
        ) {
            return null
        }
        val title = track.title.substring(separator.range.last + 1).trim()
        if (versionDescriptorInline.replace(title, " ").none(Char::isLetter)) return null
        val artist =
            track.title
                .substring(0, separator.range.first)
                .trim()
                .takeIf(String::isNotBlank) ?: return null
        return ArtistCredit(artist, title)
    }

    private fun titleVariants(value: String): Set<String> {
        val variants = linkedSetOf<String>()
        fun addNormalizedWithScripts(rawNorm: String) {
            if (rawNorm.isBlank()) return
            variants += rawNorm
            if (containsCyrillic(rawNorm)) {
                val tr = normalize(transliterateCyrillic(rawNorm))
                if (tr.isNotBlank()) variants += tr
            }
        }

        val normalizedPrimary = normalizeTitle(value)
        addNormalizedWithScripts(normalizedPrimary)

        val parts = titleSeparator.split(value)
        if (parts.size == 2 && differentScripts(parts[0], parts[1])) {
            parts.forEach { addNormalizedWithScripts(normalizeTitle(it)) }
        }
        val slashParts = crossScriptSlashSeparator.split(value)
        if (slashParts.size == 2 && differentScripts(slashParts[0], slashParts[1])) {
            slashParts.forEach { addNormalizedWithScripts(normalizeTitle(it)) }
        }

        // Strip leading Roman-numeral movement prefix like "IV. Sweatpants" -> "Sweatpants"
        val withoutMovement = leadingMovementRegex.replace(value.trim(), "").trim()
        if (withoutMovement != value.trim() && withoutMovement.isNotBlank()) {
            addNormalizedWithScripts(normalizeTitle(withoutMovement))
        }

        // Strip trailing Soundtrack dash suffix like " - Spider-Man: Into the Spider-Verse"
        val strippedSoundtrackDash = dashSoundtrackSuffix.replace(value, "").trim()
        if (strippedSoundtrackDash != value) {
            addNormalizedWithScripts(normalizeTitle(strippedSoundtrackDash))
        }

        // Strip non-Bucket-A / non-Bucket-B / non-part-number parenthetical subtitles
        var hasExtraParens = false
        val strippedAllMeaningfulParens =
            bracketedText.replace(value) { match ->
                val text = match.groupValues.drop(1).firstOrNull(String::isNotBlank).orEmpty().trim()
                val textNorm = normalize(text)
                val isBucketA = versionDescriptor.matches(text) || featuredCredit.matches(text)
                val isBucketB = recordingVersion.containsMatchIn(text) || speedVersion.containsMatchIn(text)
                val isPartNum = partNumberRegex.containsMatchIn(textNorm) || textNorm in setOf("1", "2", "3", "4", "5")
                if (!isBucketA && !isBucketB && !isPartNum && text.isNotBlank()) {
                    hasExtraParens = true
                    if (differentScripts(value.replaceRange(match.range, " "), text)) {
                        addNormalizedWithScripts(normalizeTitle(text))
                    }
                    " "
                } else {
                    match.value
                }
            }
        if (hasExtraParens) {
            addNormalizedWithScripts(normalizeTitle(strippedAllMeaningfulParens))
        }

        // Note Cyrillic in original value so dual-script or Cyrillic-only titles also yield transliterated normalized variant
        if (containsCyrillic(value)) {
            val translitWhole = normalizeTitle(transliterateCyrillic(value))
            if (translitWhole.isNotBlank()) variants += translitWhole
        }

        return variants.filterTo(linkedSetOf(), String::isNotBlank)
    }

    private fun extractPartNumbers(normalizedTitles: Set<String>): Set<String> {
        val out = linkedSetOf<String>()
        for (title in normalizedTitles) {
            partNumberRegex.findAll(title).forEach { m -> out += m.groupValues[1] }
            trailingSequelRegex.find(title)?.let { m ->
                if (title.contains(' ')) {
                    out += "seq:${m.groupValues[1]}"
                }
            }
        }
        return out
    }

    private fun hasPartNumberConflict(expected: Set<String>, actual: Set<String>): Boolean {
        if (expected == actual) return false
        return (expected.isNotEmpty() || actual.isNotEmpty()) && expected.intersect(actual).isEmpty()
    }

    private fun differentScripts(
        first: String,
        second: String,
    ): Boolean {
        fun latin(value: String) = latinLetters.containsMatchIn(value) && !otherLetters.containsMatchIn(value)
        fun other(value: String) = otherLetters.containsMatchIn(value) && !latinLetters.containsMatchIn(value)
        return (latin(first) && other(second)) || (other(first) && latin(second))
    }

    private fun normalizedIsrc(track: Track): String? =
        track.extras["isrc"]
            ?.let { MetadataMapping.normalizeIsrc(it) }
            ?.takeIf { it.matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")) }

    private fun versions(title: String): Set<String> {
        val descriptors =
            bracketedText.findAll(title).map { it.value }.toList() +
                listOfNotNull(recordingSuffix.find(title)?.value) +
                listOfNotNull(trailingBareVersionRegex.find(title)?.value)
        val out = linkedSetOf<String>()
        for (text in descriptors) {
            val norm = normalize(text)
            val isMtvUnplugged = "mtv unplugged" in norm
            for (match in recordingVersion.findAll(norm)) {
                val raw = match.value.lowercase(Locale.ROOT)
                val token =
                    when {
                        raw == "unplugged" && isMtvUnplugged -> "live"
                        raw == "unplugged" -> "acoustic"
                        raw == "bootleg" || raw == "rework" -> "remix"
                        raw == "off vocal" || raw == "backing track" -> "instrumental"
                        raw == "a cappella" || raw == "acappella" -> "acapella"
                        else -> normalize(raw)
                    }
                if (token.isNotBlank()) out += token
            }
            if (isMtvUnplugged) out += "live"
        }
        return out
    }

    private fun isRadioEdit(title: String): Boolean =
        Regex("""\bradio\s+edit\b""", RegexOption.IGNORE_CASE).containsMatchIn(title)

    private fun durationScore(
        metadata: Track,
        candidate: Track,
    ): Int =
        if (metadata.duration > 0 && candidate.duration > 0) {
            30 - (abs(metadata.duration - candidate.duration) / 1000).coerceAtMost(30).toInt()
        } else {
            0
        }

    private fun extractFeaturedArtists(title: String): List<String> {
        val out = mutableListOf<String>()
        featuredCredit.find(title)?.let { m ->
            val raw = m.value.replaceFirst(Regex("""(?i)^(?:feat\.?|ft\.?|featuring)\s+"""), "")
            out += splitArtists(raw)
        }
        for (match in bracketedText.findAll(title)) {
            val inner = match.groupValues.drop(1).firstOrNull(String::isNotBlank).orEmpty().trim()
            if (featuredCredit.matches(inner)) {
                val raw = inner.replaceFirst(Regex("""(?i)^(?:feat\.?|ft\.?|featuring)\s+"""), "")
                out += splitArtists(raw)
            }
        }
        return out
    }

    private fun stripArtistJunk(artist: String): String =
        artistJunkRegex.replace(artist.trim(), "").trim()

    private fun splitArtists(raw: String): List<String> =
        artistSplitRegex.split(raw).map { it.trim() }.filter { it.isNotBlank() }

    private fun normalizeArtist(value: String): String =
        normalize(stripArtistJunk(value))
            .replace(Regex("""\b(?:feat|ft|featuring|and)\b"""), " ")
            .replace(wsRegex, " ")
            .trim()

    private fun normalizeTitle(value: String): String {
        val withoutDescriptors =
            bracketedText.replace(value) { match ->
                val contents =
                    match.groupValues
                        .drop(1)
                        .firstOrNull { it.isNotBlank() }
                        .orEmpty()
                        .trim()
                if (versionDescriptor.matches(contents) || versionDescriptorInline.containsMatchIn(contents) ||
                    recordingVersion.containsMatchIn(contents) ||
                    featuredCredit.containsMatchIn(contents)
                ) {
                    " "
                } else {
                    match.value
                }
            }
        val stripped =
            trailingBareVersionRegex.replace(
                featuredCredit.replace(
                    recordingSuffix.replace(
                        noiseSuffix.replace(withoutDescriptors, " "),
                        " ",
                    ),
                    " ",
                ),
                " ",
            )
        return normalize(stripped)
    }

    private fun normalize(value: String): String {
        if (value.isBlank()) return ""
        var s =
            Normalizer
                .normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
                .let { combiningMarks.replace(it, "") }
        s =
            s
                .replace("ø", "o")
                .replace("ł", "l")
                .replace("đ", "d")
                .replace("ß", "ss")
                .replace("æ", "ae")
                .replace("œ", "oe")
                .replace("þ", "th")
                .replace("ð", "d")
                .replace("ı", "i")
                .replace("ħ", "h")
                .replace("ŋ", "ng")
                .replace("ĳ", "ij")
                .replace('’', '\'')
                .replace('‘', '\'')
                .replace('`', '\'')
                .replace('´', '\'')
                .replace('ʼ', '\'')
                .replace('–', '-')
                .replace('—', '-')
                .replace('―', '-')
                .replace('−', '-')
                .replace("€", "e")
                .replace("£", "l")
                .replace("¥", "y")
                .replace("∑", "e")
        s = dollarWordRegex.replace(s, "s")
        s = bangInWordRegex.replace(s, "i")
        s = atInWordRegex.replace(s, "a")
        s = acronymDotsRegex.replace(s) { m -> m.groupValues[1].replace(".", "") }

        for ((pattern, replacement) in profanityRules) {
            s = pattern.replace(s, replacement)
        }

        // Normalize n' / 'n' / & / + / × between words to "and"
        s = Regex("""(?<=[\p{L}\p{N}])\s*(?:'n'|'n|&|\+|×)\s*(?=[\p{L}\p{N}])""").replace(s, " and ")
        s = Regex("""\s+(?:n'|'n'|'n|&|\+|×)\s+""").replace(s, " and ")

        // Collapse contractions & possessives ("don't" -> "dont", "taylor's" -> "taylors")
        s = apostropheInsideRegex.replace(s, "")

        // Fold compound English tens ("twenty one" -> "21", "matchbox twenty" -> "matchbox 20")
        s = compoundNumberRegex.replace(s) { m ->
            val tens = tensWordValue(m.groupValues[1]) ?: 0
            val ones = onesWordValue(m.groupValues[2]) ?: 0
            (tens + ones).toString()
        }

        // Common abbreviations & Roman numerals
        s = Regex("""\bpt\.?\b""").replace(s, "part")
        s = Regex("""\bvol\.?\b""").replace(s, "volume")
        s = Regex("""\bvs\.?\b""").replace(s, "versus")
        s = Regex("""\bno\.?(?=\s*\d)""").replace(s, "number")
        s = Regex("""\b(part|volume|act|chapter)\s+(i|ii|iii|iv|v|vi|vii|viii|ix|x)\b""").replace(s) { m ->
            val num = romanToArabic(m.groupValues[2]) ?: m.groupValues[2]
            "${m.groupValues[1]} $num"
        }
        s = Regex("""\s+(ii|iii|iv|vi|vii|viii|ix)$""").replace(s) { m ->
            " ${romanToArabic(m.groupValues[1]) ?: m.groupValues[1]}"
        }

        return nonAlphaNumeric
            .replace(s, " ")
            .trim()
            .replace(wsRegex, " ")
    }

    private fun romanToArabic(roman: String): String? =
        when (roman.lowercase(Locale.ROOT)) {
            "i" -> "1"
            "ii" -> "2"
            "iii" -> "3"
            "iv" -> "4"
            "v" -> "5"
            "vi" -> "6"
            "vii" -> "7"
            "viii" -> "8"
            "ix" -> "9"
            "x" -> "10"
            else -> null
        }

    private fun tensWordValue(word: String): Int? =
        when (word) {
            "twenty" -> 20
            "thirty" -> 30
            "forty" -> 40
            "fifty" -> 50
            "sixty" -> 60
            "seventy" -> 70
            "eighty" -> 80
            "ninety" -> 90
            else -> null
        }

    private fun onesWordValue(word: String): Int? =
        when (word) {
            "one" -> 1
            "two" -> 2
            "three" -> 3
            "four" -> 4
            "five" -> 5
            "six" -> 6
            "seven" -> 7
            "eight" -> 8
            "nine" -> 9
            else -> null
        }

    private fun wordsEquivalentPair(a: List<String>, b: List<String>): Boolean {
        if (a.size != b.size || a.isEmpty()) return false
        for (i in a.indices) {
            val ta = a[i]
            val tb = b[i]
            val isInteriorNAnd =
                i in 1 until a.lastIndex &&
                    ((ta == "n" && tb == "and") || (ta == "and" && tb == "n"))
            if (!isInteriorNAnd && !tokensMatch(ta, tb)) return false
        }
        return true
    }

    private fun tokensMatch(a: String, b: String): Boolean {
        if (a == b) return true
        if ((a.length >= 5 && a.endsWith("in") && "${a}g" == b) ||
            (b.length >= 5 && b.endsWith("in") && "${b}g" == a)
        ) {
            return true
        }
        return isFuzzyEquivalent(a, b)
    }

    private fun isFuzzyEquivalent(a: String, b: String): Boolean {
        if (a == b) return true
        val minLen = minOf(a.length, b.length)
        val maxLen = maxOf(a.length, b.length)
        if (minLen < 5 || maxLen - minLen > 2) return false
        if (a.filter(Char::isDigit) != b.filter(Char::isDigit)) return false
        val maxDist = if (minLen >= 9) 2 else 1
        val dist = levenshtein(a, b, maxDist + 1)
        if (dist > maxDist) return false
        return if (minLen >= 9) {
            (maxLen - dist) * 100 >= maxLen * 85
        } else {
            true
        }
    }

    private fun levenshtein(a: String, b: String, cap: Int): Int {
        if (abs(a.length - b.length) >= cap) return cap
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            var rowMin = curr[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
                if (curr[j] < rowMin) rowMin = curr[j]
            }
            if (rowMin >= cap) return cap
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    private fun containsCyrillic(text: String): Boolean =
        text.any { it in '\u0400'..'\u04FF' }

    private fun transliterateCyrillic(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text.lowercase(Locale.ROOT)) {
            when (ch) {
                'а' -> sb.append('a')
                'б' -> sb.append('b')
                'в' -> sb.append('v')
                'г' -> sb.append('g')
                'д' -> sb.append('d')
                'е', 'ё', 'э' -> sb.append('e')
                'ж' -> sb.append("zh")
                'з' -> sb.append('z')
                'и', 'й', 'ы' -> sb.append('i')
                'к' -> sb.append('k')
                'л' -> sb.append('l')
                'м' -> sb.append('m')
                'н' -> sb.append('n')
                'о' -> sb.append('o')
                'п' -> sb.append('p')
                'р' -> sb.append('r')
                'с' -> sb.append('s')
                'т' -> sb.append('t')
                'у' -> sb.append('u')
                'ф' -> sb.append('f')
                'х' -> sb.append("kh")
                'ц' -> sb.append("ts")
                'ч' -> sb.append("ch")
                'ш' -> sb.append("sh")
                'щ' -> sb.append("shch")
                'ъ', 'ь' -> Unit
                'ю' -> sb.append("yu")
                'я' -> sb.append("ya")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun String.tokensList(): List<String> = split(' ').filter { it.isNotBlank() }
}
