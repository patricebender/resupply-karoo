package io.resupply.karoo.data

import io.hammerhead.karooext.KarooSystemService
import io.resupply.karoo.util.httpRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import timber.log.Timber

/**
 * Fetches both the upstream region catalog and the user's additional Russia catalog.
 * Entries retain the release URL they came from because the two catalogs are hosted
 * in different GitHub repositories.
 */
class RegionCatalogClient(private val system: KarooSystemService) {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Fetch both catalogs in parallel. If one host is temporarily unavailable, the other
     * catalog remains usable. A schema mismatch prevents merging incompatible databases.
     */
    suspend fun fetchManifest(failFast: Boolean = false): RegionManifest? = coroutineScope {
        val timeout = if (failFast) 12_000L else 30_000L
        val upstreamCall = async { fetchFrom(UPSTREAM_MANIFEST_URL, timeout) }
        val russiaCall = async { fetchFrom(RUSSIA_MANIFEST_URL, timeout) }
        val upstream = upstreamCall.await()
        val russia = russiaCall.await()

        if (upstream == null && russia == null) return@coroutineScope null
        if (upstream == null) return@coroutineScope russia?.withSourceBaseUrl()
        if (russia == null) return@coroutineScope upstream.withSourceBaseUrl()

        if (upstream.schemaVersion != russia.schemaVersion) {
            val appSchema = PoiDatabase.BUNDLED_DB_VERSION
            Timber.w(
                "region manifest schema mismatch: upstream=${upstream.schemaVersion}, " +
                    "Russia=${russia.schemaVersion}, app=$appSchema",
            )
            return@coroutineScope when {
                upstream.schemaVersion == appSchema -> upstream.withSourceBaseUrl()
                russia.schemaVersion == appSchema -> russia.withSourceBaseUrl()
                else -> upstream.withSourceBaseUrl()
            }
        }

        val merged = LinkedHashMap<String, RegionManifestEntry>()
        upstream.regions.forEach { merged[it.id] = it.copy(baseUrl = upstream.baseUrl) }
        // The custom catalog wins on ID collisions; all original regions remain available.
        russia.regions.forEach { merged[it.id] = it.copy(baseUrl = russia.baseUrl) }
        upstream.copy(regions = merged.values.toList())
    }

    private suspend fun fetchFrom(url: String, timeoutMs: Long): RegionManifest? {
        val response = runCatching {
            system.httpRequest(method = "GET", url = url, timeoutMs = timeoutMs)
        }.onFailure { Timber.w(it, "region manifest request failed: $url") }.getOrNull()
            ?: return null
        val body = response.body
        if (response.statusCode !in 200..299 || body == null) {
            Timber.d("manifest fetch failed: $url ${response.statusCode} ${response.error}")
            return null
        }
        return runCatching {
            json.decodeFromString<RegionManifest>(body.decodeToString())
        }.onFailure { Timber.e(it, "manifest parse failed: $url") }.getOrNull()
    }

    private fun RegionManifest.withSourceBaseUrl(): RegionManifest =
        copy(regions = regions.map { it.copy(baseUrl = baseUrl) })

    companion object {
        /** Original public catalog, retained for every existing country and region. */
        const val UPSTREAM_MANIFEST_URL =
            "https://github.com/patricebender/resupply-karoo/releases/download/regions-latest/manifest.json"

        /** Additional catalog containing the three Russian federal districts. */
        const val RUSSIA_MANIFEST_URL =
            "https://github.com/realldreams-blip/resupply-karoo-russia/releases/download/regions-latest/manifest.json"
    }
}
