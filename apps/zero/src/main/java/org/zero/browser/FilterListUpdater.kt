package org.zero.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.wpewebkit.wpeview.WebView
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

object FilterListUpdater {

    private const val MAX_SOURCE_BYTES = 30 * 1024 * 1024
    private const val MAX_RULES = 220_000

    private val coreSources = linkedMapOf(
        "EasyList" to "https://ublockorigin.github.io/uAssets/thirdparties/easylist.txt",
        "EasyPrivacy" to "https://ublockorigin.github.io/uAssets/thirdparties/easyprivacy.txt",
        "uBlock filters" to "https://ublockorigin.github.io/uAssets/filters/filters.min.txt",
        "uBlock privacy" to "https://ublockorigin.github.io/uAssets/filters/privacy.min.txt"
    )

    private val supplementalSources = linkedMapOf(
        "uBlock quick-fixes" to "https://ublockorigin.github.io/uAssets/filters/quick-fixes.txt",
        "uBlock annoyances cookies" to "https://ublockorigin.github.io/uAssets/filters/annoyances-cookies.txt",
        "uBlock unbreak" to "https://ublockorigin.github.io/uAssets/filters/unbreak.txt",
        "Peter Lowe" to "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=1&mimetype=plaintext"
    )

    private val regionalSources = mapOf(
        "hi" to ("Regional (India)" to "https://easylist-downloads.adblockplus.org/indianlist.txt"),
        "es" to ("Regional (Spanish)" to "https://easylist-downloads.adblockplus.org/easylistspanish.txt"),
        "fr" to ("Regional (French)" to "https://easylist-downloads.adblockplus.org/liste_fr.txt"),
        "de" to ("Regional (German)" to "https://easylist-downloads.adblockplus.org/easylistgermany.txt"),
        "ru" to ("Regional (Russian)" to "https://easylist-downloads.adblockplus.org/ruadlist.txt"),
        "pt" to ("Regional (Portuguese)" to "https://easylist-downloads.adblockplus.org/easylistportuguese.txt"),
        "ja" to ("Regional (Japanese)" to "https://easylist-downloads.adblockplus.org/japanese-filters.txt"),
        "zh" to ("Regional (Chinese)" to "https://easylist-downloads.adblockplus.org/easylistchina.txt"),
        "ko" to ("Regional (Korean)" to "https://easylist-downloads.adblockplus.org/koreanlist.txt"),
        "ar" to ("Regional (Arabic)" to "https://easylist-downloads.adblockplus.org/liste_ar.txt"),
        "it" to ("Regional (Italian)" to "https://easylist-downloads.adblockplus.org/easylistitaly.txt"),
        "pl" to ("Regional (Polish)" to "https://easylist-downloads.adblockplus.org/easylistpolish.txt"),
        "nl" to ("Regional (Dutch)" to "https://easylist-downloads.adblockplus.org/easylistdutch.txt"),
        "tr" to ("Regional (Turkish)" to "https://easylist-downloads.adblockplus.org/turkish-filters.txt")
    )

    fun regionalSourceForLocale(locale: Locale = Locale.getDefault()): Pair<String, String>? {
        val lang = locale.language.lowercase(Locale.ROOT)
        return regionalSources[lang]
    }

    private const val BADWARE_THREAT_FEED_URL =
        "https://ublockorigin.github.io/uAssets/filters/badware.txt"
    private const val MAX_THREAT_HOSTS = 50_000

    private val resourceTypes = mapOf(
        "script" to "script",
        "image" to "image",
        "stylesheet" to "style-sheet",
        "font" to "font",
        "media" to "media",
        "subdocument" to "document",
        "xmlhttprequest" to "raw",
        "xhr" to "raw"
    )

    data class UpdateResult(
        val ruleCount: Int,
        val sourceCount: Int,
        val file: File
    )

    @Volatile
    private var builtinRulesEnsured = false

    fun ensureBuiltinRulesFile(context: Context): File {
        val directory = File(context.filesDir, "adblock")
        val target = File(directory, "ublock-builtin.txt")
        if (builtinRulesEnsured && target.isFile && target.length() > 0L) {
            return target
        }
        if (!directory.exists()) directory.mkdirs()
        val assetBytes = context.assets.open("adblock/ublock-builtin.txt").use { it.readBytes() }
        if (!target.isFile || target.length().toInt() != assetBytes.size) {
            val tmp = File(directory, "ublock-builtin.txt.tmp")
            tmp.writeBytes(assetBytes)
            tmp.renameTo(target)
        }
        builtinRulesEnsured = true
        return target
    }

    fun rawFilterFiles(context: Context): List<File> {
        val builtin = runCatching { ensureBuiltinRulesFile(context) }.getOrNull()
        val rawDir = File(context.filesDir, "adblock/raw")
        val downloaded = rawDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".txt") && it.length() > 0 }
            ?.sortedBy { it.name }
            .orEmpty()
        return buildList {
            if (builtin != null && builtin.isFile && builtin.length() > 0) add(builtin)
            addAll(downloaded)
        }
    }

    @Synchronized
    fun update(context: Context): UpdateResult {
        val uniqueRules = LinkedHashMap<String, JSONObject>()

        val directory = File(context.filesDir, "adblock")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("Cannot create adblock directory")
        }

        val rawDirectory = File(directory, "raw")
        val rawBackupDirectory = File(directory, "raw.previous")
        if (!rawDirectory.exists() && rawBackupDirectory.exists()) {
            Files.move(
                rawBackupDirectory.toPath(),
                rawDirectory.toPath(),
                StandardCopyOption.ATOMIC_MOVE
            )
        } else {
            rawBackupDirectory.deleteRecursively()
        }

        val rawStagingDirectory = File(directory, "raw.tmp")
        rawStagingDirectory.deleteRecursively()
        if (!rawStagingDirectory.mkdirs()) {
            throw IllegalStateException("Cannot create raw filter staging directory")
        }

        val stagedPaths = mutableListOf<String>()
        runCatching { ensureBuiltinRulesFile(context) }
            .getOrNull()
            ?.takeIf { it.isFile }
            ?.let { stagedPaths.add(it.absolutePath) }

        var downloadedSources = 0

        fun collectFromSource(name: String, content: String) {
            val rawName = name.lowercase(Locale.ROOT).replace(" ", "-") + ".txt"
            val stagedFile = File(rawStagingDirectory, rawName)
            stagedFile.writeText(content, Charsets.UTF_8)
            stagedPaths.add(stagedFile.absolutePath)
            downloadedSources++
            var accepted = 0

            for (line in content.lineSequence()) {
                val rule = parseLine(line) ?: continue
                val key = rule.toString()
                if (!uniqueRules.containsKey(key) && uniqueRules.size < MAX_RULES) {
                    uniqueRules[key] = rule
                }
                accepted++
            }

            android.util.Log.i(
                "ZeroBrowser",
                "$name downloaded; $accepted basic rules accepted"
            )
        }

        // Core uBlock/EasyList sources are required.
        for ((name, sourceUrl) in coreSources) {
            collectFromSource(name, download(sourceUrl))
        }

        // Supplemental lists (quick-fixes, cookie banners, unbreak, Peter Lowe) are best-effort.
        for ((name, sourceUrl) in supplementalSources) {
            runCatching { download(sourceUrl) }
                .onSuccess { collectFromSource(name, it) }
                .onFailure {
                    android.util.Log.w("ZeroBrowser", "Optional filter list $name failed", it)
                }
        }

        // Regional language filter list (based on device locale) when enabled.
        val regionalEnabled = context.getSharedPreferences("zero_browser_settings", Context.MODE_PRIVATE)
            .getBoolean("adblock_regional_enabled", true)
        if (regionalEnabled) {
            regionalSourceForLocale()?.let { (name, sourceUrl) ->
                runCatching { download(sourceUrl) }
                    .onSuccess { collectFromSource(name, it) }
                    .onFailure {
                        android.util.Log.w("ZeroBrowser", "Regional filter list $name failed", it)
                    }
            }
        }

        if (uniqueRules.isEmpty()) {
            throw IllegalStateException("No valid filter rules were generated")
        }

        val activeFile = File(directory, "active-blocklist.json")
        val temporaryFile = File(directory, "active-blocklist.json.tmp")
        var generatedRuleCount = uniqueRules.size

        try {
            // Prefer Rust adblock-rust conversion directly on disk for full WebKit rule coverage.
            val rustStatsJson = runCatching {
                WebView.convertAdblockFilesToJson(
                    stagedPaths.toTypedArray(),
                    temporaryFile.absolutePath
                )
            }.getOrNull()

            if (!rustStatsJson.isNullOrBlank() && temporaryFile.isFile && temporaryFile.length() > 2) {
                val stats = JSONObject(rustStatsJson)
                generatedRuleCount = stats.optInt("webkit_rules", uniqueRules.size)
            } else {
                val output = JSONArray()
                uniqueRules.values.forEach(output::put)
                temporaryFile.outputStream().buffered().use { stream ->
                    stream.write(output.toString().toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
                val validation = JSONArray(temporaryFile.readText(Charsets.UTF_8))
                if (validation.length() != uniqueRules.size || validation.length() == 0) {
                    throw IllegalStateException("Generated filter JSON validation failed")
                }
            }

            var oldRawMoved = false
            try {
                if (rawDirectory.exists()) {
                    Files.move(
                        rawDirectory.toPath(),
                        rawBackupDirectory.toPath(),
                        StandardCopyOption.ATOMIC_MOVE
                    )
                    oldRawMoved = true
                }

                Files.move(
                    rawStagingDirectory.toPath(),
                    rawDirectory.toPath(),
                    StandardCopyOption.ATOMIC_MOVE
                )

                try {
                    Files.move(
                        temporaryFile.toPath(),
                        activeFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (error: Exception) {
                    rawDirectory.deleteRecursively()
                    if (oldRawMoved && rawBackupDirectory.exists()) {
                        Files.move(
                            rawBackupDirectory.toPath(),
                            rawDirectory.toPath(),
                            StandardCopyOption.ATOMIC_MOVE
                        )
                    }
                    throw error
                }

                rawBackupDirectory.deleteRecursively()
            } catch (error: Exception) {
                if (!rawDirectory.exists() && oldRawMoved && rawBackupDirectory.exists()) {
                    runCatching {
                        Files.move(
                            rawBackupDirectory.toPath(),
                            rawDirectory.toPath(),
                            StandardCopyOption.ATOMIC_MOVE
                        )
                    }
                }
                throw error
            }
        } catch (error: Exception) {
            temporaryFile.delete()
            rawStagingDirectory.deleteRecursively()
            throw error
        }

        // Refresh serialized Rust engine cache and invalidate stale compiled WebKit store.
        val engineCache = File(directory, "engine.dat")
        runCatching {
            val paths = rawFilterFiles(context).map { it.absolutePath }.toTypedArray()
            if (paths.isNotEmpty()) {
                WebView.initAdblockEngineFromFiles(paths, engineCache.absolutePath)
            }
        }
        File(directory, "compiled-store").deleteRecursively()

        // Best-effort refresh of local Safe Browsing threat hosts feed.
        runCatching {
            val badwareContent = download(BADWARE_THREAT_FEED_URL)
            val threatHosts = extractThreatHosts(badwareContent)
            if (threatHosts.isNotEmpty()) {
                val threatFile = File(directory, "threat-hosts.txt")
                val tmpThreat = File(directory, "threat-hosts.txt.tmp")
                tmpThreat.writeText(threatHosts.joinToString("\n"), Charsets.UTF_8)
                Files.move(
                    tmpThreat.toPath(),
                    threatFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
                SafeBrowsingPolicy.updateDynamicThreatHosts(threatHosts)
            }
        }

        context.getSharedPreferences("zero_browser_settings", Context.MODE_PRIVATE)
            .edit()
            .putLong("adblock_last_updated_ms", System.currentTimeMillis())
            .putInt("adblock_last_rule_count", generatedRuleCount)
            .putInt("adblock_last_source_count", downloadedSources)
            .apply()

        return UpdateResult(generatedRuleCount, downloadedSources, activeFile)
    }

    fun loadThreatHosts(context: Context): Set<String> {
        val file = File(File(context.filesDir, "adblock"), "threat-hosts.txt")
        if (!file.isFile) return emptySet()
        return runCatching {
            file.readLines(Charsets.UTF_8)
                .asSequence()
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .take(MAX_THREAT_HOSTS)
                .toHashSet()
        }.getOrDefault(emptySet())
    }

    private fun extractThreatHosts(content: String): Set<String> {
        val hosts = HashSet<String>()
        for (rawLine in content.lineSequence()) {
            if (hosts.size >= MAX_THREAT_HOSTS) break
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("!") || line.startsWith("#") || line.startsWith("@@")) continue
            if (!line.startsWith("||")) continue
            val body = line.removePrefix("||")
            val caret = body.indexOf('^')
            if (caret <= 0) continue
            val host = body.substring(0, caret).lowercase(Locale.ROOT).trimEnd('.')
            val opts = body.substring(caret + 1).trim()
            if (opts.isNotEmpty() && opts != "\$document" && opts != "\$all" && opts != "\$doc") continue
            if (host.contains('/') || host.contains('*') || !host.contains('.')) continue
            hosts.add(host)
        }
        return hosts
    }

    private fun download(sourceUrl: String, redirectCount: Int = 0): String {
        val source = URL(sourceUrl)
        if (!source.protocol.equals("https", ignoreCase = true)) {
            throw IllegalStateException("Filter sources must use HTTPS")
        }

        val connection = source.openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 20_000
        connection.readTimeout = 45_000
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "ZeroBrowser-Android/1.0")
        connection.setRequestProperty("Accept", "text/plain,*/*")

        try {
            val status = connection.responseCode
            if (status in 300..399) {
                if (redirectCount >= 3) {
                    throw IllegalStateException("Too many filter source redirects")
                }
                val location = connection.getHeaderField("Location")
                    ?: throw IllegalStateException("Filter source redirect has no Location")
                val redirected = URL(source, location)
                if (!redirected.protocol.equals("https", ignoreCase = true) ||
                    !redirected.host.equals(source.host, ignoreCase = true) ||
                    redirected.userInfo != null ||
                    (redirected.port != -1 && redirected.port != 443)
                ) {
                    throw IllegalStateException("Filter source redirect must remain on the same HTTPS host")
                }
                return download(redirected.toString(), redirectCount + 1)
            }
            if (status !in 200..299) {
                throw IllegalStateException("Filter source HTTP error: $status")
            }

            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_SOURCE_BYTES) {
                        throw IllegalStateException("Filter source exceeds 30 MB limit")
                    }
                    output.write(buffer, 0, count)
                }
            }

            return output.toString(Charsets.UTF_8.name())
        } finally {
            connection.disconnect()
        }
    }

    private fun parseLine(rawLine: String): JSONObject? {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("!") ||
            line.startsWith("#") || line.startsWith("[") ||
            line.startsWith("@@")
        ) {
            return null
        }

        if (listOf("##", "#@#", "#$#", "#?#", "#%#").any(line::contains)) {
            return null
        }

        val fields = line.split(Regex("\\s+"))

        if (fields.size >= 2 &&
            fields[0] in setOf("0.0.0.0", "127.0.0.1", "::", "::1")
        ) {
            val host = fields[1].lowercase(Locale.ROOT)
            if (host in setOf("localhost", "localhost.localdomain")) return null
            return domainRule(host, emptyList())
        }

        if (!line.startsWith("||")) return null

        var pattern = line.substring(2)
        val options = if ('$' in pattern) {
            val index = pattern.indexOf('$')
            val optionText = pattern.substring(index + 1)
            pattern = pattern.substring(0, index)
            optionText.split(',')
        } else {
            emptyList()
        }

        if (!pattern.endsWith("^")) return null

        val domain = pattern.dropLast(1)
        if (domain.contains('/') || domain.contains('*') ||
            domain.contains('^') || domain.contains('|')
        ) {
            return null
        }

        return domainRule(domain, options)
    }

    private fun domainRule(rawDomain: String, options: List<String>): JSONObject? {
        val domain = rawDomain.lowercase(Locale.ROOT).trimEnd('.')

        val labels = domain.split('.')
        if (domain.length > 253 || labels.any { label ->
                label.length > 63 ||
                    !label.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))
            }
        ) {
            return null
        }

        val trigger = JSONObject().put(
            "url-filter",
            "^https?://([^/]+\\.)?" + domain.replace(".", "\\.") + "([/:?]|$)"
        )

        val loadTypes = linkedSetOf<String>()
        val types = linkedSetOf<String>()

        for (rawOption in options) {
            val option = rawOption.trim().lowercase(Locale.ROOT)
            if (option.isEmpty()) continue

            when (option) {
                "third-party", "3p" -> loadTypes.add("third-party")
                "~third-party", "first-party", "1p" -> loadTypes.add("first-party")
                else -> {
                    val resource = resourceTypes[option]
                    if (resource != null) {
                        types.add(resource)
                    } else {
                        return null
                    }
                }
            }
        }

        if (loadTypes.size > 1) return null
        if (loadTypes.isNotEmpty()) {
            trigger.put("load-type", JSONArray(loadTypes.toList()))
        }
        if (types.isNotEmpty()) {
            trigger.put("resource-type", JSONArray(types.toList()))
        }

        return JSONObject()
            .put("trigger", trigger)
            .put("action", JSONObject().put("type", "block"))
    }
}
