package dev.metrofuse.runtime

import dev.metrofuse.api.MatchCandidate
import dev.metrofuse.api.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProviderFallbackMatcher200Test {
    private data class MatchCase(
        val id: Int,
        val category: String,
        val sourceArtist: String,
        val sourceTitle: String,
        val sourceDurationMs: Long,
        val candArtist: String,
        val candTitle: String,
        val candDurationMs: Long = sourceDurationMs,
    )

    private val cases: List<MatchCase> = build200Cases()

    @Test
    fun all200MainstreamAndNicheTracksMatchSafelyAndRejectDistractors() {
        assertEquals(200, cases.size, "Suite must contain exactly 200 distinct tracks")
        assertEquals(200, cases.map { it.id }.distinct().size, "Case IDs must be unique")

        val failures = mutableListOf<String>()
        for (tc in cases) {
            val target = Track("src-${tc.id}", tc.sourceTitle, tc.sourceArtist, "Album ${tc.id}", tc.sourceDurationMs)
            val wrongTitle =
                MatchCandidate(
                    "p1",
                    Track("wrong-title-${tc.id}", "Completely Unrelated Song XYZ", tc.candArtist.ifBlank { tc.sourceArtist }, "", tc.sourceDurationMs),
                )
            val wrongArtist =
                MatchCandidate(
                    "p2",
                    Track("wrong-artist-${tc.id}", tc.candTitle, "ZZZ Wrong Tributary Band", "", tc.sourceDurationMs),
                )
            val wrongVariant =
                MatchCandidate(
                    "p3",
                    Track("wrong-var-${tc.id}", "${tc.sourceTitle} (Karaoke Version)", tc.candArtist, "", tc.sourceDurationMs),
                )
            val correct =
                MatchCandidate(
                    "p4",
                    Track("match-${tc.id}", tc.candTitle, tc.candArtist, "Album ${tc.id}", tc.candDurationMs),
                )
            val selected =
                ProviderFallbackMatcher.selectSafeCandidates(
                    target,
                    listOf(wrongTitle, wrongArtist, wrongVariant, correct),
                    listOf("p1", "p2", "p3", "p4"),
                    maximumCandidates = 4,
                )
            if (selected.map { it.track.id } != listOf(correct.track.id)) {
                failures += "#${tc.id} [${tc.category}] '${tc.sourceArtist} - ${tc.sourceTitle}' vs '${tc.candArtist} - ${tc.candTitle}' -> selected=${selected.map { it.track.id }}"
            }
        }
        assertTrue(failures.isEmpty(), "Matching failures (${failures.size}):\n${failures.joinToString("\n")}")
    }

    @Test
    fun rejectsMismatchedTracksVariantsBlankArtistsAndSequels() {
        val negativePairs = listOf(
            // Wrong songs & wrong artists
            Track("n1", "Utopia", "Goldfrapp", "", 258_000) to Track("c1", "Lovely Head", "Goldfrapp", "", 229_000),
            Track("n2", "Utopia", "Goldfrapp", "", 258_000) to Track("c2", "Utopia", "NTO", "", 258_000),
            Track("n3", "Cruel Summer", "Taylor Swift", "", 178_000) to Track("c3", "Cruel Summer", "Bananarama", "", 178_000),
            Track("n4", "Blinding Lights", "The Weeknd", "", 200_000) to Track("c4", "Blinding Lights", "", "", 200_000),
            // Conflicting recording / speed / vocal variants
            Track("n5", "Smells Like Teen Spirit", "Nirvana", "", 301_000) to Track("c5", "Smells Like Teen Spirit (Karaoke Version)", "Nirvana", "", 301_000),
            Track("n6", "FE!N", "Travis Scott", "", 191_000) to Track("c6", "FE!N (Instrumental)", "Travis Scott", "", 191_000),
            Track("n7", "Kill Bill", "SZA", "", 153_000) to Track("c7", "Kill Bill (Sped Up)", "SZA", "", 130_000),
            Track("n8", "Glimpse of Us", "Joji", "", 233_000) to Track("c8", "Glimpse of Us (Slowed + Reverb)", "Joji", "", 240_000),
            Track("n9", "Bring Me to Life", "Evanescence", "", 235_000) to Track("c9", "Bring Me to Life (Nightcore)", "Evanescence", "", 210_000),
            Track("n10", "Around the World", "Daft Punk", "", 429_000) to Track("c10", "Around the World (Acapella)", "Daft Punk", "", 429_000),
            Track("n11", "The Less I Know The Better", "Tame Impala", "", 216_000) to Track("c11", "The Less I Know The Better (8D Audio)", "Tame Impala", "", 216_000),
            Track("n12", "Enter Sandman", "Metallica", "", 331_000) to Track("c12", "Enter Sandman (Tribute)", "Metallica", "", 331_000),
            Track("n13", "Hello", "Adele", "", 295_000) to Track("c13", "Hello (Cover)", "Adele", "", 295_000),
            Track("n14", "Levitating", "Dua Lipa", "", 203_000) to Track("c14", "Levitating (Remix)", "Dua Lipa", "", 203_000),
            Track("n15", "Layla", "Eric Clapton", "", 289_000) to Track("c15", "Layla (Acoustic)", "Eric Clapton", "", 289_000),
            Track("n16", "Hotel California", "Eagles", "", 390_000) to Track("c16", "Hotel California (Live)", "Eagles", "", 390_000),
            Track("n17", "In the End", "Linkin Park", "", 216_000) to Track("c17", "In the End (Demo)", "Linkin Park", "", 216_000),
            // Requesting remix must not accept studio version
            Track("n18", "Levitating (Remix)", "Dua Lipa", "", 245_000) to Track("c18", "Levitating", "Dua Lipa", "", 245_000),
            // Short word & numeric guards
            Track("n19", "One", "U2", "", 276_000) to Track("c19", "Two", "U2", "", 276_000),
            Track("n20", "Bad", "Michael Jackson", "", 247_000) to Track("c20", "Sad", "Michael Jackson", "", 247_000),
            Track("n21", "Run", "Foo Fighters", "", 320_000) to Track("c21", "Sun", "Foo Fighters", "", 320_000),
            Track("n22", "The Night We Met", "Lord Huron", "", 208_000) to Track("c22", "The Sky Above", "Lord Huron", "", 208_000),
            // Sequel / installment number guards
            Track("n23", "The Unforgiven", "Metallica", "", 387_000) to Track("c23", "The Unforgiven II", "Metallica", "", 396_000),
            Track("n24", "505", "Arctic Monkeys", "", 253_000) to Track("c24", "506", "Arctic Monkeys", "", 253_000),
            Track("n25", "The Heart Part 4", "Kendrick Lamar", "", 288_000) to Track("c25", "The Heart Part 5", "Kendrick Lamar", "", 332_000),
            // Duration mismatch (>45s / >25%)
            Track("n26", "Bohemian Rhapsody", "Queen", "", 354_000) to Track("c26", "Bohemian Rhapsody", "Queen", "", 95_000),
            // Guest-feat overlap cannot mask conflicting primary artists
            Track("n27", "Uptown Funk", "Mark Ronson feat. Bruno Mars", "", 269_000) to Track("c27", "Uptown Funk (feat. Bruno Mars)", "ZZZ Wrong Tributary Band", "", 269_000),
        )

        for ((target, badCand) in negativePairs) {
            val result =
                ProviderFallbackMatcher.selectSafeCandidates(
                    target,
                    listOf(MatchCandidate("bad", badCand)),
                    listOf("bad"),
                )
            assertTrue(result.isEmpty(), "Expected empty result for '${target.artist} - ${target.title}' vs '${badCand.artist} - ${badCand.title}', got ${result.map { it.track.id }}")
        }
    }

    private fun build200Cases(): List<MatchCase> {
        val list = mutableListOf<MatchCase>()
        var nextId = 1
        fun add(
            cat: String,
            sArtist: String,
            sTitle: String,
            sDurSec: Long,
            cArtist: String = sArtist,
            cTitle: String = sTitle,
            cDurSec: Long = sDurSec,
        ) {
            list += MatchCase(nextId++, cat, sArtist, sTitle, sDurSec * 1000L, cArtist, cTitle, cDurSec * 1000L)
        }

        // === Group 1: Mainstream Pop, R&B, Rock, Edition & Remaster Noise (1..35) ===
        add("Mainstream-Noise", "Goldfrapp", "Utopia", 258, "Goldfrapp", "Utopia (Genetically Modified) [Remastered]", 258)
        add("Mainstream-Noise", "The Weeknd", "Blinding Lights", 200, "Weeknd", "Blinding Lights (Explicit)", 202)
        add("Mainstream-Noise", "The Beatles", "Come Together (2019 Mix)", 259, "Beatles", "Come Together (Remastered 2009)", 260)
        add("Mainstream-Noise", "Taylor Swift", "All Too Well (10 Minute Version) (Taylor's Version) (From The Vault)", 613, "Taylor Swift", "All Too Well (10 Minute Version)", 613)
        add("Mainstream-Noise", "Fleetwood Mac", "Dreams (2004 Remaster)", 257, "Fleetwood Mac", "Dreams", 254)
        add("Mainstream-Noise", "Nirvana", "Smells Like Teen Spirit (Remastered 2021)", 301, "Nirvana", "Smells Like Teen Spirit (Album Version)", 301)
        add("Mainstream-Noise", "Dua Lipa", "Levitating (feat. DaBaby)", 203, "Dua Lipa, DaBaby", "Levitating", 203)
        add("Mainstream-Noise", "Post Malone & Swae Lee", "Sunflower - Spider-Man: Into the Spider-Verse", 158, "Post Malone", "Sunflower", 158)
        add("Mainstream-Noise", "Lady Gaga & Bradley Cooper", "Shallow", 215, "Lady Gaga", "Shallow (Radio Edit)", 216)
        add("Mainstream-Noise", "Billie Eilish", "bad guy", 194, "Billie Eilish", "bad guy [Official Audio]", 194)
        add("Mainstream-Noise", "Olivia Rodrigo", "drivers license (Explicit)", 242, "Olivia Rodrigo", "drivers license", 242)
        add("Mainstream-Noise", "Harry Styles", "As It Was (Single Version)", 167, "Harry Styles", "As It Was", 167)
        add("Mainstream-Noise", "SZA", "Kill Bill (Clean)", 153, "SZA", "Kill Bill (Explicit)", 154)
        add("Mainstream-Noise", "Sabrina Carpenter", "Espresso", 175, "Sabrina Carpenter", "Espresso (Clean)", 175)
        add("Mainstream-Noise", "Chappell Roan", "Good Luck, Babe!", 218, "Chappell Roan", "Good Luck Babe", 218)
        add("Mainstream-Noise", "Charli xcx", "360", 133, "Charli XCX", "360 [Explicit]", 133)
        add("Mainstream-Noise", "Arctic Monkeys", "Do I Wanna Know? (Album Version)", 272, "Arctic Monkeys", "Do I Wanna Know", 272)
        add("Mainstream-Noise", "Tame Impala", "The Less I Know The Better", 216, "Tame Impala", "The Less I Know the Better (Explicit)", 216)
        add("Mainstream-Noise", "The Strokes", "Reptilia", 219, "Strokes", "Reptilia (Album Version)", 220)
        add("Mainstream-Noise", "Radiohead", "Creep (Explicit)", 238, "Radiohead", "Creep (Clean)", 238)
        add("Mainstream-Noise", "Pink Floyd", "Time - 2011 Remastered Version", 413, "Pink Floyd", "Time (2023 Remaster)", 413)
        add("Mainstream-Noise", "Queen", "Bohemian Rhapsody (Remastered 2011)", 354, "Queen", "Bohemian Rhapsody (Dolby Atmos)", 355)
        add("Mainstream-Noise", "Michael Jackson", "Billie Jean (Single Version)", 294, "Michael Jackson", "Billie Jean (2008 Deluxe Edition)", 294)
        add("Mainstream-Noise", "Prince", "Purple Rain (2015 Paisley Park Remaster)", 521, "Prince & The Revolution", "Purple Rain", 520)
        add("Mainstream-Noise", "Stevie Wonder", "Superstition - Single Version", 245, "Stevie Wonder", "Superstition", 266)
        add("Mainstream-Noise", "David Bowie", "Heroes (2017 Remaster)", 371, "David Bowie", "\"Heroes\" (2017 Remaster)", 371)
        add("Mainstream-Noise", "Kate Bush", "Running Up That Hill (A Deal with God) [2018 Remaster]", 300, "Kate Bush", "Running Up That Hill (A Deal with God)", 298)
        add("Mainstream-Noise", "My Chemical Romance", "I'm Not Okay (I Promise)", 186, "My Chemical Romance", "Im Not Okay", 186)
        add("Mainstream-Noise", "Paramore", "Misery Business (Bonus Track)", 211, "Paramore", "Misery Business [Official Video]", 211)
        add("Mainstream-Noise", "The Smiths", "There Is a Light That Never Goes Out (2011 Remaster)", 244, "Smiths", "There Is a Light That Never Goes Out", 242)
        add("Mainstream-Noise", "Frank Ocean", "Nights (Explicit)", 307, "Frank Ocean", "Nights [WEB-DL]", 307)
        add("Mainstream-Noise", "Sufjan Stevens", "Mystery of Love (From \"Call Me By Your Name\")", 248, "Sufjan Stevens", "Mystery of Love (Soundtrack Version)", 248)
        add("Mainstream-Noise", "Lana Del Rey", "Video Games (Remastered)", 281, "Lana Del Rey", "Video Games", 281)
        add("Mainstream-Noise", "Florence + the Machine", "Dog Days Are Over", 252, "Florence and the Machine", "Dog Days Are Over (2010 Version)", 252)
        add("Mainstream-Noise", "Mark Ronson feat. Bruno Mars", "Uptown Funk", 269, "Mark Ronson", "Uptown Funk (feat. Bruno Mars)", 270)

        // === Group 2: Hip-Hop, Stylized Symbols, Censored Profanity, Acronyms, -in' (36..70) ===
        add("HipHop-Stylized", "Travis Scott", "FE!N (feat. Playboi Carti)", 191, "Travis Scott", "FEIN", 191)
        add("HipHop-Stylized", "A\$AP Rocky", "L\$D", 238, "ASAP Rocky", "LSD [Explicit]", 238)
        add("HipHop-Stylized", "Ke\$ha", "TiK ToK", 199, "Kesha", "Tik Tok", 200)
        add("HipHop-Stylized", "P!nk", "So What", 215, "Pink", "So What (Explicit)", 215)
        add("HipHop-Stylized", "\$uicideboy\$", "Kill Yourself (Part III)", 135, "Suicideboys", "Kill Yourself, Pt. 3", 135)
        add("HipHop-Stylized", "Ty Dolla \$ign", "Or Nah (feat. The Weeknd, Wiz Khalifa & DJ Mustard)", 242, "Ty Dolla Sign, The Weeknd", "Or Nah", 242)
        add("HipHop-Stylized", "Joey Bada\$\$", "Devastated", 207, "Joey Badass", "Devastated [Explicit]", 207)
        add("HipHop-Stylized", "Kendrick Lamar", "m.A.A.d city", 350, "Kendrick Lamar", "maad city (feat. MC Eiht)", 350)
        add("HipHop-Stylized", "Kendrick Lamar", "A.D.H.D", 215, "Kendrick Lamar", "ADHD", 215)
        add("HipHop-Stylized", "System Of A Down", "B.Y.O.B.", 255, "System of a Down", "BYOB [FLAC]", 255)
        add("HipHop-Stylized", "Wu-Tang Clan", "C.R.E.A.M. (Cash Rules Everything Around Me)", 252, "Wu-Tang Clan", "CREAM (Cash Rules Everything Around Me)", 252)
        add("HipHop-Stylized", "50 Cent", "P.I.M.P.", 249, "50 Cent", "PIMP", 249)
        add("HipHop-Stylized", "Cardi B & Megan Thee Stallion", "WAP (feat. Megan Thee Stallion)", 187, "Cardi B", "W.A.P. [Explicit]", 187)
        add("HipHop-Stylized", "Justice", "D.A.N.C.E.", 242, "Justice", "DANCE", 242)
        add("HipHop-Stylized", "Jay-Z & Kanye West", "Niggas in Paris", 219, "JAY-Z, Kanye West", "N****s In Paris", 219)
        add("HipHop-Stylized", "CeeLo Green", "Fuck You", 223, "CeeLo Green", "F**k You [Clean]", 223)
        add("HipHop-Stylized", "Kanye West", "All Falls Down", 223, "Kanye West feat. Syleena Johnson", "All Falls Down", 223)
        add("HipHop-Stylized", "Kendrick Lamar", "Bitch, Don’t Kill My Vibe", 310, "Kendrick Lamar", "B**ch, Dont Kill My Vibe", 310)
        add("HipHop-Stylized", "Childish Gambino", "IV. Sweatpants", 180, "Childish Gambino", "Sweatpants", 180)
        add("HipHop-Stylized", "Playboi Carti", "R.I.P.", 192, "Playboi Carti", "RIP", 192)
        add("HipHop-Stylized", "Måneskin", "Beggin'", 211, "Maneskin", "Begging", 211)
        add("HipHop-Stylized", "A\$AP Rocky", "Fuckin' Problems (feat. Drake, 2 Chainz & Kendrick Lamar)", 233, "ASAP Rocky", "Fucking Problems", 233)
        add("HipHop-Stylized", "Dr. Dre", "Nuthin' But a \"G\" Thang", 238, "Dr. Dre & Snoop Dogg", "Nothing But a G Thang", 238)
        add("HipHop-Stylized", "Journey", "Don't Stop Believin'", 250, "Journey", "Dont Stop Believing [2022 Remaster]", 250)
        add("HipHop-Stylized", "MF DOOM", "Rapp Snitch Knishes (feat. Mr. Fantastik)", 172, "MF DOOM", "Rapp Snitch Knishes", 172)
        add("HipHop-Stylized", "Madvillain", "Accordion", 118, "Madvillain, Madlib, MF DOOM", "Accordion", 118)
        add("HipHop-Stylized", "J Dilla", "Donuts (Outro)", 14, "J Dilla", "Donuts", 14)
        add("HipHop-Stylized", "Travis Scott", "90210 (feat. Kacy Hill)", 339, "Travis Scott", "90210", 339)
        add("HipHop-Stylized", "Childish Gambino", "3005", 234, "Childish Gambino", "3005 [Explicit]", 234)
        add("HipHop-Stylized", "N.W.A", "Straight Outta Compton", 258, "NWA", "Straight Outta Compton (Extended Version)", 258)
        add("HipHop-Stylized", "Run-D.M.C.", "It's Tricky", 183, "Run DMC", "Its Tricky", 183)
        add("HipHop-Stylized", "Outkast", "Ms. Jackson", 270, "OutKast", "Ms Jackson", 270)
        add("HipHop-Stylized", "Tyler, The Creator", "EARFQUAKE", 190, "Tyler The Creator", "Earfquake [Explicit]", 190)
        add("HipHop-Stylized", "Denzel Curry", "ULT", 246, "Denzel Curry", "ULT [Explicit]", 246)
        add("HipHop-Stylized", "JPEGMAFIA & Danny Brown", "SCARING THE HOES", 142, "JPEGMAFIA, Danny Brown", "Scaring the Hoes", 142)

        // === Group 3: Contractions, Punctuation, Abbreviations, Roman Numerals, Compact Compounds (71..95) ===
        add("Punctuation", "Taylor Swift", "Anti-Hero", 200, "Taylor Swift", "AntiHero", 200)
        add("Punctuation", "Guns N' Roses", "Sweet Child o' Mine", 356, "Guns and Roses", "Sweet Child O Mine", 356)
        add("Punctuation", "Joan Jett & the Blackhearts", "I Love Rock 'N' Roll", 175, "Joan Jett", "I Love Rock and Roll", 175)
        add("Punctuation", "M83", "Midnight City", 243, "M83", "Midnight City (Album Version)", 243)
        add("Punctuation", "Kanye West", "All of the Lights", 299, "Kanye West", "All of the Lights [Official Audio]", 299)
        add("Punctuation", "Linkin Park", "What I've Done", 205, "Linkin Park", "What Ive Done", 205)
        add("Punctuation", "Coldplay", "Viva la Vida", 242, "Coldplay", "Viva La Vida", 242)
        add("Punctuation", "Kendrick Lamar", "The Heart Pt. 5", 332, "Kendrick Lamar", "The Heart Part V", 332)
        add("Punctuation", "Bon Iver", "715 - CR∑∑KS", 132, "Bon Iver", "715 CREEKS", 132)
        add("Punctuation", "blink-182", "All the Small Things", 167, "Blink 182", "All The Small Things", 167)
        add("Punctuation", "AC/DC", "Back in Black", 255, "ACDC", "Back In Black", 255)
        add("Punctuation", "deadmau5", "Strobe (Radio Edit)", 214, "Deadmau5", "Strobe", 215)
        add("Punctuation", "Gnarls Barkley", "Crazy", 178, "Gnarls Barkley", "Crazy [Single Version]", 178)
        add("Punctuation", "System Of A Down", "Chop Suey!", 210, "System Of A Down", "Chop Suey", 210)
        add("Punctuation", "Panic! at the Disco", "I Write Sins Not Tragedies", 186, "Panic at the Disco", "I Write Sins Not Tragedies", 186)
        add("Punctuation", "Portugal. The Man", "Feel It Still", 163, "Portugal The Man", "Feel It Still", 163)
        add("Punctuation", "Twenty One Pilots", "Stressed Out", 202, "21 Pilots", "Stressed Out", 202)
        add("Punctuation", "Daft Punk", "One More Time", 320, "Daft Punk", "One More Time (Original Mix)", 320)
        add("Punctuation", "The 1975", "Somebody Else", 347, "1975", "Somebody Else", 347)
        add("Punctuation", "R.E.M.", "Losing My Religion", 268, "REM", "Losing My Religion", 268)
        add("Punctuation", "Toto", "Africa", 295, "TOTO", "Africa (Album Version)", 295)
        add("Punctuation", "Green Day", "21 Guns", 321, "Green Day", "21 Guns [Explicit]", 321)
        add("Punctuation", "Ariana Grande", "7 rings", 178, "Ariana Grande", "7 Rings", 178)
        add("Punctuation", "Bruno Mars", "24K Magic", 226, "Bruno Mars", "24K Magic", 226)
        add("Punctuation", "Smashing Pumpkins", "1979 (Remastered 2012)", 266, "The Smashing Pumpkins", "1979", 266)

        // === Group 4: Diacritics, Ligatures, Nordic/German/French & UK/US Spelling (96..120) ===
        add("Unicode-Diacritics", "Sigur Rós", "Hoppípolla", 268, "Sigur Ros", "Hoppipolla", 268)
        add("Unicode-Diacritics", "Sigur Rós", "Svefn-g-englar", 604, "Sigur Ros", "Svefn-g-englar", 604)
        add("Unicode-Diacritics", "Björk", "Jóga", 306, "Bjork", "Joga", 306)
        add("Unicode-Diacritics", "Björk", "Hyperballad", 321, "Bjork", "Hyper-Ballad", 321)
        add("Unicode-Diacritics", "Mötley Crüe", "Kickstart My Heart", 282, "Motley Crue", "Kickstart My Heart", 282)
        add("Unicode-Diacritics", "Rammstein", "Weißes Fleisch", 216, "Rammstein", "Weisses Fleisch", 216)
        add("Unicode-Diacritics", "RÜFÜS DU SOL", "Innerbloom", 578, "Rufus Du Sol", "Innerbloom", 578)
        add("Unicode-Diacritics", "Beyoncé", "CUFF IT", 225, "Beyonce", "Cuff It", 225)
        add("Unicode-Diacritics", "Stromae", "Alors on danse (Radio Edit)", 206, "Stromae", "Alors On Danse", 206)
        add("Unicode-Diacritics", "Cœur de Pirate", "Comme des enfants", 169, "Coeur de Pirate", "Comme Des Enfants", 169)
        add("Unicode-Diacritics", "M83", "Rêveur", 220, "M83", "Reveur", 220)
        add("Unicode-Diacritics", "Röyksopp", "What Else Is There?", 317, "Royksopp", "What Else Is There", 317)
        add("Unicode-Diacritics", "MØ", "Final Song", 235, "MO", "Final Song", 235)
        add("Unicode-Diacritics", "Trentemøller", "Moan", 342, "Trentemoller", "Moan", 342)
        add("Unicode-Diacritics", "Æther Realm", "The Sun, the Moon, the Star", 1149, "Aether Realm", "The Sun the Moon the Star", 1149)
        add("Unicode-Diacritics", "Ólafur Arnalds", "Near Light", 207, "Olafur Arnalds", "Near Light", 207)
        add("Unicode-Diacritics", "CHVRCHES", "The Mother We Share", 192, "Churches", "The Mother We Share", 192)
        add("Unicode-Diacritics", "Black Pumas", "Colors", 246, "Black Pumas", "Colours", 246)
        add("Unicode-Diacritics", "Arctic Monkeys", "Favourite Worst Nightmare", 190, "Arctic Monkeys", "Favorite Worst Nightmare", 190)
        add("Unicode-Diacritics", "Daft Punk", "Veridis Quo", 345, "Daft Punk", "Veridis Quo", 345)
        add("Unicode-Diacritics", "ROSALÍA", "DESPECHÁ", 157, "Rosalia", "Despecha", 157)
        add("Unicode-Diacritics", "Bad Bunny", "Tití Me Preguntó", 243, "Bad Bunny", "Titi Me Pregunto", 243)
        add("Unicode-Diacritics", "Måneskin", "ZITTI E BUONI", 194, "Maneskin", "Zitti E Buoni", 194)
        add("Unicode-Diacritics", "Tiësto", "Adagio for Strings", 445, "Tiesto", "Adagio For Strings", 445)
        add("Unicode-Diacritics", "Motörhead", "Ace of Spades", 168, "Motorhead", "Ace Of Spades", 168)

        // === Group 5: Niche Underground — IDM, Shoegaze, Post-Rock, Metal, Hyperpop, Jazz, Ambient (121..155) ===
        add("Niche-IDM", "Aphex Twin", "Xtal", 294, "Aphex Twin", "Xtal", 294)
        add("Niche-IDM", "Aphex Twin", "Avril 14th", 125, "Aphex Twin", "Avril 14th", 125)
        add("Niche-IDM", "Boards of Canada", "Roygbiv", 151, "Boards Of Canada", "Roygbiv", 151)
        add("Niche-IDM", "Boards of Canada", "Dayvan Cowboy", 300, "Boards of Canada", "Dayvan Cowboy", 300)
        add("Niche-IDM", "Autechre", "Clipper", 513, "Autechre", "Clipper", 513)
        add("Niche-IDM", "Venetian Snares", "Hajnal", 473, "Venetian Snares", "Hajnal", 473)
        add("Niche-IDM", "Squarepusher", "Beep Street", 398, "Squarepusher", "Beep Street", 398)
        add("Niche-Shoegaze", "My Bloody Valentine", "When You Sleep", 251, "my bloody valentine", "When You Sleep", 251)
        add("Niche-Shoegaze", "Slowdive", "When the Sun Hits", 287, "Slowdive", "When The Sun Hits", 287)
        add("Niche-Shoegaze", "Cocteau Twins", "Heaven or Las Vegas", 298, "Cocteau Twins", "Heaven Or Las Vegas", 298)
        add("Niche-Shoegaze", "Lush", "De-Luxe", 206, "Lush", "DeLuxe", 206)
        add("Niche-Shoegaze", "Sweet Trip", "Dsco", 191, "Sweet Trip", "DSCO", 191)
        add("Niche-Shoegaze", "Fishmans", "Long Season", 2116, "Fishmans", "LONG SEASON", 2116)
        add("Niche-PostRock", "Explosions in the Sky", "Your Hand in Mine", 495, "Explosions In The Sky", "Your Hand In Mine", 495)
        add("Niche-PostRock", "Godspeed You! Black Emperor", "Storm", 1352, "Godspeed You Black Emperor", "Storm", 1352)
        add("Niche-PostRock", "Mogwai", "Take Me Somewhere Nice", 418, "Mogwai", "Take Me Somewhere Nice", 418)
        add("Niche-PostRock", "Black Country, New Road", "Concorde", 363, "Black Country New Road", "Concorde", 363)
        add("Niche-PostRock", "Slint", "Good Morning, Captain", 458, "Slint", "Good Morning Captain", 458)
        add("Niche-PostRock", "Talk Talk", "I Believe in You", 362, "Talk Talk", "I Believe In You", 362)
        add("Niche-Metal", "Tool", "Schism", 403, "TOOL", "Schism [24Bit-96kHz]", 403)
        add("Niche-Metal", "Meshuggah", "Bleed", 442, "Meshuggah", "Bleed", 442)
        add("Niche-Metal", "Deftones", "Be Quiet and Drive (Far Away)", 308, "Deftones", "Be Quiet and Drive", 308)
        add("Niche-Metal", "Opeth", "Blackwater Park", 728, "Opeth", "Blackwater Park", 728)
        add("Niche-Metal", "Death", "Crystal Mountain", 307, "Death", "Crystal Mountain", 307)
        add("Niche-Metal", "Dream Theater", "Pull Me Under", 494, "Dream Theater", "Pull Me Under", 494)
        add("Niche-Metal", "Alcest", "Écailles de lune - Pt. 2", 588, "Alcest", "Ecailles de Lune Part 2", 588)
        add("Niche-Hyperpop", "SOPHIE", "Immaterial", 232, "Sophie", "Immaterial", 232)
        add("Niche-Hyperpop", "SOPHIE", "Ponyboy", 195, "SOPHIE", "Ponyboy", 195)
        add("Niche-Hyperpop", "100 gecs", "money machine", 114, "100 gecs", "Money Machine", 114)
        add("Niche-Hyperpop", "bladee & Ecco2k", "Girls Just Want to Have Fun", 136, "Bladee", "Girls Just Want To Have Fun", 136)
        add("Niche-Jazz", "Miles Davis", "So What", 562, "Miles Davis", "So What", 565)
        add("Niche-Jazz", "John Coltrane", "Naima", 261, "John Coltrane", "Naima", 261)
        add("Niche-Jazz", "Nujabes", "Feather (feat. Cise Starr & Akin)", 175, "Nujabes", "Feather", 175)
        add("Niche-Ambient", "Brian Eno", "An Ending (Ascent) (2005 Digital Remaster)", 266, "Brian Eno", "An Ending (Ascent)", 266)
        add("Niche-Ambient", "Tim Hecker", "Virgins II", 289, "Tim Hecker", "Virgins 2", 289)

        // === Group 6: CJK / Anime / K-Pop / Russian Post-Punk & Dual Script (156..175) ===
        add("CJK-Dual", "YOASOBI", "夜に駆ける (Into The Night)", 261, "YOASOBI", "Into The Night", 261)
        add("CJK-Dual", "YOASOBI", "アイドル (Idol)", 213, "YOASOBI", "Idol [FLAC]", 213)
        add("CJK-Dual", "LiSA", "炎 (Homura)", 274, "LiSA", "Homura", 274)
        add("CJK-Dual", "Miki Matsubara", "真夜中のドア / Stay With Me", 312, "Miki Matsubara", "Stay With Me", 312)
        add("CJK-Dual", "Kenshi Yonezu", "Lemon", 256, "米津玄師", "Lemon", 256)
        add("CJK-Dual", "Ichiko Aoba", "Asleep Among Endives", 317, "青葉市子", "Asleep Among Endives", 317)
        add("CJK-Dual", "BTS", "Dynamite", 199, "방탄소년단", "Dynamite", 199)
        add("CJK-Dual", "NewJeans", "Super Shy", 154, "뉴진스", "Super Shy", 154)
        add("CJK-Dual", "RADWIMPS", "スパークル (Sparkle)", 411, "RADWIMPS", "Sparkle", 411)
        add("CJK-Dual", "Eve", "廻廻奇譚", 221, "Eve", "廻廻奇譚 (Kaikai Kitan)", 221)
        add("CJK-Dual", "Lamp", "恋人へ", 302, "Lamp", "恋人へ (For Lovers)", 302)
        add("CJK-Dual", "Sheena Ringo", "丸の内サディスティック", 236, "椎名林檎", "丸の内サディスティック", 236)
        add("CJK-Dual", "Perfume", "ポリリズム (Polyrhythm)", 250, "Perfume", "Polyrhythm", 250)
        add("Cyrillic-Translit", "Molchat Doma", "Sudno (Boris Ryzhiy)", 141, "Молчат Дома", "Судно (Борис Рыжий)", 141)
        add("Cyrillic-Translit", "Kino", "Gruppa Krovi", 285, "Кино", "Группа крови", 285)
        add("Cyrillic-Translit", "Buerak", "Sportivnye Ochki", 154, "Буерак", "Спортивные очки", 154)
        add("Cyrillic-Translit", "t.A.T.u.", "All the Things She Said", 214, "t.A.T.u.", "All The Things She Said", 214)
        add("CJK-Dual", "Hikaru Utada", "First Love", 258, "宇多田ヒカル", "First Love", 258)
        add("CJK-Dual", "f5ve", "Underground", 162, "f5ve", "Underground", 162)
        add("CJK-Dual", "Tatsuro Yamashita", "Plastic Love", 476, "山下達郎", "Plastic Love", 476)

        // === Group 7: YouTube Topic / VEVO, Upload Decorations, Short & Numeric Titles, Version Matches (176..200) ===
        add("YouTube-Topic", "Phoenix", "1901", 193, "Phoenix", "1901", 193)
        add("YouTube-Topic", "Uploader", "MGMT - Electric Feel (Official Audio)", 229, "MGMT", "Electric Feel", 229)
        add("YouTube-Topic", "Foster the People", "Pumped Up Kicks", 239, "Foster the People - Topic", "Pumped Up Kicks", 239)
        add("YouTube-Topic", "Tame Impala", "Let It Happen", 467, "Tame Impala", "Let It Happen [HQ]", 467)
        add("YouTube-Topic", "Daft Punk", "Instant Crush (feat. Julian Casablancas)", 337, "Daft Punk", "Instant Crush", 337)
        add("YouTube-Topic", "Gorillaz", "Feel Good Inc.", 222, "GorillazVEVO", "Feel Good Inc. (Official Audio)", 222)
        add("Short-Titles", "U2", "One", 276, "U2", "One [FLAC]", 276)
        add("Short-Titles", "The xx", "Intro", 127, "xx", "Intro", 127)
        add("Short-Titles", "Blur", "Song 2 (2012 Remaster)", 121, "Blur", "Song 2", 121)
        add("Short-Titles", "Coldplay", "X&Y", 274, "Coldplay", "X & Y", 274)
        add("Short-Titles", "Kendrick Lamar", "i", 231, "Kendrick Lamar", "i (Single Version)", 231)
        add("YouTube-Topic", "Billie Eilish", "ocean eyes", 200, "Billie Eilish", "Ocean Eyes (Audio)", 200)
        add("Short-Titles", "M83", "Wait", 343, "M83", "Wait", 343)
        add("Mainstream-Noise", "Carly Rae Jepsen", "Run Away with Me", 251, "Carly Rae Jepsen", "Run Away With Me", 251)
        add("Mainstream-Noise", "Kero Kero Bonito", "Flamingo", 197, "Kero Kero Bonito", "Flamingo", 197)
        add("Mainstream-Noise", "Magdalena Bay", "Image", 212, "Magdalena Bay", "Image [WEB]", 212)
        add("Mainstream-Noise", "FKA twigs", "Cellophane", 204, "FKA Twigs", "cellophane", 204)
        add("Mainstream-Noise", "Porter Robinson", "Sad Machine", 350, "Porter Robinson", "Sad Machine (Official Lyric Video)", 350)
        add("Mainstream-Noise", "Flume", "Never Be Like You (feat. kai)", 233, "Flume, kai", "Never Be Like You", 233)
        add("Mainstream-Noise", "Massive Attack", "Teardrop (2019 Mix)", 330, "Massive Attack", "Teardrop", 330)
        add("Mainstream-Noise", "Portishead", "Glory Box", 306, "Portishead", "Glory Box (Album Version)", 306)
        // Explicit matching version requests (both target and candidate declare same variant)
        add("Variant-Match", "Dua Lipa", "Levitating (Remix)", 245, "Dua Lipa", "Levitating (The Blessed Madonna Remix)", 250)
        add("Variant-Match", "Nirvana", "About a Girl (Live)", 168, "Nirvana", "About a Girl (Live at MTV Unplugged)", 180)
        add("Variant-Match", "Foo Fighters", "Everlong (Acoustic)", 250, "Foo Fighters", "Everlong (Acoustic Version)", 250)
        add("Variant-Match", "MF DOOM", "Coffin Nails (Instrumental)", 175, "MF DOOM", "Coffin Nails - Instrumental", 175)

        return list
    }
}
