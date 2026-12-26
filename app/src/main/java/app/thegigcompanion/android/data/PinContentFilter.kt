package app.thegigcompanion.android.data

import java.text.Normalizer
import java.util.Locale

data class PinContentValidationResult(
    val allowed: Boolean,
    val errorMessage: String? = null,
)

/**
 * Strict all-profanity, slur, harassment, and threat filter for pinned-location notes.
 *
 * Mirrors `worker/src/profanityFilter.ts` and `web/src/utils/profanityFilter.ts` so:
 * - Drivers receive immediate client-side validation feedback before saving.
 * - Any legacy/unfiltered local note is suppressed on display and NEVER passed to TTS.
 * - Normal street names, building labels, gate codes, and delivery logistics notes are allowed.
 */
object PinContentFilter {
    const val REJECTION_MESSAGE =
        "Profanity and abusive language aren't allowed in location notes. Please keep notes focused on delivery logistics and safety."

    private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200D\\uFEFF]")
    private val COMBINING_MARKS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val SPACED_RUN_REGEX = Regex(
        "(?:^|[\\s,.;:!?()\\[\\]])(?:[a-z@431!|0$57+][\\s._-]){2,}[a-z@431!|0$57+](?=$|[\\s,.;:!?()\\[\\]])",
    )
    private val REPEAT_3_REGEX = Regex("(.)\\1{2,}")
    private val TOKEN_SPLIT_REGEX = Regex("[\\s,;:!?()\\[\\]{}\"/\\\\]+")
    private val SUBPART_SPLIT_REGEX = Regex("[._-]+")
    private val NON_ALPHA_REGEX = Regex("[^a-z]")
    private val HAS_ALPHA_REGEX = Regex("[a-z]")
    private val HAS_LEET_CHAR_REGEX = Regex("[0-9@!$+|]")

    private val SAFE_LOCATION_WORDS = setOf(
        "scunthorpe", "hancock", "peacock", "babcock", "woodcock", "glasscock",
        "hitchcock", "cockburn", "dickson", "dickinson", "dickens", "cummings",
        "cumming", "sussex", "essex", "middlesex", "sexton", "tallahassee",
        "shiitake", "grape", "grapes", "therapist", "canal", "banal", "analysis",
        "analyst", "mitchell", "shell", "hello", "basswood", "bypass", "compass",
        "pass", "passes", "passed", "passing", "passage", "passenger", "class",
        "classes", "classic", "glass", "glasses", "grass", "grassy", "basement",
        "assessment", "asset", "assets", "assistant", "assist", "mass", "cass",
        "cassette", "embassy", "title", "titles", "constitution", "institution",
        "crape", "scrap", "scraps", "scrape", "kitchen", "switch", "pitch",
        "ditch", "dam", "dams", "push", "bush", "shiloh", "document", "documents",
        "cucumber", "cucumbers", "accumulate", "arsenal", "parse", "coarse",
        "hoarse", "spaghetti", "raccoon", "cocoon", "tycoon", "lagoon", "saloon",
        "balloon", "platoon", "snigger", "niggardly", "fagot", "flagstaff",
        "ashland", "ashley", "ashton", "ashford", "shoe", "shoes", "hoedown",
    )

    private val BLOCKED_EXACT_WORDS = setOf(
        "fuck", "fucks", "fucked", "fucker", "fuckers", "fucking", "fuckin",
        "fuk", "fuking", "fuker", "fck", "fcking", "phuck", "phucking",
        "motherfucker", "motherfuckers", "motherfucking", "mofo",
        "shit", "shits", "shitty", "shitted", "shitting", "shitter",
        "bullshit", "horseshit", "dogshit", "batshit", "apeshit", "dipshit",
        "chickenshit", "shithead", "shithole", "shitshow",
        "bitch", "bitches", "bitching", "bitchy", "bitched", "biatch",
        "ass", "asses", "asshole", "assholes", "ashole", "arse", "arsehole",
        "arseholes", "dumbass", "dumbasses", "jackass", "jackasses", "smartass",
        "fatass", "badass", "bitchass", "asshat", "asswipe",
        "bastard", "bastards", "damn", "damned", "damnit", "dammit", "goddamn",
        "goddamnit", "goddammit", "crap", "crappy", "piss", "pissed", "pissing",
        "pisser", "dick", "dicks", "dickhead", "dickheads", "dickwad",
        "cock", "cocks", "cocksucker", "cocksuckers", "pussy", "pussies",
        "cunt", "cunts", "twat", "twats", "prick", "pricks", "whore", "whores",
        "slut", "sluts", "slutty", "skank", "skanks", "skanky", "hoe", "hoes",
        "thot", "thots", "douche", "douches", "douchebag", "douchebags",
        "wanker", "wankers", "bollocks", "tosser", "bellend", "tits", "titties",
        "boobs", "jizz", "cum", "cumming", "cumshot", "porn", "porno", "blowjob",
        "handjob", "rimjob", "dildo", "buttplug", "wtf", "stfu", "gtfo", "lmfao",
        "milf", "scumbag", "scumbags", "turd", "turds",
        "nigger", "niggers", "nigga", "niggas", "niggaz", "chink", "chinks",
        "gook", "gooks", "kike", "kikes", "spic", "spics", "spick", "wetback",
        "wetbacks", "beaner", "beaners", "coon", "coons", "darkie", "darkies",
        "raghead", "ragheads", "towelhead", "towelheads", "cameljockey",
        "sandnigger", "zipperhead", "redskin", "redskins", "honky", "cracker",
        "faggot", "faggots", "fag", "fags", "dyke", "dykes", "tranny", "trannies",
        "shemale", "retard", "retards", "retarded", "spaz", "nazi", "nazis",
        "hitler", "kkk", "rape", "raped", "raping", "rapist", "rapists",
        "pedo", "pedos", "pedophile", "pedophiles", "kys",
    )

    private val BLOCKED_UNAMBIGUOUS_ROOTS = listOf(
        "fuck", "motherfuck", "bullshit", "horseshit", "dogshit", "batshit",
        "apeshit", "dipshit", "chickenshit", "shithead", "shithole", "shitshow",
        "asshole", "arsehole", "dumbass", "jackass", "smartass", "fatass",
        "bitchass", "asswipe", "cocksucker", "dickhead", "douchebag",
        "nigger", "nigga", "faggot", "wetback", "raghead", "towelhead",
        "sandnigger", "tranny", "shemale", "retarded", "pedophile", "rapist",
        "hitler",
    )

    private val BLOCKED_PHRASES = listOf(
        "kill yourself", "kill urself", "go die", "hope you die", "i will kill",
        "im gonna kill", "i am gonna kill", "going to kill", "shoot you",
        "shoot up", "bomb threat", "blow up the", "burn your house",
        "burn this place", "beat your ass", "kick your ass", "piece of shit",
        "son of a bitch", "dumb bitch", "stupid bitch", "fat bitch", "fuck you",
        "fuck off", "fuck this", "go to hell", "eat shit", "suck my dick",
        "suck a dick", "kiss my ass", "shut the fuck up", "what the fuck",
        "get the fuck",
    )

    private val CENSORED_PATTERNS = listOf(
        Regex("\\bf[*@#\$_-]{1,2}c?k(?:ing|er|ers|ed|s)?\\b", RegexOption.IGNORE_CASE),
        Regex("\\bs+h[*!@\$_-]t(?:ty|s|head|hole|ting)?\\b", RegexOption.IGNORE_CASE),
        Regex("\\bb[*!@\$_-]t?ch(?:es|y|ing|ed)?\\b", RegexOption.IGNORE_CASE),
        Regex("\\bc[*@#\$_-]n+t(?:s)?\\b", RegexOption.IGNORE_CASE),
        Regex("\\ba[*@\$]{2}(?:hole|holes|hat|wipe)?\\b", RegexOption.IGNORE_CASE),
        Regex("\\bd[*!@\$_-]ck(?:s|head|heads)?\\b", RegexOption.IGNORE_CASE),
        Regex("\\bp[*@#\$_-]ss+(?:y|ies)\\b", RegexOption.IGNORE_CASE),
        Regex("\\bn[*!@\$_-]gg+(?:er|ers|a|as|az)\\b", RegexOption.IGNORE_CASE),
        Regex("\\bf[*@#\$_-]gg+o?t(?:s)?\\b", RegexOption.IGNORE_CASE),
        Regex("\\bwh[*@#\$_-]re(?:s)?\\b", RegexOption.IGNORE_CASE),
        Regex("\\bsl[*@#\$_-]t(?:s|ty)?\\b", RegexOption.IGNORE_CASE),
        Regex("\\br[*@#\$_-]p(?:e|ed|ing|ist)\\b", RegexOption.IGNORE_CASE),
    )

    private fun stripInvisibleAndDiacritics(raw: String): String {
        val noZeroWidth = ZERO_WIDTH_REGEX.replace(raw, "")
        val decomposed = Normalizer.normalize(noZeroWidth, Normalizer.Form.NFKD)
        return COMBINING_MARKS_REGEX.replace(decomposed, "").lowercase(Locale.US)
    }

    private fun normalizeLeetspeakToken(token: String): String {
        if (!HAS_ALPHA_REGEX.containsMatchIn(token)) return token
        val sb = StringBuilder(token.length)
        for (ch in token) {
            val mapped = when (ch) {
                '@', '4' -> 'a'
                '8' -> 'b'
                '3' -> 'e'
                '1', '!', '|' -> 'i'
                '0' -> 'o'
                '$', '5' -> 's'
                '7', '+' -> 't'
                else -> ch
            }
            if (mapped in 'a'..'z') {
                sb.append(mapped)
            }
        }
        return sb.toString()
    }

    private fun isBlockedNormalizedWord(word: String): Boolean {
        if (word.length < 3 || word in SAFE_LOCATION_WORDS) return false
        val c1 = REPEAT_3_REGEX.replace(word, "$1")
        val c2 = REPEAT_3_REGEX.replace(word, "$1$1")
        val candidates = linkedSetOf(word, c1, c2)
        for (cand in candidates) {
            if (cand in SAFE_LOCATION_WORDS) return false
            if (cand in BLOCKED_EXACT_WORDS) return true
        }
        for (cand in candidates) {
            if (cand.length >= 4) {
                for (root in BLOCKED_UNAMBIGUOUS_ROOTS) {
                    if (cand.contains(root)) return true
                }
            }
        }
        return false
    }

    fun containsProfanityOrAbuse(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val cleaned = stripInvisibleAndDiacritics(raw).trim()
        if (cleaned.isEmpty()) return false

        for (pattern in CENSORED_PATTERNS) {
            if (pattern.containsMatchIn(cleaned)) return true
        }

        for (match in SPACED_RUN_REGEX.findAll(cleaned)) {
            val compact = match.value.replace(Regex("[\\s._\\-,;:!?()\\[\\]]+"), "")
            val normalized = normalizeLeetspeakToken(compact)
            if (isBlockedNormalizedWord(normalized)) return true
        }

        val rawTokens = TOKEN_SPLIT_REGEX.split(cleaned).filter { it.isNotEmpty() }
        val normalizedWords = ArrayList<String>(rawTokens.size)

        for (rawToken in rawTokens) {
            val trimmed = rawToken.trim('\'', '*', '.', '_', '-')
            if (trimmed.isEmpty()) continue

            val subParts = SUBPART_SPLIT_REGEX.split(trimmed).filter { it.isNotEmpty() }
            for (part in subParts) {
                val plainAlpha = NON_ALPHA_REGEX.replace(part, "")
                if (plainAlpha.isNotEmpty() && plainAlpha in SAFE_LOCATION_WORDS && !HAS_LEET_CHAR_REGEX.containsMatchIn(part)) {
                    normalizedWords.add(plainAlpha)
                    continue
                }
                val norm = normalizeLeetspeakToken(part)
                if (norm.isNotEmpty()) {
                    normalizedWords.add(norm)
                    if (isBlockedNormalizedWord(norm)) return true
                }
            }

            if (subParts.size >= 2 && subParts.all { it.length <= 4 }) {
                val joined = normalizeLeetspeakToken(subParts.joinToString(""))
                if (isBlockedNormalizedWord(joined)) return true
            }
        }

        if (normalizedWords.size >= 2) {
            val sentence = normalizedWords.joinToString(" ")
            for (phrase in BLOCKED_PHRASES) {
                if (sentence.contains(phrase)) return true
            }
        }

        return false
    }

    fun validate(vararg fields: String?): PinContentValidationResult {
        for (field in fields) {
            if (containsProfanityOrAbuse(field)) {
                return PinContentValidationResult(
                    allowed = false,
                    errorMessage = REJECTION_MESSAGE,
                )
            }
        }
        return PinContentValidationResult(allowed = true, errorMessage = null)
    }

    /**
     * Display & TTS fallback: returns `null` if the note is blank or contains filtered language
     * so offending legacy notes are never rendered or spoken aloud.
     */
    fun sanitizeForDisplayOrNull(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (containsProfanityOrAbuse(trimmed)) return null
        return trimmed
    }

    const val SHARED_TIP_SENSITIVE_MESSAGE =
        "Access codes and personal info aren't allowed in Shared Delivery Tips. Move any gate codes, phone numbers, or personal info into Private Gate Code / Note below."

    const val SHARED_TIP_HELPER_NUDGE =
        "No names, phone numbers, gate codes, or unit numbers — put those in Private Note below."

    private val SHARED_GATE_HASH_REGEX = Regex("#\\d{3,6}(?!\\w)")
    private val SHARED_GATE_KEYWORD_CODE_REGEX =
        Regex("\\b(?:code|gate|pin|keypad)[:\\s#-]*\\d{3,6}\\b", RegexOption.IGNORE_CASE)
    private val SHARED_PHONE_REGEX =
        Regex("(?:\\+?1[-.\\s]?)?(?:\\(\\d{3}\\)[-.\\s]?|\\b\\d{3}[-.\\s]?)\\d{3}[-.\\s]?\\d{4}\\b")
    private val SHARED_EMAIL_REGEX = Regex("\\S+@\\S+\\.\\S+")
    private val SHARED_ACCESS_KEYWORD_REGEX =
        Regex("\\b(?:fob|lockbox|alarm|wi-?fi|passcode|password|buzzer|dial)\\b", RegexOption.IGNORE_CASE)

    /**
     * Detects gate/access codes, phone numbers, emails, and access keywords that must never
     * appear in a shared/public delivery tip. Avoids false positives on street/building/apt numbers.
     */
    fun containsSharedTipSensitiveInfo(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val cleaned = stripInvisibleAndDiacritics(raw).trim()
        if (cleaned.isEmpty()) return false
        return SHARED_GATE_HASH_REGEX.containsMatchIn(cleaned) ||
            SHARED_GATE_KEYWORD_CODE_REGEX.containsMatchIn(cleaned) ||
            SHARED_PHONE_REGEX.containsMatchIn(cleaned) ||
            SHARED_EMAIL_REGEX.containsMatchIn(cleaned) ||
            SHARED_ACCESS_KEYWORD_REGEX.containsMatchIn(cleaned)
    }

    fun validateSharedTip(vararg fields: String?): PinContentValidationResult {
        val profanity = validate(*fields)
        if (!profanity.allowed) return profanity
        for (field in fields) {
            if (containsSharedTipSensitiveInfo(field)) {
                return PinContentValidationResult(
                    allowed = false,
                    errorMessage = SHARED_TIP_SENSITIVE_MESSAGE,
                )
            }
        }
        return PinContentValidationResult(allowed = true, errorMessage = null)
    }

    fun sanitizeSharedTipForDisplayOrNull(raw: String?): String? {
        val safe = sanitizeForDisplayOrNull(raw) ?: return null
        if (containsSharedTipSensitiveInfo(safe)) return null
        return safe
    }

    data class SharedTipScrubResult(
        val hadSensitiveInfo: Boolean,
        val cleanedSharedTip: String?,
        val extractedPrivateNote: String?,
    )

    fun scrubSharedTipForMigration(raw: String?): SharedTipScrubResult {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || !containsSharedTipSensitiveInfo(trimmed)) {
            return SharedTipScrubResult(
                hadSensitiveInfo = false,
                cleanedSharedTip = trimmed.ifEmpty { null },
                extractedPrivateNote = null,
            )
        }
        val segments = trimmed.split(Regex("\\s*[·;\\n]+\\s*"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val privateParts = mutableListOf<String>()
        val publicParts = mutableListOf<String>()
        for (seg in segments) {
            if (containsSharedTipSensitiveInfo(seg)) {
                privateParts.add(seg)
                val stripped = seg
                    .replace(SHARED_GATE_KEYWORD_CODE_REGEX, "")
                    .replace(SHARED_GATE_HASH_REGEX, "")
                    .replace(SHARED_PHONE_REGEX, "")
                    .replace(SHARED_EMAIL_REGEX, "")
                    .replace(SHARED_ACCESS_KEYWORD_REGEX, "")
                    .replace(Regex("\\s+"), " ")
                    .trim(' ', ',', '.', ':', ';', '-', '·')
                if (stripped.length >= 6 && !containsSharedTipSensitiveInfo(stripped)) {
                    publicParts.add(stripped)
                }
            } else {
                publicParts.add(seg)
            }
        }
        val cleanedCandidate = publicParts.joinToString(" · ").trim()
        val cleanedShared = cleanedCandidate.takeIf {
            it.isNotEmpty() && !containsSharedTipSensitiveInfo(it)
        }
        val extractedPrivate = (privateParts.joinToString(" · ").trim().ifEmpty { trimmed }).take(500)
        return SharedTipScrubResult(
            hadSensitiveInfo = true,
            cleanedSharedTip = cleanedShared,
            extractedPrivateNote = extractedPrivate,
        )
    }
}
